package com.proneandslide.compat;

import com.proneandslide.IPronePlayer;
import com.proneandslide.ProneAndSlideMod;
import dev.kosmx.playerAnim.core.data.KeyframeAnimation;
import dev.kosmx.playerAnim.minecraftApi.PlayerAnimationRegistry;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.fml.ModList;

import java.lang.reflect.Field;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Better Combat 兼容：趴下/滑铲时用我们合成的攻击动画替换 BC 的攻击动画。
 *
 * <p>BC 的攻击动画不是按姿态播放的，而是每次挥击由武器属性触发：
 * {@code AbstractClientPlayer#playAttackAnimation(name, hand, length, upswing)} 里
 * {@code AnimationRegistry.animations.get(name)} 查表后，按攻击冷却长度算速度播放到
 * 优先级 2000 的 PlayerAnimator 层。所有参数（速度、上下段、镜像、第一人称配置、淡入）
 * 都由 BC 自己算，所以我们只要把"名字"换成自己的变体，其余流程原样复用。</p>
 *
 * <p>变体由 {@code tools/bc2proneAttack.mjs} 合成、{@code tools/shipBcAttacks.mjs} 投放，
 * 经 PlayerAnimator 的 {@code PlayerAnimationRegistry} 按 JSON 的 name 字段注册成
 * {@code proneandslide:bc_attack_prone.<武器动画名>}（或 {@code bc_attack_slide.<...>}）。
 * BC 的 {@code AnimationRegistry.animations} 是普通 HashMap，这里反射把已有实例塞进去，
 * 键用 <b>我们自己的 id</b>，因此不影响站立时 BC 的原动画，也不改动 BC 的资源。</p>
 *
 * <p>BC 是可选依赖：只反射字符串类名，类缺失/字段改名时整体静默失效（返回原名），
 * 与 {@code TaCZCompat} 一致，不引入编译期依赖。</p>
 */
public final class BetterCombatCompat {

    private static final String BC_MODID = "bettercombat";
    private static final String PRONE_PREFIX = "bc_attack_prone";
    private static final String SLIDE_PREFIX = "bc_attack_slide";

    private static Map<String, Object> animationRegistry;
    private static boolean unavailable;
    private static final Set<String> LOGGED_IDS = new HashSet<>();

    private BetterCombatCompat() {
    }

    /**
     * 供 {@code playAttackAnimation} 的形参注入调用：趴下/滑铲返回我们的变体 id，否则原样返回。
     *
     * @param player 正在播放攻击动画的玩家（本地与远端都走这里）
     * @param name   BC 传入的动画 id，形如 {@code bettercombat:one_handed_stab}
     * @return 实际应查表的动画 id
     */
    public static String attackName(AbstractClientPlayer player, String name) {
        if (name == null || name.isEmpty() || unavailable) {
            return name;
        }
        IPronePlayer state = (IPronePlayer) player;
        boolean sliding = state.pas$isSliding();
        if (!sliding && !state.pas$isProne()) {
            return name;
        }
        if (!ModList.get().isLoaded(BC_MODID)) {
            return name;
        }
        Map<String, Object> registry = registry();
        if (registry == null) {
            return name;
        }

        String path = (sliding ? SLIDE_PREFIX : PRONE_PREFIX) + "." + baseName(name);
        KeyframeAnimation animation = PlayerAnimationRegistry.getAnimation(
                ResourceLocation.fromNamespaceAndPath(ProneAndSlideMod.MODID, path));
        if (animation == null) {
            // 我们没为这条攻击生成变体（例如武器包自定义动画），交回 BC 原生
            return name;
        }
        String id = ProneAndSlideMod.MODID + ":" + path;
        // 资源重载后 PlayerAnimationRegistry 会换成新实例，这里按实例身份对齐，平时只是一次 get
        if (registry.get(id) != animation) {
            registry.put(id, animation);
        }
        if (LOGGED_IDS.add(id)) {
            ProneAndSlideMod.LOGGER.info("[ProneAndSlide] 趴下/滑铲攻击动画已切换：{}", id);
        }
        return id;
    }

    /** {@code bettercombat:attack_animations/one_handed_stab} 之类的 id 取最后一段。 */
    private static String baseName(String name) {
        int cut = Math.max(name.lastIndexOf(':'), name.lastIndexOf('/'));
        return cut < 0 ? name : name.substring(cut + 1);
    }

    private static Map<String, Object> registry() {
        if (animationRegistry != null || unavailable) {
            return animationRegistry;
        }
        try {
            Class<?> registryClass = Class.forName("net.bettercombat.client.animation.AnimationRegistry");
            Field field = registryClass.getField("animations");
            Object value = field.get(null);
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) value;
            animationRegistry = map;
        } catch (Throwable t) {
            unavailable = true;
            ProneAndSlideMod.LOGGER.warn("[ProneAndSlide] 无法接入 Better Combat 动画注册表，趴下/滑铲攻击将沿用 BC 原动画", t);
        }
        return animationRegistry;
    }
}
