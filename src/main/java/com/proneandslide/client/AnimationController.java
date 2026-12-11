package com.proneandslide.client;

import com.proneandslide.IPronePlayer;
import com.proneandslide.SlideData;
import com.proneandslide.compat.TaCZCompat;
import com.proneandslide.config.ModConfigs;
import com.proneandslide.movement.PostureEyeHeights;
import dev.kosmx.playerAnim.api.layered.IAnimation;
import dev.kosmx.playerAnim.api.layered.KeyframeAnimationPlayer;
import dev.kosmx.playerAnim.api.layered.ModifierLayer;
import dev.kosmx.playerAnim.api.layered.modifier.AbstractFadeModifier;
import dev.kosmx.playerAnim.api.layered.modifier.SpeedModifier;
import dev.kosmx.playerAnim.core.data.KeyframeAnimation;
import dev.kosmx.playerAnim.core.util.Ease;
import dev.kosmx.playerAnim.minecraftApi.PlayerAnimationAccess;
import dev.kosmx.playerAnim.minecraftApi.PlayerAnimationRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.client.event.ViewportEvent;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * playerAnimator 动画控制：
 * - 爬行/起身层优先级 90（低于 TaCZ 的 93-96 层）
 * - 滑铲专用层优先级 100（高于 TaCZ，确保滑铲姿态不被枪械动画覆盖）
 * - 滑铲：一次性播放配置的滑铲动画
 * - 爬行：静止 crawl / 前进 crawling / 后退 crawling2（倒放烘焙）
 * - 爬行移动时按实际速度缩放动画播放速度，营造手脚相对地面静止的效果
 */
public final class AnimationController {

    /** 基准爬行速度（blocks/tick，约 1.3 m/s） */
    private static final double CRAWL_BASE_SPEED = 0.065D;

    /** slide_out 起身动画播放时长（ticks，对应动画文件 animation_length=0.3s）。到时后交回 NONE 平滑站立即身。
     * 起身抽搐已通过起身期间直接归零 swimAmount 字段从根因解决，此处无需再用长淡出遮盖。 */
    private static final int SLIDE_OUT_TICKS = 6;

    /** 起身动画结束后的淡出时长（ticks），平滑回归默认站立姿态，避免硬切抽搐 */
    private static final int SLIDE_OUT_FADE_TICKS = 4;

    /** 滑铲结束后需连续多少 tick 仍处于非滑铲，才确认起身（防滑-停抖动导致过早播放 slide_out） */
    private static final int SLIDE_END_CONFIRM_TICKS = 3;

    /** 爬行起身插值过渡时长（ticks，0.7s） */
    private static final int CRAWL_OUT_TICKS = 14;

    /** 进入趴下的淡入时长（ticks，0.5s） */
    private static final int PRONE_ENTER_TICKS = 10;

    /** 滑铲时身体跟随头部角度的单帧插值系数（0~1，越大越灵敏、越小越顺滑） */
    private static final float SLIDE_FOLLOW = 0.4F;

    /** 动画资源标识（固定，动画配置项已从配置中移除） */
    private static final ResourceLocation SLIDE_ID =
            ResourceLocation.fromNamespaceAndPath(com.proneandslide.ProneAndSlideMod.MODID, "slide");
    private static final ResourceLocation SLIDE_OUT_ID =
            ResourceLocation.fromNamespaceAndPath(com.proneandslide.ProneAndSlideMod.MODID, "slide_out");
    /** 持枪滑铲入场动画（八向滑铲动画完成前的过渡方案）：手臂烘焙据枪姿态 */
    private static final ResourceLocation SLIDE_GUNS_ID =
            ResourceLocation.fromNamespaceAndPath(com.proneandslide.ProneAndSlideMod.MODID, "slide_with_guns");
    /** 持枪滑铲退场动画（slide_with_guns 的倒放：滑铲姿态→站立） */
    private static final ResourceLocation SLIDE_GUNS_OUT_ID =
            ResourceLocation.fromNamespaceAndPath(com.proneandslide.ProneAndSlideMod.MODID, "slide_with_guns2");
    private static final ResourceLocation PRONE_ID =
            ResourceLocation.fromNamespaceAndPath(com.proneandslide.ProneAndSlideMod.MODID, "crawl");

    /** 爬行朝向：forward 表示向前爬（crawling），offset 表示身体相对视角的偏转角（°） */
    private record CrawlMotion(boolean forward, float offset) {
    }

    /** 动画状态 */
    enum AnimState {
        NONE, SLIDE, SLIDE_OUT, CRAWL_IDLE, CRAWL_FORWARD, CRAWL_BACKWARD, CRAWL_OUT
    }

    /** 每玩家的速度修饰器（ClientSetup 动画工厂中注册） */
    static final Map<AbstractClientPlayer, SpeedModifier> SPEED_MODIFIERS = new WeakHashMap<>();

    /** 当前动画状态 */
    private static final Map<AbstractClientPlayer, AnimState> CURRENT = new WeakHashMap<>();

    /** slide_out 起身动画剩余 ticks */
    private static final Map<AbstractClientPlayer, Integer> SLIDE_OUT_REMAINING = new WeakHashMap<>();

    /** 滑铲结束确认计数（连续非滑铲 tick 数） */
    private static final Map<AbstractClientPlayer, Integer> SLIDE_END_CONFIRM = new WeakHashMap<>();

    /** crawl_out 起身过渡剩余 ticks */
    private static final Map<AbstractClientPlayer, Integer> CRAWL_OUT_REMAINING = new WeakHashMap<>();

    /** 站立默认眼睛高度（与 vanilla 的 getStandingEyeHeight(STANDING) 一致）。
     *  公开：相机视角晃动以"站立−滑铲眼高差"为幅度上限（见 CameraOffsetHandler）。 */
    public static final float STANDING_EYE_HEIGHT = 1.62F;

    /** 潜行（蹲伏）时的眼睛高度（格）。原版 1.27，在此基础上降低 1/16 格（0.0625）。
     * 滑铲结束后应恢复站立，不主动压到潜行眼高。远程玩家的蹲伏眼高由
     * PlayerEyeHeightClientMixin 读取此值。 */
    public static final float SNEAK_EYE_HEIGHT = 1.27F - 0.0625F;

    /** 起身/进入滑铲时眼睛高度的指数平滑系数（0~1，越小越顺滑、过渡越绵长）。
     *  相机倾斜的爬升直接取眼高下降进度（见 slideEyeProgress），与眼高过渡同一条曲线；
     *  倾斜退出衰减也复用此系数，进出时序一致。 */
    private static final float EYE_SMOOTH_FACTOR = 0.70F;

    /** 滑铲姿态的目标眼高（取自 PostureEyeHeights，与服务端判定同一个常量） */
    private static final float SLIDE_EYE_HEIGHT = PostureEyeHeights.SLIDE;

    /** 眼高触底（倾斜达峰）后相机缓慢恢复至水平的指数平滑系数（0~1，越小恢复越慢、越绵长） */
    private static final float CAM_RECOVER_FACTOR = 0.12F;

    /** 滑铲中举镜（TaCZ）时取消相机倾斜的指数平滑系数（0~1）。
     * 越高取消越快但仍保持指数平滑、无跳变；与 EYE_SMOOTH_FACTOR 同级，保证连续、流畅且快速。 */
    private static final float CAM_AIM_CANCEL_FACTOR = 0.7F;

    /** 每玩家的平滑相机倾斜值（°） */
    private static final Map<AbstractClientPlayer, Float> SMOOTH_ROLL = new WeakHashMap<>();

    /** 每玩家的平滑相机抬头值（°） */
    private static final Map<AbstractClientPlayer, Float> SMOOTH_PITCH = new WeakHashMap<>();

    /** 滑铲中本段是否已举镜取消过倾斜。
     * 一旦在某次滑铲中举起枪镜，该滑铲的剩余时间就锁定保持取消（不再恢复倾斜重来），滑铲结束复位。 */
    private static final Map<AbstractClientPlayer, Boolean> SLIDE_TILT_CANCELED = new WeakHashMap<>();

    /**
     * 每个客户端玩家的平滑眼睛高度。
     * 滑铲/爬行激活态锁定低眼高；姿态释放后按指数平滑抬升至站立眼高，
     * 消除 refreshDimensions 把 eyeHeight 瞬时重算回 1.656 造成的起身上蹿/抽动。
     */
    private static final Map<AbstractClientPlayer, Float> SMOOTH_EYE_Y = new WeakHashMap<>();

    /**
     * 姿态量 u∈[0,1]（0=站立基线，1=趴下到位）。<b>垂直眼高与相机水平前移都只由它派生</b>
     * ——两条分量共用同一个标量，"趴下弧"与"起身弧"才在构造上必然是同一条曲线的正反两向。
     */
    private static final Map<AbstractClientPlayer, Float> PRONE_U = new WeakHashMap<>();

    /** u 的本次过渡起点值（方向切换时重记，用于中途反向） */
    private static final Map<AbstractClientPlayer, Float> PRONE_U_FROM = new WeakHashMap<>();

    /** u 的当前过渡方向：+1 入场 / -1 离场 / 0 无过渡 */
    private static final Map<AbstractClientPlayer, Integer> PRONE_U_DIR = new WeakHashMap<>();

    /** 上一 tick 由本模组主导 eyeHeight 字段的玩家，用于交还控制权时一次性恢复原版值 */
    private static final Set<AbstractClientPlayer> EYE_OWNED =
            Collections.newSetFromMap(new WeakHashMap<>());

    /** 滑铲开始时的眼高（每段滑铲记录一次，供相机倾斜按眼高下降进度同步爬升） */
    private static final Map<AbstractClientPlayer, Float> SLIDE_EYE_START = new WeakHashMap<>();

    private AnimationController() {
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || Minecraft.getInstance().level == null) {
            return;
        }
        for (AbstractClientPlayer player : Minecraft.getInstance().level.players()) {
            tickPlayer(player);
        }
    }

    private static void tickPlayer(AbstractClientPlayer player) {
        IPronePlayer pronePlayer = (IPronePlayer) player;
        SlideData data = pronePlayer.pas$slideData();

        // TaCZ 换弹动画姿态同步：换弹是一次性动画，只在开始瞬间按当时姿态选
        // 趴姿/站姿版本，之后姿态变化不再重选。此处按当前趴下状态纠正（含
        // 滑铲被打断进入趴下 → 切趴姿；趴下换弹中起身 → 切回站姿）。
        TaCZCompat.syncReloadAnimationToPosture(player, pronePlayer.pas$isProne());

        // 滑铲/爬行期间身体平滑跟随头部（爬行带侧向偏移）。
        // 关键：用自身维护的 smoothedBody 记录上一帧平滑角度，并同步写入 yBodyRotO/yBodyRot，
        // 不依赖原版对 yBodyRot 的自动回正——原版每 tick 会把 yBodyRot 拉向移动朝向，与我们
        // 的跟随互相拉扯，导致插值基线跳变、模型抽搐。
        //
        // <b>跟随必须在整个姿态期内无条件生效，不能只在有移动输入时接管。</b>
        // 原版的回正目标是"移动方向"（LivingEntity.tick：静止时 f1 直接取当前 yBodyRot），
        // 只有头身夹角超过 50° 才由 tickHeadTurn 把身体拽回 leash 内。于是趴着不动转视角时
        // 身体完全不跟；而且静止期间 yBodyRot 会一直停在进入姿态前的朝向上，导致
        // "起身→再趴下"后身体仍朝旧方向，头和身体对不齐。
        boolean active = pronePlayer.pas$isSliding() || pronePlayer.pas$isProne();
        float offset = 0.0F;
        if (pronePlayer.pas$isProne()) {
            CrawlMotion cm = crawlMotion(player, CURRENT.getOrDefault(player, AnimState.NONE));
            if (cm != null) {
                // 侧移时才叠加偏转角；无移动输入时 offset 保持 0，身体仍正对视角
                offset = cm.offset();
            }
        }
        if (active) {
            float target = Mth.wrapDegrees(player.yHeadRot + offset);
            float cur = data.smoothedBody;
            float next = Mth.wrapDegrees(cur + Mth.wrapDegrees(target - cur) * SLIDE_FOLLOW);
            player.yBodyRotO = cur;
            player.yBodyRot = next;
            data.smoothedBody = next;
        } else {
            // 空闲时随原版同步记录，避免进入滑铲/爬行的瞬间产生跳变
            data.smoothedBody = Mth.wrapDegrees(player.yBodyRot);
        }

        // 眼睛高度平滑：滑铲/爬行中锁定低眼高；释放后按指数平滑抬升至站立眼高
        // 姿态释放后 refreshDimensions 只在切换瞬间重算一次 eyeHeight 字段，之后相机
        // 每帧读该字段，故需把平滑值逐帧写回字段，起身过程才能平顺抬升。
        // 但整套维护必须限定"本模组主导身体"（ownsEyeHeight）：早先无条件执行时，
        // 非趴下玩家的收敛目标是站立 1.62，于是 TaCZ 自己爬行（原版眼高 0.4）的相机
        // 被每帧顶到 1.62 —— 眼高过高、看起来像起不来身。
        // 曲线/姿态量**每 tick 对所有客户端玩家维护**（不主导身体时也要维护，否则 u 与
        // SMOOTH_EYE_Y 在站立期间变成陈旧值，下次趴下会从错误点起算——表现为"隔一会儿
        // 再趴下时趴得极快"）。真正"主导"的只有下面这两件事：写字段、被注入读取。
        updateSmoothEyeHeight(player, pronePlayer);
        if (ownsEyeHeight(player)) {
            // 注意：此处必须用 map 原始值写回而非 getSmoothedEyeY（后者在到达站立眼高时
            // 返回 null）——若依赖 null 判定会漏写最后一步，eyeHeight 字段停留在倒数第二步
            // 的偏低值上，表现为"起身后相机偏低，做其他动作后才恢复"。
            Float rawEye = SMOOTH_EYE_Y.get(player);
            if (rawEye != null && player.level().isClientSide) {
                ((com.proneandslide.mixin.EntityEyeHeightAccessor) (Object) player)
                        .pas$setEyeHeight(Math.min(rawEye, STANDING_EYE_HEIGHT));
            }
            EYE_OWNED.add(player);
        } else if (EYE_OWNED.remove(player)) {
            // 交还控制权的那一 tick 一次性把字段写回原版算法值：原版只在姿态变化时
            // 重算 eyeHeight，若淡出曲线尚未收敛就停止维护，相机会永久停在低位。
            // 不依赖"动画状态与眼高过渡谁先结束"这个顺序假设。
            ((com.proneandslide.mixin.EntityEyeHeightAccessor) (Object) player)
                    .pas$setEyeHeight(player.getEyeHeight(player.getPose()));
        }

        // 滑铲相机歪头+抬头：倾斜量严格跟随眼高下降进度同步爬升——眼高还在向滑铲
        // 眼高过渡时，倾斜按"眼高已下降的比例"增长；眼高恰好触底的同一 tick 倾斜
        // 达到最大值；此后即便仍在滑铲也以 CAM_RECOVER_FACTOR 缓慢回正。
        // 以眼高本身（而非固定 tick 计数）为基准，天然与 updateSmoothEyeHeight 的
        // 过渡曲线同步，不受事件顺序/本地预测偏移影响。
        boolean slidingNow = pronePlayer.pas$isSliding();
        // 滑铲中举镜（TaCZ）：一旦举镜，本段滑铲的倾斜就锁定取消（滑铲结束复位），
        // 之后即使松开枪镜也不再恢复倾斜。用指数平滑让当前倾斜快速、无跳变地归零。
        boolean aimingNow = slidingNow && (player instanceof LocalPlayer lp) && TaCZCompat.isAiming(lp);
        if (slidingNow) {
            if (aimingNow) {
                SLIDE_TILT_CANCELED.put(player, true);
            }
        } else {
            SLIDE_TILT_CANCELED.remove(player);
        }
        boolean aimCancelsTilt = slidingNow && SLIDE_TILT_CANCELED.getOrDefault(player, false);
        // 眼高下降进度：0 = 仍在滑铲开始时的眼高，1 = 已到达滑铲眼高（触底）
        float eyeProgress = slidingNow ? slideEyeProgress(player) : 0.0F;

        float rollMax = (float) ModConfigs.CLIENT.slideRoll.get().doubleValue();
        float rollPrev = SMOOTH_ROLL.getOrDefault(player, 0.0F);
        float rollNext;
        if (aimCancelsTilt) {
            rollNext = rollPrev * (1.0F - CAM_AIM_CANCEL_FACTOR);
        } else if (slidingNow && eyeProgress < 1.0F) {
            // 跟随眼高：倾斜 = 最大值 × 眼高已下降比例，眼高触底时恰好达到最大值
            rollNext = rollMax * eyeProgress;
        } else if (slidingNow) {
            rollNext = rollPrev * (1.0F - CAM_RECOVER_FACTOR);
        } else {
            rollNext = rollPrev * (1.0F - EYE_SMOOTH_FACTOR);
        }
        if (Math.abs(rollNext) < 0.01F) {
            rollNext = 0.0F;
        }
        SMOOTH_ROLL.put(player, rollNext);

        float pitchMax = (float) ModConfigs.CLIENT.slidePitch.get().doubleValue();
        float pitchPrev = SMOOTH_PITCH.getOrDefault(player, 0.0F);
        float pitchNext;
        if (aimCancelsTilt) {
            pitchNext = pitchPrev * (1.0F - CAM_AIM_CANCEL_FACTOR);
        } else if (slidingNow && eyeProgress < 1.0F) {
            pitchNext = pitchMax * eyeProgress;
        } else if (slidingNow) {
            pitchNext = pitchPrev * (1.0F - CAM_RECOVER_FACTOR);
        } else {
            pitchNext = pitchPrev * (1.0F - EYE_SMOOTH_FACTOR);
        }
        if (Math.abs(pitchNext) < 0.01F) {
            pitchNext = 0.0F;
        }
        SMOOTH_PITCH.put(player, pitchNext);

        ModifierLayer<IAnimation> layer = getLayer(player);
        ModifierLayer<IAnimation> slideLayer = getSlideLayer(player);
        if (layer == null || slideLayer == null) {
            return;
        }
        AnimState current = CURRENT.getOrDefault(player, AnimState.NONE);
        AnimState desired = computeDesired(player, pronePlayer, current);

        // 起身淡出期间（SLIDE_OUT/CRAWL_OUT）直接把 swimAmount 两字段归零：
        // 掩码（isMovementPoseActive）撤销帧 HumanoidModel.setupAnim 会读到该字段，
        // 若残留非 0 值会产生游泳姿态瞬移抽动；在此强制归零可杜绝而非依赖自然衰减。
        if (current == AnimState.SLIDE_OUT || current == AnimState.CRAWL_OUT) {
            var sw = (com.proneandslide.mixin.LivingEntitySwimAmountAccessor) (Object) player;
            sw.pas$setSwimAmount(0.0F);
            sw.pas$setSwimAmountO(0.0F);
        }

        // 滑铲结束：需连续多 tick 确认非滑铲后才播 slide_out，防止 SynchedData 单帧抖动导致过早起身
        if (current == AnimState.SLIDE && desired == AnimState.NONE) {
            int confirm = SLIDE_END_CONFIRM.merge(player, 1, Integer::sum);
            if (confirm >= SLIDE_END_CONFIRM_TICKS) {
                SLIDE_END_CONFIRM.remove(player);
                desired = AnimState.SLIDE_OUT;
                SLIDE_OUT_REMAINING.put(player, SLIDE_OUT_TICKS);
            } else {
                desired = AnimState.SLIDE; // 期间保持在滑铲姿态，等待确认
            }
        } else {
            SLIDE_END_CONFIRM.remove(player);
        }
        // 爬行结束 → 播放插值过渡起身（crawl_out）
        if (isProneState(current) && desired == AnimState.NONE) {
            desired = AnimState.CRAWL_OUT;
            CRAWL_OUT_REMAINING.put(player, CRAWL_OUT_TICKS);
        }
        // 起身期间按计时器保持；被滑铲/爬行再次打断则立即让位
        if (current == AnimState.SLIDE_OUT || current == AnimState.CRAWL_OUT) {
            boolean interrupted = desired == AnimState.SLIDE
                    || desired == AnimState.CRAWL_IDLE
                    || desired == AnimState.CRAWL_FORWARD
                    || desired == AnimState.CRAWL_BACKWARD;
            Map<AbstractClientPlayer, Integer> timers = current == AnimState.SLIDE_OUT
                    ? SLIDE_OUT_REMAINING : CRAWL_OUT_REMAINING;
            if (interrupted) {
                timers.remove(player);
            } else {
                int remaining = timers.merge(player, -1, Integer::sum);
                if (remaining > 0) {
                    desired = current;
                } else {
                    timers.remove(player);
                    desired = AnimState.NONE;
                }
            }
        }

        if (desired != current) {
            applyAnimation(layer, slideLayer, desired, player);
            CURRENT.put(player, desired);
        }

        SpeedModifier speedModifier = SPEED_MODIFIERS.get(player);
        if (speedModifier != null) {
            speedModifier.speed = computeSpeedScale(player, desired);
        }
    }

    /** 爬行姿态的目标眼高（取自 PostureEyeHeights，与服务端判定同一个常量） */
    private static final float PRONE_EYE_HEIGHT = PostureEyeHeights.PRONE;

    /**
     * 本段趴下的眼高基线（=进入趴下那一瞬的眼高，含潜行低眼高），整段冻住。
     * 起身必须回到出发的那一点，来回才会共用同一条 (前移, 下潜) 曲线。
     */
    private static final Map<AbstractClientPlayer, Float> PRONE_EYE_BASE = new WeakHashMap<>();

    /**
     * 维护平滑眼睛高度。
     *
     * <p><b>单一姿态量 u 是这个函数的核心</b>：眼高与相机水平前移都只由 u 派生
     * （前移见 {@code CameraOffsetHandler}）。此前两条轴各自维护一份曲线，且时间常数
     * 不同（垂直 {@code EYE_SMOOTH_FACTOR=0.70}，水平 {@code STEADY_SMOOTH=0.50}），
     * 于是"趴下"与"起身"在 (前移, 下潜) 平面上张成<b>关于中心 180° 对称的两条弧</b>：
     * 趴下时下潜领先、前移滞后，起身时抬升领先、后退滞后，轨迹对不上。共用一个 u 后，
     * 起身在构造上必然是趴下的倒放。</p>
     *
     * <ul>
     *   <li><b>滑铲</b>：EYE_SMOOTH_FACTOR 指数收敛到滑铲眼高（相机倾斜取其下降进度，
     *       见 {@link #slideEyeProgress}）；滑铲没有相机前移，u 同时衰减到 0。</li>
     *   <li><b>趴下/起身</b>：眼高 = 基线 + (趴下眼高 - 基线) × u，u 走 INOUTSINE
     *       （入场/离场过渡，同一时长同一进度公式）或指数（稳态：飞扑入场、异常退出）。</li>
     *   <li><b>站立/潜行</b>（u==0）：EYE_SMOOTH_FACTOR 指数平滑，双向对称。</li>
     * </ul>
     * 结果经 {@link #getSmoothedEyeY} 供 PlayerEyeHeightClientMixin 读取。
     */
    private static void updateSmoothEyeHeight(AbstractClientPlayer player, IPronePlayer pronePlayer) {
        boolean prone = pronePlayer.pas$isProne();
        float u = advanceProneAmount(player, prone, pronePlayer.pas$slideData().proneTransition);

        // 滑铲优先：独立的指数平滑路径（相机倾斜按其下降进度同步爬升）
        if (pronePlayer.pas$isSliding()) {
            float prev = SMOOTH_EYE_Y.getOrDefault(player, SLIDE_EYE_HEIGHT);
            SLIDE_EYE_START.putIfAbsent(player, prev);
            float next = prev + (SLIDE_EYE_HEIGHT - prev) * EYE_SMOOTH_FACTOR;
            if (Math.abs(SLIDE_EYE_HEIGHT - next) < 0.0015F) {
                next = SLIDE_EYE_HEIGHT;
            }
            SMOOTH_EYE_Y.put(player, next);
            return;
        }
        SLIDE_EYE_START.remove(player);

        if (prone || u > 0.0F) {
            Float base = PRONE_EYE_BASE.get(player);
            if (base == null) {
                // 基线 = 本段趴下开始前的眼高（站立或潜行），入场整段不动
                base = SMOOTH_EYE_Y.getOrDefault(player, STANDING_EYE_HEIGHT);
                PRONE_EYE_BASE.put(player, base);
            } else if (!prone) {
                // 离场：把曲线终点重定为起身后的静止眼高（站立/潜行）。入场基线冻结于按下
                // 趴下那一刻——滑铲被趴下键打断时冻结的是滑铲眼高 0.8，若离场仍回到 0.8，
                // 交还指数路径（目标站立 1.62）时相机会在单帧内跳 0.57 格。u=1 时任何基线的
                // 眼高都是趴下眼高，重定本身无缝；此后离场轨迹与"从站立进入趴下"的起身一致。
                float rest = restEyeHeight(player);
                if (base != rest) {
                    base = rest;
                    PRONE_EYE_BASE.put(player, base);
                }
            }
            SMOOTH_EYE_Y.put(player, base + (PRONE_EYE_HEIGHT - base) * u);
            return;
        }
        PRONE_EYE_BASE.remove(player);

        float target;
        if (player.isCrouching()) {
            // 起身后仍处潜行姿态：压到潜行低眼高，避免被顶回站立眼高（TOGGLE 潜行下滑铲结束的病）
            target = SNEAK_EYE_HEIGHT;
        } else {
            target = STANDING_EYE_HEIGHT;
        }
        float prev = SMOOTH_EYE_Y.getOrDefault(player, target);
        float next = prev + (target - prev) * EYE_SMOOTH_FACTOR;
        // 已逼近目标：收敛到精确值，避免残留误差无限趋近
        if (Math.abs(target - next) < 0.0015F) {
            next = target;
        }
        SMOOTH_EYE_Y.put(player, next);
    }

    /**
     * 起身将回到的静止眼高：潜行 1.2075 / 站立 1.62。
     *
     * <p>本地玩家需额外读潜行<b>意图</b>（按键）：趴姿期间姿态被锁在 SWIMMING，
     * {@code isCrouching()} 恒为 false，原版姿态机要到起身一 tick 后才会据按键补成
     * CROUCHING——只读姿态会把"趴着按潜行起身"误判到站立眼高。目标按键状态与
     * 原版随后实际进入的姿态一致（KeyboardInputMixin 只在趴姿期间屏蔽 shiftKeyDown，
     * 结束后立即恢复透传）。远端玩家读同步姿态即可（无本地按键可读）。</p>
     */
    private static float restEyeHeight(AbstractClientPlayer player) {
        boolean sneak;
        if (player == Minecraft.getInstance().player) {
            sneak = player.isCrouching() || Minecraft.getInstance().options.keyShift.isDown();
        } else {
            sneak = player.isCrouching();
        }
        return sneak ? SNEAK_EYE_HEIGHT : STANDING_EYE_HEIGHT;
    }

    /**
     * 推进姿态量 u∈[0,1]（0=站立基线，1=趴下到位）。时钟与曲线沿用眼高过渡那一套：
     * 同一 {@code proneTransition} 进度公式、同一 INOUTSINE、同一 EYE_SMOOTH_FACTOR，
     * 只是把值域归一化，好让相机的水平前移挂在同一个参数上。
     */
    private static float advanceProneAmount(AbstractClientPlayer player, boolean prone, int transition) {
        boolean enter = prone && transition > 0;
        boolean exit = !prone && transition < 0;
        // 无记录时按 0（站立）起算。**绝不能写成 prone ? 1 : 0**：那样刚按下趴下的第一
        // tick 就把 u 当成就到底了，uFrom=u=1 → 整段过渡变成 1→1，眼高与相机前移瞬间到位，
        // 表现为"隔一段时间再趴下时趴得极快"（map 被清掉后必然命中这个默认值）。
        float u = PRONE_U.getOrDefault(player, 0.0F);
        int dir = enter ? 1 : (exit ? -1 : 0);
        if (dir != 0) {
            if (PRONE_U_DIR.getOrDefault(player, 0) != dir) {
                // 过渡开始或中途反向（趴下一半起身）：从当前 u 重新起算，曲线形状不变
                PRONE_U_FROM.put(player, u);
                PRONE_U_DIR.put(player, dir);
            }
            int n = com.proneandslide.movement.ProneManager.PRONE_EYE_TRANSITION_TICKS;
            // 进度取 (n - |剩余| + 1)/n：首步 1/n、末步恰好 1.0，插值精确到达端点
            float progress = Mth.clamp((n - Math.abs(transition) + 1) / (float) n, 0.0F, 1.0F);
            float eased = 0.5F * (1.0F - Mth.cos((float) Math.PI * progress));
            float uTo = dir > 0 ? 1.0F : 0.0F;
            float uFrom = PRONE_U_FROM.getOrDefault(player, u);
            u = uFrom + (uTo - uFrom) * eased;
        } else {
            PRONE_U_DIR.put(player, 0);
            float uTarget = prone ? 1.0F : 0.0F;
            u += (uTarget - u) * EYE_SMOOTH_FACTOR;
            if (Math.abs(uTarget - u) < 0.0015F) {
                u = uTarget;
            }
        }
        PRONE_U.put(player, u);
        return u;
    }

    /**
     * 姿态量 u（见 {@link #advanceProneAmount}）。相机水平前移由它派生，这样垂直与水平
     * 永远落在同一条空间曲线上；未维护过时按 0（站立）处理。
     */
    public static float proneAmount(AbstractClientPlayer player) {
        return PRONE_U.getOrDefault(player, 0.0F);
    }

    /**
     * 滑铲眼高下降进度（0~1）：0 = 仍处于滑铲开始时的眼高，1 = 已到达滑铲眼高（触底）。
     * 相机倾斜按此进度同步爬升，确保倾斜恰好在眼高触底的瞬间达到最大值。
     * 起始眼高与滑铲眼高几乎相同（几乎无过渡）或未记录到起始值时返回 1（视为已触底）。
     */
    private static float slideEyeProgress(AbstractClientPlayer player) {
        Float start = SLIDE_EYE_START.get(player);
        if (start == null) {
            return 1.0F;
        }
        float eye = SMOOTH_EYE_Y.getOrDefault(player, SLIDE_EYE_HEIGHT);
        float total = start - SLIDE_EYE_HEIGHT;
        if (Math.abs(total) < 1.0E-4F) {
            return 1.0F;
        }
        return Mth.clamp((start - eye) / total, 0.0F, 1.0F);
    }

    /**
     * 供 PlayerEyeHeightClientMixin 在 getStandingEyeHeight 中读取的平滑眼睛高度。
     * 仅当处于滑铲/爬行低眼高或起身抬升半路（低于站立眼高）时返回具体值；
     * 已回到站立眼高或未被动画层维护时返回 null，交给原版逻辑（避免误伤正常游泳的 0.4）。
     */
    public static Float getSmoothedEyeY(AbstractClientPlayer player) {
        Float v = SMOOTH_EYE_Y.get(player);
        if (v == null || v >= STANDING_EYE_HEIGHT - 0.001F) {
            return null;
        }
        return v;
    }

    /** 供渲染端（相机计算角度）读取的当前平滑倾斜值（°）。 */
    public static float getRollOffset(AbstractClientPlayer player) {
        return SMOOTH_ROLL.getOrDefault(player, 0.0F);
    }

    /** 供渲染端（相机计算角度）读取的当前平滑抬头值（°）。 */
    public static float getPitchOffset(AbstractClientPlayer player) {
        return SMOOTH_PITCH.getOrDefault(player, 0.0F);
    }

    /**
     * 相机计算角时注入滑铲歪头倾斜。仅对本地玩家的相机生效（第一/第三人称均适用），
     * 叠加已有 roll/pitch，真倾斜而非视向偏转。第三人称看自己或旁观他人不受影响。
     */
    @SubscribeEvent
    public static void onComputeCameraAngles(ViewportEvent.ComputeCameraAngles evt) {
        if (!(evt.getCamera().getEntity() instanceof AbstractClientPlayer player)) {
            return;
        }
        if (player != Minecraft.getInstance().player) {
            return;
        }
        float roll = getRollOffset(player);
        if (Math.abs(roll) > 0.05F) {
            evt.setRoll(evt.getRoll() + roll);
        }
        float pitch = getPitchOffset(player);
        if (Math.abs(pitch) > 0.05F) {
            evt.setPitch(evt.getPitch() + pitch);
        }
    }

    private static AnimState computeDesired(AbstractClientPlayer player, IPronePlayer pronePlayer, AnimState current) {
        if (pronePlayer.pas$isSliding()) {
            return AnimState.SLIDE;
        }
        if (pronePlayer.pas$isProne()) {
            // 用键盘输入（本地玩家）或实测位移（远端玩家）判定爬行方向与朝向偏移
            CrawlMotion cm = crawlMotion(player, current);
            if (cm == null) {
                return AnimState.CRAWL_IDLE;
            }
            return cm.forward() ? AnimState.CRAWL_FORWARD : AnimState.CRAWL_BACKWARD;
        }
        return AnimState.NONE;
    }

    /**
     * 计算爬行移动方向与身体朝向偏移。
     * 本地玩家依据键盘输入（向前/向后 + 左右横移），直接判定且不会因位移量过小而误判；
     * 远端玩家根据本 tick 实到位移（x-xo / z-zo，与 vanilla walkAnimation 同源）
     * 相对视角的余弦/切向分量近似推算。
     *
     * @return 未在移动时返回 null（进入待机），否则给出向前/向后及 45° 偏转角。
     */
    private static CrawlMotion crawlMotion(AbstractClientPlayer player, AnimState current) {
        // 本地玩家：键盘输入已验证（xxa/zza 仅在 LocalPlayer.aiStep 中刷新）
        if (player == Minecraft.getInstance().player) {
            float zza = player.zza; // + 前 / - 后
            float xxa = player.xxa; // + 左 / - 右
            if (zza * zza + xxa * xxa < 0.01F) {
                return null;
            }
            // 前、左前、向左（zza >= 0）→ 向前爬 crawling；后、左后、后右 → 向后爬 crawling2
            boolean forward = zza >= 0.0F;
            return new CrawlMotion(forward, strafeOffset(xxa, forward));
        }
        // 远端玩家：用本 tick 实到位移近似（其 xxa/zza 恒为 0）。
        // 不能用 deltaMovement：远端位置由移动包（3 步插值）驱动、本地不跑物理，该值
        // 恒≈0，会把移动中的爬行永远判成静止（卡在 crawl 待机、无爬行动画）。
        // x-xo / z-zo 是 vanilla 给远端玩家算 walkAnimation 的同源信号
        // （RemotePlayer.tick -> calculateEntityAnimation）。
        double mx = player.getX() - player.xo;
        double mz = player.getZ() - player.zo;
        double horiz = Math.hypot(mx, mz);
        boolean wasMoving = current == AnimState.CRAWL_FORWARD || current == AnimState.CRAWL_BACKWARD;
        if (wasMoving ? horiz < 0.006D : horiz < 0.018D) {
            return null;
        }
        Vec3 look = player.getLookAngle();
        double len = Math.hypot(look.x, look.z);
        if (len < 1.0E-4D) {
            return null;
        }
        double fwd = (mx * look.x + mz * look.z) / len;      // >0 向前
        double lateral = (-mx * look.z + mz * look.x) / len; // >0 向左
        boolean forward = fwd >= 0.0D;
        float xxa;
        if (Math.abs(lateral) < 0.2D * Math.max(Math.abs(fwd), 1.0E-4D)) {
            xxa = 0.0F; // 基本正方向移动
        } else {
            xxa = (float) Math.signum(lateral);
        }
        return new CrawlMotion(forward, strafeOffset(xxa, forward));
    }

    /**
     * 由横移方向计算身体相对视角的偏转角。
     * 实测 yBodyRot = yHeadRot + offset：负偏移把身体拉向左侧、正偏移拉向右侧。
     * 向前爬（crawling）：左→前偏左 45°，右→前偏右 45°；
     * 向后爬（crawling2）：左→前偏右 45°，右→前偏左 45°（镜像）。
     */
    private static float strafeOffset(float strafeLeft, boolean forward) {
        if (Math.abs(strafeLeft) < 0.2F) {
            return 0.0F;
        }
        boolean left = strafeLeft > 0.0F;
        if (forward) {
            return left ? -45.0F : 45.0F;
        }
        return left ? 45.0F : -45.0F;
    }

    private static void applyAnimation(ModifierLayer<IAnimation> layer, ModifierLayer<IAnimation> slideLayer,
                                   AnimState state, AbstractClientPlayer player) {
    switch (state) {
        case NONE -> {
            // 起身动画结束帧骨骼仍带偏移（hold_on_last_frame），直接硬切会从该姿态瞬间弹回
            // 默认姿态造成抽搐。改为淡出至空动画，让骨骼平滑回归原版默认姿态。
            if (slideLayer.getAnimation() != null) {
                slideLayer.replaceAnimationWithFade(
                        AbstractFadeModifier.standardFadeIn(SLIDE_OUT_FADE_TICKS, Ease.INOUTSINE), null);
            }
            if (layer.getAnimation() != null) {
                layer.replaceAnimationWithFade(
                        AbstractFadeModifier.standardFadeIn(SLIDE_OUT_FADE_TICKS, Ease.INOUTSINE), null);
            }
        }
        case SLIDE -> {
            // 滑铲放高优先级层（>TaCZ），确保不被枪械动画覆盖；清空普通层避免残留
            KeyframeAnimation anim = resolveAnimation(state, player);
            if (anim != null) {
                slideLayer.replaceAnimationWithFade(
                        AbstractFadeModifier.standardFadeIn(3, Ease.LINEAR),
                        new KeyframeAnimationPlayer(anim));
            }
            if (layer.getAnimation() != null) {
                layer.setAnimation(null);
            }
        }
        case SLIDE_OUT -> {
            // 播放独立 slide_out 起身动画（其结束帧为站立默认姿态 [0,0,0]）。
            // 起身抽搐由 swimAmount 归零根因解决，此处正常播放动画、到时交回 NONE。
            KeyframeAnimation anim = resolveAnimation(state, player);
            if (anim != null) {
                slideLayer.replaceAnimationWithFade(
                        AbstractFadeModifier.standardFadeIn(2, Ease.INOUTSINE),
                        new KeyframeAnimationPlayer(anim));
            }
            if (layer.getAnimation() != null) {
                layer.setAnimation(null);
            }
        }
        case CRAWL_OUT -> {
            // 插值过渡起身：爬行姿态平滑淡出至默认站立（INOUTSINE）
            if (layer.getAnimation() != null) {
                layer.replaceAnimationWithFade(
                        AbstractFadeModifier.standardFadeIn(CRAWL_OUT_TICKS, Ease.INOUTSINE), null);
            }
            // 滑铲被打断进趴姿后松开爬行键起身时，高优先级滑铲层可能仍残留滑铲动画
            // （hold_on_last_frame），会盖住起身的站位表现，此处一并淡出清空。
            if (slideLayer.getAnimation() != null) {
                slideLayer.replaceAnimationWithFade(
                        AbstractFadeModifier.standardFadeIn(SLIDE_OUT_FADE_TICKS, Ease.INOUTSINE), null);
            }
        }
        default -> {
            // 清空高优先级滑铲层：滑铲中被爬行键打断进趴姿时，该层残留的滑铲动画
            // （优先级 100，高于爬行层 90 与 TaCZ 的 93-96 层）会持续盖住爬行/
            // TaCZ lie_* 动画，表现为"按趴下键后仍是滑铲动画"。
            if (slideLayer.getAnimation() != null) {
                slideLayer.replaceAnimationWithFade(
                        AbstractFadeModifier.standardFadeIn(SLIDE_OUT_FADE_TICKS, Ease.INOUTSINE), null);
            }
            KeyframeAnimation anim = resolveAnimation(state, player);
            if (anim == null) {
                return;
            }
            AbstractFadeModifier fade = AbstractFadeModifier.standardFadeIn(PRONE_ENTER_TICKS, Ease.INOUTSINE);
            // fadeFromNothing=true：从站立进入趴下时也有淡入过渡
            layer.replaceAnimationWithFade(fade, new KeyframeAnimationPlayer(anim), true);
        }
    }
}

    /**
     * 供渲染/模型 mixin 查询：该玩家当前是否有自定义运动姿态动画（含起身过渡），
     * 用于彻底屏蔽原版 POSE.SWIMMING 的一切表现。
     */
    public static boolean isMovementPoseActive(AbstractClientPlayer player) {
        AnimState state = CURRENT.get(player);
        return state != null && state != AnimState.NONE;
    }

    /**
     * 本模组姿态激活<b>或正在淡出</b>。渲染侧（HumanoidModel/PlayerRenderer/PlayerModel）
     * 与各 TaCZ 兼容注入必须共用这一判定：只读 SynchedData 瞬时标志会让两侧在淡出期
     * 不一致——我们的躺卧动画还在播，TaCZ 的躯干偏航/手臂跟俯仰修正已恢复生效，
     * 表现为起身瞬间身体一边高一边低、手臂乱摆。
     */
    public static boolean isPostureOrTransition(AbstractClientPlayer player) {
        if (isMovementPoseActive(player)) {
            return true;
        }
        return player instanceof IPronePlayer prone
                && (prone.pas$isProne() || prone.pas$isSliding());
    }

    /**
     * 滑铲姿态或其淡出尾巴（不含徒手/持枪爬行）。供 {@code TaCZLieBlockMixin} 使用：
     * 爬行淡出期要<b>让回</b> TaCZ 的 lie_* 动画（趴姿本就需要它），滑铲淡出期则要
     * 继续屏蔽——否则起身到一半会被 lie 动画重新按回躺姿，出现两次下沉。
     */
    public static boolean isSlideOrTransition(AbstractClientPlayer player) {
        AnimState state = CURRENT.get(player);
        return state == AnimState.SLIDE || state == AnimState.SLIDE_OUT
                || (player instanceof IPronePlayer prone && prone.pas$isSliding());
    }

    private static boolean isProneState(AnimState state) {
        return state == AnimState.CRAWL_IDLE || state == AnimState.CRAWL_FORWARD || state == AnimState.CRAWL_BACKWARD;
    }

    /**
     * 本模组是否主导该玩家的<b>眼高</b>：姿态激活或动画淡出尾巴内，且 TaCZ 未在爬行。
     *
     * <p>必须同时约束"写字段"和 {@code getStandingEyeHeight} 的读取：
     * {@code Camera.tick} 读的是 {@code Entity.eyeHeight} <b>字段</b>（每 tick 向它 0.5 插值），
     * 而该字段只在 {@code refreshDimensions()} 里由 {@code getStandingEyeHeight} 重算一次。
     * 我们为了平滑每帧覆写字段，若不门控就会把目标值强加给任何姿态的玩家——
     * TaCZ 自己爬行时原版眼高 0.4，被顶成站立的 1.62，相机就浮在躺姿上方一格多。</p>
     */
    public static boolean ownsEyeHeight(AbstractClientPlayer player) {
        return isPostureOrTransition(player) && !yieldsToTaCZCrawl(player);
    }

    /**
     * 本模组是否主导该玩家相机的<b>垂直分量</b>：趴下、滑铲、飞扑，它们的进出过渡，以及
     * 之后 {@link #getSmoothedEyeY} 仍未回到站立眼高的那段回抬尾巴。
     *
     * <p>竖直防穿墙夹取（{@code CameraOffsetHandler}）用这个判定。它比
     * {@code CameraMixin} 里"是否跳过原版 0.5 指数平滑"的判定更宽：尾巴期眼高仍在由我们
     * 往站立眼高回抬，那几帧同样可能顶进天花板，兜底必须覆盖；而反过来把
     * {@code CameraMixin} 的判定放宽会改到已验收过的起身手感，所以两边不共用。</p>
     *
     * <p>为什么必须自己挡：原版相机从来没有竖直射线检测（1.20.1 的 {@code Camera#tick}
     * 只做指数平滑，也没有 headroom 夹取），它只是靠姿态碰撞箱保证眼高永远低于可用净空。
     * 本模组的滑铲眼高 0.8 已经等于滑铲碰撞箱高度（0.6×0.8），趴/滑期间眼高不再由
     * 碰撞箱兜底。</p>
     */
    public static boolean ownsCameraVertical(AbstractClientPlayer player) {
        if (!(player instanceof IPronePlayer pronePlayer)) {
            return false;
        }
        if (pronePlayer.pas$isProne()
                || pronePlayer.pas$isSliding()
                || pronePlayer.pas$slideData().proneTransition != 0
                || proneAmount(player) > 0.0F) {
            return true;
        }
        // 动画淡出之后眼高还在按指数回抬（尚未回到站立值）：这一段同样可能顶进天花板。
        // TaCZ 自己爬行时让回它，不给它的相机加夹取。
        return getSmoothedEyeY(player) != null && !yieldsToTaCZCrawl(player);
    }

    /** 供 {@code /pas_state} 临时排查用：当前动画状态名（未登记返回 NONE）。 */
    public static String postureStateName(AbstractClientPlayer player) {
        AnimState state = CURRENT.get(player);
        return state == null ? "NONE" : state.name();
    }

    /**
     * 是否应把身体<b>让给 TaCZ 自己的爬行</b>：TaCZ 正在爬行，且本模组只剩动画淡出尾巴
     * （趴下/滑铲标志已释放）。所有覆写原版渲染/姿势的门控末尾都应接一条
     * {@code && !yieldsToTaCZCrawl(player)}。
     *
     * <p><b>不变式：</b>ProneAndSlide 的趴下怎么调都行，TaCZ 的爬行不许碰。
     * 两个入口层面已双向互斥（趴下键与滑铲都在 TaCZ 爬行时拒绝进入；TaCZ 的 crawl
     * 进入也被我们取消），所以唯一能并存的窗口就是这里——本模组姿态刚释放、
     * 动画还在淡出的那几 tick 内玩家按下了 TaCZ 爬行键。此时 -90° 渲染旋转、
     * 模型游泳姿势、头部映射都必须交还 TaCZ。</p>
     *
     * <p>反射只在这个 ≤10 tick 的窗口里发生，且远程玩家会先被
     * {@code instanceof LocalPlayer} 挡掉（TaCZ 的爬行状态只存在于本地玩家）。</p>
     */
    public static boolean yieldsToTaCZCrawl(AbstractClientPlayer player) {
        if (player instanceof IPronePlayer prone && (prone.pas$isProne() || prone.pas$isSliding())) {
            return false;
        }
        return player instanceof LocalPlayer lp && TaCZCompat.isTaCZCrawling(lp);
    }

    /**
     * 解析动画：固定 ID -> 派生规则（crawl -> crawling -> 倒放 crawling2）。
     */
    private static KeyframeAnimation resolveAnimation(AnimState state, AbstractClientPlayer player) {
        switch (state) {
            case SLIDE -> {
                // 滑铲层优先级高于 TaCZ，会整体盖住枪械动画；持枪时改播烘焙了
                // 据枪手臂姿态的专用动画，避免手臂穿枪模（八向滑铲动画完成前的过渡方案）
                return lookup(TaCZCompat.holdingGun(player) ? SLIDE_GUNS_ID : SLIDE_ID);
            }
            case SLIDE_OUT -> {
                // 退场同理：持枪时用持枪版起身动画（slide_with_guns2），姿态衔接同一条滑铲曲线
                return lookup(TaCZCompat.holdingGun(player) ? SLIDE_GUNS_OUT_ID : SLIDE_OUT_ID);
            }
            case CRAWL_IDLE -> {
                return lookup(PRONE_ID);
            }
            case CRAWL_FORWARD -> {
                return lookup(derive(PRONE_ID));
            }
            case CRAWL_BACKWARD -> {
                // 动画文件已提供 crawling 的倒放版本 crawling2，直接查用，无需运行时烘焙
                return lookup(reverse(derive(PRONE_ID)));
            }
            default -> {
                return null;
            }
        }
    }

    /**
     * crawl -> crawling 派生。
     */
    private static ResourceLocation derive(ResourceLocation base) {
        String path = base.getPath();
        if (path.endsWith("crawl")) {
            path = path.substring(0, path.length() - 5) + "crawling";
        } else {
            path = path + "_move";
        }
        return ResourceLocation.fromNamespaceAndPath(base.getNamespace(), path);
    }

    /**
     * crawling -> crawling2 派生（文件里已预制 crawling 的倒放版本）。
     */
    private static ResourceLocation reverse(ResourceLocation forward) {
        String path = forward.getPath();
        if (path.endsWith("crawling")) {
            path = path.substring(0, path.length() - "crawling".length()) + "crawling2";
        } else {
            path = path + "_reverse";
        }
        return ResourceLocation.fromNamespaceAndPath(forward.getNamespace(), path);
    }

    private static KeyframeAnimation lookup(ResourceLocation id) {
        KeyframeAnimation anim = PlayerAnimationRegistry.getAnimation(id);
        // playerAnimator 按动画 JSON 的 name 字段注册（GeckoLib 标准带 "animation.model." 前缀），
        // 而配置/清单里记录的是短名（如 proneandslide:slide）。此处同时尝试带前缀的注册键。
        if (anim == null) {
            anim = PlayerAnimationRegistry.getAnimation(
                    ResourceLocation.fromNamespaceAndPath(id.getNamespace(), "animation.model." + id.getPath()));
        }
        return anim;
    }

    /**
     * 爬行移动时按实际移动速度缩放动画速度（手脚相对地面静止）。
     * 取本 tick 位移（x-xo / z-zo）：本地玩家自由移动时与 deltaMovement 等值；
     * 远端玩家 deltaMovement 恒≈0（位置由移动包插值驱动），只有位移信号可用。
     */
    private static float computeSpeedScale(AbstractClientPlayer player, AnimState state) {
        if (state != AnimState.CRAWL_FORWARD && state != AnimState.CRAWL_BACKWARD) {
            return 1.0F;
        }
        double actual = Math.hypot(player.getX() - player.xo, player.getZ() - player.zo);
        return Mth.clamp((float) (actual / CRAWL_BASE_SPEED), 0.4F, 3.0F);
    }

    private static ModifierLayer<IAnimation> getLayer(AbstractClientPlayer player) {
        var data = PlayerAnimationAccess.getPlayerAssociatedData(player);
        IAnimation animation = data.get(ClientSetup.LAYER_ID);
        if (animation instanceof ModifierLayer) {
            @SuppressWarnings("unchecked")
            ModifierLayer<IAnimation> layer = (ModifierLayer<IAnimation>) animation;
            return layer;
        }
        return null;
    }

    private static ModifierLayer<IAnimation> getSlideLayer(AbstractClientPlayer player) {
        var data = PlayerAnimationAccess.getPlayerAssociatedData(player);
        IAnimation animation = data.get(ClientSetup.SLIDE_LAYER_ID);
        if (animation instanceof ModifierLayer) {
            @SuppressWarnings("unchecked")
            ModifierLayer<IAnimation> layer = (ModifierLayer<IAnimation>) animation;
            return layer;
        }
        return null;
    }
}
