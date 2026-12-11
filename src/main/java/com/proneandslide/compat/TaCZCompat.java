package com.proneandslide.compat;

import dev.kosmx.playerAnim.api.layered.IAnimation;
import dev.kosmx.playerAnim.api.layered.KeyframeAnimationPlayer;
import dev.kosmx.playerAnim.api.layered.ModifierLayer;
import dev.kosmx.playerAnim.api.layered.modifier.AbstractFadeModifier;
import dev.kosmx.playerAnim.core.data.KeyframeAnimation;
import dev.kosmx.playerAnim.core.util.Ease;
import dev.kosmx.playerAnim.minecraftApi.PlayerAnimationAccess;
import dev.kosmx.playerAnim.minecraftApi.PlayerAnimationRegistry;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * TaCZ（Timeless and Classics: Zero）可选兼容桥接。
 *
 * <p>TaCZ 为可选依赖，因此这里不能直接引用其类，否则在未安装 TaCZ 时 ProneAndSlide
 * 的类加载会抛 ClassNotFound。全部通过反射访问 {@code IClientPlayerGunOperator}，
 * 目标类不存在或调用失败时一律安全返回默认值（false / 0）。</p>
 */
public final class TaCZCompat {

    private static final String OPERATOR_CLASS =
            "com.tacz.guns.api.client.gameplay.IClientPlayerGunOperator";
    private static final String TIMELESS_API_CLASS = "com.tacz.guns.api.TimelessAPI";
    private static final String DISPLAY_INSTANCE_CLASS = "com.tacz.guns.client.resource.GunDisplayInstance";
    private static final String ASSET_MANAGER_CLASS =
            "com.tacz.guns.compat.playeranimator.animation.PlayerAnimatorAssetManager";

    /** TaCZ 一次性上身动画层（换弹/开火等），注册键固定为 tacz:once_upper_animation。 */
    private static final ResourceLocation ONCE_UPPER_ID =
            ResourceLocation.fromNamespaceAndPath("tacz", "once_upper_animation");

    /** 站姿/趴姿换弹动画名（AnimationManager.onReload 里就是这两个字面量） */
    private static final String RELOAD_STAND = "reload_upper";
    private static final String RELOAD_LIE = "lie_reload";

    private static Boolean taczLoaded;
    private static Method fromLocalPlayer;
    private static Method isAim;
    private static Method isCrawl;

    /** {@link #readField} 的解析缓存，含"该字段不存在"的负缓存。仅在客户端线程访问。 */
    private static final Map<String, Optional<Field>> FIELD_CACHE = new HashMap<>();

    // ---- TaCZ 动画资源反射桥（换弹姿态同步用） ----
    private static boolean animBridgeInit;
    private static Method getGunDisplay;        // TimelessAPI.getGunDisplay(ItemStack) -> Optional<GunDisplayInstance>
    private static Method getAnimator3rd;       // GunDisplayInstance.getPlayerAnimator3rd() -> ResourceLocation
    private static Method assetManagerGet;      // PlayerAnimatorAssetManager.get() -> PlayerAnimatorAssetManager
    private static Method getAnimations;        // getAnimations(ResourceLocation, String) -> Optional<KeyframeAnimation>

    private TaCZCompat() {
    }

    /**
     * 玩家是否正手持 TaCZ 枪械（主手或副手）。
     * 通过物品注册名命名空间判断，未装 TaCZ 时始终返回 {@code false}，无需反射依赖。
     */
    public static boolean holdingGun(Player player) {
        if (player == null) {
            return false;
        }
        return isGunStack(player.getMainHandItem()) || isGunStack(player.getOffhandItem());
    }

    private static boolean isGunStack(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        var key = net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(stack.getItem());
        // 宽松匹配 TaCZ 枪械命名空间
        return key != null && key.getNamespace().contains("tacz");
    }

    /** 本地玩家当前是否处于 TaCZ 举镜状态。
     *
     * @return 未装 TaCZ、不是本地玩家或调用失败时返回 {@code false}
     */
    public static boolean isAiming(LocalPlayer player) {
        if (player == null || !isLoaded()) {
            return false;
        }
        try {
            Object operator = fromLocalPlayer.invoke(null, player);
            if (operator == null) {
                return false;
            }
            Object result = isAim.invoke(operator);
            return result instanceof Boolean b && b;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 本地玩家当前是否处于 TaCZ 原生趴下（crawl，默认 C 键切换，
     * {@code LocalPlayerCrawl.isCrawling}，内部用 setForcedPose(SWIMMING) 表现）。
     * 用于与本模组趴下互斥：两套趴下同时激活会互相冲突（双重姿态/动画叠加）。
     *
     * @return 未装 TaCZ、不是本地玩家或调用失败时返回 {@code false}
     */
    public static boolean isTaCZCrawling(LocalPlayer player) {
        if (player == null || !isLoaded()) {
            return false;
        }
        try {
            Object operator = fromLocalPlayer.invoke(null, player);
            if (operator == null) {
                return false;
            }
            Object result = isCrawl.invoke(operator);
            return result instanceof Boolean b && b;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * TaCZ 换弹动画姿态同步：换弹是一次性动画，TaCZ 只在换弹开始瞬间依据
     * {@code isPlayerLie}（姿态是否 SWIMMING）选择 {@code lie_reload}（趴姿换弹）或
     * {@code reload_upper}（站姿换弹），之后不再随姿态变化重新选择。
     *
     * <p>场景：滑铲中开始换弹 → 站姿 reload_upper；滑铲被打断进入趴下时应切成趴姿；
     * 趴下换弹中起身则应切回站姿。此处每 tick 检查 TaCZ 一次性动画层当前播放的
     * 换弹动画与玩家趴下状态是否匹配，不匹配时用 TaCZ 自己的动画资源平滑替换。</p>
     *
     * <p><b>进度同步：</b>站姿/趴姿换弹动画时长一般一致；切换时新动画不从头播，而是
     * 从旧动画当前进度对应的位置继续（按时长比例换算起始 tick，时长一致时等价于直接
     * 传递 tick），保证"站着换到一半趴下 → 趴着换弹从那个时刻继续"，反之亦然。</p>
     *
     * <p><b>不碰 TaCZ 自己的爬行：</b>判据是本模组趴下标志，因此 TaCZ 原生爬行
     * （{@code isTaCZCrawling}，本模组标志恒为 false）期间一律不换动画，
     * 否则就等于本模组伸手进 TaCZ 的趴下。</p>
     *
     * <p>未装 TaCZ、玩家未持枪、动画资源缺失或反射失败时静默跳过。</p>
     *
     * @param prone 当前是否处于本模组趴下（爬行）姿态
     */
    public static void syncReloadAnimationToPosture(AbstractClientPlayer player, boolean prone) {
        if (player == null || !isLoaded() || !initAnimBridge()) {
            return;
        }
        try {
            var associated = PlayerAnimationAccess.getPlayerAssociatedData(player);
            IAnimation raw = associated.get(ONCE_UPPER_ID);
            if (!(raw instanceof ModifierLayer<?> layer)) {
                return;
            }
            IAnimation current = layer.getAnimation();
            if (!(current instanceof KeyframeAnimationPlayer kap) || !kap.isActive()) {
                return;
            }
            Object nameObj = kap.getData().extraData.get("name");
            if (!(nameObj instanceof String rawName)) {
                return;
            }
            String playingName = normalizeAnimName(rawName);
            String target;
            if (prone && RELOAD_STAND.equals(playingName)) {
                target = RELOAD_LIE;
            } else if (!prone && RELOAD_LIE.equals(playingName)) {
                // TaCZ 自己正在爬行：lie_reload 是它按自己的趴下选的，本模组无权改。
                // 缺这道判断时，纯 TaCZ 爬行（本模组标志全 false、没参与任何动作）中
                // 换弹会被强行换成站姿 reload_upper —— 表现为换弹动画中途重播/上身一抖。
                if (player instanceof LocalPlayer lp && isTaCZCrawling(lp)) {
                    return;
                }
                target = RELOAD_STAND;
            } else {
                return;
            }
            KeyframeAnimation anim = resolveTaCZAnimation(player, target);
            if (anim == null) {
                return;
            }
            @SuppressWarnings("unchecked")
            ModifierLayer<IAnimation> ml = (ModifierLayer<IAnimation>) layer;
            ml.replaceAnimationWithFade(
                    AbstractFadeModifier.standardFadeIn(8, Ease.INOUTSINE),
                    new KeyframeAnimationPlayer(anim, computeSyncedStartTick(kap, anim)));
        } catch (Throwable ignored) {
        }
    }

    /**
     * 换弹动画切换时的进度同步：旧动画播放到哪（{@code getCurrentTick()}），新动画就从
     * 对应进度继续。按时长比例换算（两版换弹动画时长一般一致，此时等价于直接传递 tick）；
     * 时长不一致也能按比例对齐。起始 tick 收敛到 [0, endTick-1] 内，避免起播即越界。
     */
    private static int computeSyncedStartTick(KeyframeAnimationPlayer oldPlayer, KeyframeAnimation newAnim) {
        int elapsed = oldPlayer.getCurrentTick();
        int oldEnd = oldPlayer.getData().endTick;
        int newEnd = newAnim.endTick;
        int startTick = elapsed;
        if (oldEnd > 0 && newEnd > 0 && oldEnd != newEnd) {
            startTick = Math.round(elapsed * (float) newEnd / oldEnd);
        }
        return Math.max(0, Math.min(startTick, newEnd - 1));
    }

    /** 反射解析 TaCZ 枪包中指定名字的 playerAnimator 动画。 */
    private static KeyframeAnimation resolveTaCZAnimation(AbstractClientPlayer player, String name) {
        try {
            Object displayOpt = getGunDisplay.invoke(null, player.getMainHandItem());
            if (!(displayOpt instanceof Optional<?> opt) || opt.isEmpty()) {
                return null;
            }
            Object rl = getAnimator3rd.invoke(opt.get());
            if (!(rl instanceof ResourceLocation animator3rd)) {
                return null;
            }
            Object manager = assetManagerGet.invoke(null);
            Object animOpt = getAnimations.invoke(manager, animator3rd, normalizeAnimName(name));
            if (!(animOpt instanceof Optional<?> aopt) || aopt.isEmpty()) {
                return null;
            }
            Object anim = aopt.get();
            return anim instanceof KeyframeAnimation kf ? kf : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * TaCZ 动画索引的键规则（{@code PlayerAnimatorAssetManager.prepare}）：
     * playerAnimator 的文本序列化 + 小写。枪包里的 {@code extraData.name} 可能是混合
     * 大小写甚至是一段 JSON 文本组件，不归一化就会查不到、比对也不相等。
     */
    private static String normalizeAnimName(String raw) {
        return PlayerAnimationRegistry.serializeTextToString(raw).toLowerCase(Locale.ROOT);
    }

    /**
     * 取方法：先按 public 找，找不到再按声明可见性找并强开访问。
     *
     * <p>关键：{@code PlayerAnimatorAssetManager.getAnimations} 是<b>包私有</b>的——TaCZ 的
     * {@code AnimationManager} 恰好与它同包才能直接调。用 {@code Class.getMethod} 只会找
     * public 成员，于是桥初始化抛 NoSuchMethodException、被 catch 吞掉，整个换弹姿态同步
     * 静默变成死代码。又因为要"从第 n 秒继续"必须自己构造
     * {@code KeyframeAnimationPlayer(anim, startTick)}，不能借用 TaCZ 那个 public 的
     * {@code playOnceAnimation}（它固定从 0 起播），所以这个包私有方法非打不可。</p>
     */
    private static Method findMethod(Class<?> owner, String name, Class<?>... params)
            throws NoSuchMethodException {
        try {
            return owner.getMethod(name, params);
        } catch (NoSuchMethodException notPublic) {
            Method declared = owner.getDeclaredMethod(name, params);
            declared.setAccessible(true);
            return declared;
        }
    }

    /** 惰性初始化 TaCZ 动画资源反射桥；任何一步失败都视为桥不可用。 */
    private static boolean initAnimBridge() {
        if (animBridgeInit) {
            return getGunDisplay != null;
        }
        animBridgeInit = true;
        try {
            ClassLoader cl = TaCZCompat.class.getClassLoader();
            Class<?> timeless = Class.forName(TIMELESS_API_CLASS, false, cl);
            getGunDisplay = findMethod(timeless, "getGunDisplay", ItemStack.class);
            Class<?> display = Class.forName(DISPLAY_INSTANCE_CLASS, false, cl);
            getAnimator3rd = findMethod(display, "getPlayerAnimator3rd");
            Class<?> assets = Class.forName(ASSET_MANAGER_CLASS, false, cl);
            assetManagerGet = findMethod(assets, "get");
            getAnimations = findMethod(assets, "getAnimations",
                    ResourceLocation.class, String.class);
        } catch (Throwable t) {
            getGunDisplay = null;
        }
        return getGunDisplay != null;
    }

    /**
     * 反射读取 TaCZ 实例字段（带解析缓存，含父类查找）。
     *
     * <p><b>为什么不用 {@code @Shadow}：</b>字段缺失会让 mixin 在 APPLY 阶段直接抛错、
     * 整个 mixin 配置失败、客户端启动崩溃；Forge 内置的 Mixin 0.8.5 又没有 {@code @Optional}
     * 可用来降级（该类在 0.8.6 才引入）。TaCZ 是可选依赖且会独立更新，读不到字段时
     * 返回 {@code null} 让调用方放行 TaCZ 原生逻辑，比开不了游戏好。</p>
     */
    public static Object readField(Object owner, String name) {
        Field field = resolveField(owner, name);
        if (field == null) {
            return null;
        }
        try {
            return field.get(owner);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 反射写回 TaCZ 的 float 实例字段，语义与 {@link #readField} 对称：字段缺失或写失败
     * 返回 {@code false}，调用方放行 TaCZ 原生逻辑，绝不抛异常。
     */
    public static boolean writeFloatField(Object owner, String name, float value) {
        Field field = resolveField(owner, name);
        if (field == null) {
            return false;
        }
        try {
            field.setFloat(owner, value);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** {@link #readField} 与 {@link #writeFloatField} 共用的字段解析（含父类查找与负缓存）。 */
    private static Field resolveField(Object owner, String name) {
        if (owner == null) {
            return null;
        }
        Optional<Field> field = FIELD_CACHE.computeIfAbsent(owner.getClass() + "#" + name, key -> {
            for (Class<?> c = owner.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                try {
                    Field found = c.getDeclaredField(name);
                    found.setAccessible(true);
                    return Optional.of(found);
                } catch (Throwable ignored) {
                    // 逐层向上找，全都没有则记为不可用（下面用 Optional.empty 占位，
                    // 因为 Map 存不下 null，缺字段时每次调用都会重复扫一遍类层级）
                }
            }
            return Optional.empty();
        });
        return field.orElse(null);
    }

    private static boolean isLoaded() {
        if (taczLoaded != null) {
            return taczLoaded;
        }
        try {
            Class<?> clazz = Class.forName(OPERATOR_CLASS, false, TaCZCompat.class.getClassLoader());
            fromLocalPlayer = clazz.getMethod("fromLocalPlayer", LocalPlayer.class);
            isAim = clazz.getMethod("isAim");
            isCrawl = clazz.getMethod("isCrawl");
            taczLoaded = true;
        } catch (Throwable t) {
            taczLoaded = false;
        }
        return taczLoaded;
    }
}