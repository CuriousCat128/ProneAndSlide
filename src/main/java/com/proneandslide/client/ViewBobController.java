package com.proneandslide.client;

import com.proneandslide.IPronePlayer;
import com.proneandslide.ProneAndSlideMod;
import com.proneandslide.config.ModConfigs;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * 视角摇晃（View Bobbing）的<b>频率封顶</b>、<b>幅度缩放</b>，以及同一节拍的
 * <b>TaCZ 枪械持跑动画</b>封顶。
 *
 * <p>原版 {@code GameRenderer#bobView} 把摇晃的<b>相位</b>直接取成 {@code player.walkDist}：
 * 水平移动一格，相位就走固定量。而 {@code walkDist} 在 {@code Entity#move} 里按
 * {@code 水平位移 × 0.6F} 累加，是<b>按位移</b>而非按时间推进的累加器——速度翻倍，
 * 每秒晃动的次数就翻倍，加速后画面于是频闪。摇晃的<b>幅度</b> {@code Player#bob}
 * 本身已被 {@code min(0.1F, 水平位移)} 封顶，所以"过快"纯粹是频率问题。</p>
 *
 * <p>做法是不动 {@code walkDist} 本体（那会污染横扫判定 {@code Player#attack} 里
 * {@code walkDist - walkDistO < getSpeed()}、TaCZ 的移动散布 {@code InaccuracyType}，
 * 以及 {@code CapeLayer} 的披风摆动），而是只在 {@code bobView} 方法体内把四个字段换成
 * 封顶后的等价值，方法返回时还原。世界相机、主手、副手三处调用点共用同一个
 * {@code bobView}，所以一次注入同时管住视角与第一人称手持物。</p>
 *
 * <p>TaCZ 的枪械不读 {@code bobView}：它 {@code FirstPersonRenderGunEvent} 在主手持枪时把
 * 手部 pass 的 {@code bobView} 整个取消，改由 Lua 状态机用
 * {@code GunAnimationStateContext#getWalkDist()} 推进走/跑动画轨道进度
 * （{@code setAnimationProgress(track, (getWalkDist() % 2.0) / 2.0, true)}）——同一个
 * 位移驱动病根的另一个消费者。本类的滞后量对两条路共用，见 {@link #gunPhaseShift()}。</p>
 */
public final class ViewBobController {

    /**
     * 参照速度（格/秒）→ 每 tick 的 {@code walkDist} 增量上限：
     * 每 tick 位移 = 格/秒 ÷ 20，再乘原版那个 0.6F 系数。
     */
    private static final float WALKDIST_PER_BLOCK_PER_TICK = 0.6F / 20.0F;

    /**
     * 竖直弹跳 {@code |cos(π·相位)|} 与横向、滚转项对相位 ±2 个 walkDist 单位都严格周期不变，
     * TaCZ 枪械脚本用的也是 {@code getWalkDist() % 2.0}，所以把累积滞后折进有界区间对
     * 两条消费路都无损。
     */
    private static final float PHASE_PERIOD = 2.0F;

    // ---- 累加器状态 ----
    private static Player lastPlayer;
    private static int lastTick;
    private static float lastWalkDist;

    /** 本 tick 区间的真实每 tick 相位增量（未封顶），供示数器读数 */
    private static float rawIncrement;

    /** 封顶后的每 tick 相位增量 */
    private static float appliedIncrement;

    /** 累计被削掉的相位（walkDist 单位）；封顶生效时单调增长，故相位连续无跳变 */
    private static float phaseLag;

    /** 本帧实际生效的幅度倍率（滑铲期间为 0） */
    private static float appliedAmplitude = 1.0F;

    // ---- 渲染窗口内的字段存档（bobView HEAD↔RETURN） ----
    private static Player savedPlayer;
    private static int savedTick;
    private static float savedWalkDist;
    private static float savedWalkDistO;
    private static float savedBob;
    private static float savedOBob;
    private static boolean patched;

    /** TaCZ 的 walkDist 注入是否真的命中过：require=0 会静默失效，没有这个读数就无法区分"没生效"和"没封顶" */
    private static boolean gunHookSeen;

    /** 仪表窗口：20 tick 即一秒，够让 20 Hz 锯齿显出次数 */
    private static final int GUN_WINDOW_TICKS = 20;

    private static float gunLastValue = Float.NaN;
    private static float gunLastDelta;
    private static int gunBackSteps;
    private static int gunStillSamples;
    private static int gunWindowTick = -1;

    private ViewBobController() {
    }

    /**
     * {@code bobView} 的 HEAD：存档原版真值 → 结算 → 写入等价值。
     *
     * <p>{@code bobView} 一帧内被调三次（世界/主手/副手），高帧率时一个 tick 内也会重复进入，
     * 因此结算只在 {@code tickCount} 变化时发生一次，其余调用只是用已缓存的滞后与增量重写字段——
     * 否则第二次调用会因增量算成 0 而让手与世界的晃动脱拍。</p>
     */
    public static void beginFrame(Player player) {
        restore();
        settle(player);

        savedPlayer = player;
        savedTick = player.tickCount;
        savedWalkDist = player.walkDist;
        savedWalkDistO = player.walkDistO;
        savedBob = player.bob;
        savedOBob = player.oBob;
        // 先置位再改值：替换中途抛异常时，帧尾/tick 首的兜底仍能复原
        patched = true;

        float amplitude = amplitudeScale(player);
        appliedAmplitude = amplitude;
        if (phaseLag == 0.0F && amplitude == 1.0F) {
            // 低于上限且幅度未改：一个字段都不写，原版表达式逐位原样执行
            return;
        }
        if (phaseLag != 0.0F) {
            player.walkDist = player.walkDist - phaseLag;
            player.walkDistO = player.walkDist - appliedIncrement;
        }
        if (amplitude != 1.0F) {
            player.bob *= amplitude;
            player.oBob *= amplitude;
        }
    }

    /**
     * 还原四个字段。除 {@code bobView} 的 RETURN 外，还在 tick 首与帧尾各兜一次：
     * TaCZ 的 {@code GameRendererMixin} 会在 HEAD 用 {@code ci.cancel()} 取消持枪时的手部
     * 摇晃，被取消的那次不会走到原始方法的 RETURN，还原是否发生取决于 mixin 应用顺序。
     * 而 {@code Entity#baseTick} 会把 {@code walkDist} 抄进 {@code walkDistO}、
     * {@code Player#aiStep} 会把 {@code bob} 抄进 {@code oBob}，一旦让封顶值活过 tick
     * 边界，累加器就会自我污染、幅度每 tick 反复相乘衰减到 0。两个兜底点都排在任何 tick
     * 之前，所以还原时不会吞掉任何位移。
     */
    public static void restore() {
        if (!patched || savedPlayer == null) {
            return;
        }
        patched = false;
        savedPlayer.walkDist = savedWalkDist;
        savedPlayer.walkDistO = savedWalkDistO;
        savedPlayer.bob = savedBob;
        savedPlayer.oBob = savedOBob;
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            restore();
            return;
        }
        if (Minecraft.getInstance().getCameraEntity() instanceof Player player) {
            // 原版 View Bobbing 关着或第三人称时 bobView 根本不被调用，枪械那条路仍需节拍来源
            settle(player);
        }
    }

    @SubscribeEvent
    public static void onRenderTick(TickEvent.RenderTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            restore();
        }
    }

    /** 推进封顶相位累加器。{@code tickCount} 闩锁保证每 tick 只结算一次，多个驱动源可共用。 */
    private static void settle(Player player) {
        int tick = player.tickCount;
        if (lastPlayer != player) {
            syncBaseline(player);
        }
        if (tick == lastTick) {
            return;
        }
        int span = tick - lastTick;
        float total = player.walkDist - lastWalkDist;
        if (span <= 0 || total < 0.0F) {
            // 时间回溯或位移倒退（换世界、重进服）：重新对齐基准，本帧不削
            syncBaseline(player);
            return;
        }

        rawIncrement = total / span;
        boolean rateCap = ModConfigs.CLIENT.viewBobRateCap.get();
        // 滑铲期间相位冻结：枪械 Lua 的走/跑轨道进度由此直接停摆，且出滑铲从冻结处续上，
        // 不会跳回周期起点。冻结做在累加器里而不是 getWalkDist 返回值里，是为了让枪和相机
        // 共用同一个相位。
        boolean frozen = ModConfigs.CLIENT.viewBobCapGuns.get() && isSliding(player);

        float use = total;
        if (rateCap) {
            use = Math.min(use, capPerTick() * (float) span);
        }
        if (frozen) {
            use = 0.0F;
        }
        appliedIncrement = use / span;

        if (rateCap || frozen) {
            phaseLag += total - use;
            if (phaseLag >= PHASE_PERIOD) {
                phaseLag %= PHASE_PERIOD;
            }
        } else {
            // 两个开关都关掉：残余滞后清零，回到逐位原版。TaCZ 那边下一次
            // anchorWalkDist（每次进入走/跑状态都会打）会自动按新滞后重新对齐锚点
            phaseLag = 0.0F;
        }
        lastWalkDist = player.walkDist;
        lastTick = tick;
    }

    /** 复位采样基准：相机实体切换、换世界、功能关闭时都要保持基准新鲜 */
    private static void syncBaseline(Player player) {
        lastPlayer = player;
        lastTick = player.tickCount;
        lastWalkDist = player.walkDist;
        rawIncrement = 0.0F;
        appliedIncrement = 0.0F;
        phaseLag = 0.0F;
    }

    /**
     * 本帧幅度倍率。滑铲期间强制为 0：姿态被锁成 SWIMMING 后原版 {@code bob} 只是<b>指数衰减</b>
     * 到 0（每 tick 收 0.4），入场那几 tick 的残余幅度叠在滑铲的高位移速率上就是肉眼可见的高频抖动，
     * 所以整段滑铲直接不要视角与手的晃动。
     */
    private static float amplitudeScale(Player player) {
        if (isSliding(player)) {
            return 0.0F;
        }
        return ModConfigs.CLIENT.viewBobAmplitude.get().floatValue();
    }

    private static boolean isSliding(Player player) {
        return player instanceof IPronePlayer prone && prone.pas$isSliding();
    }

    /**
     * 枪械侧当前管的是哪个玩家：与 TaCZ 同口径取 {@code cameraEntity}，并受独立开关约束。
     * 返回 {@code null} 表示完全不干预（逐位原版 TaCZ 行为）。
     *
     * <p>{@code GunAnimationStateContext#processCameraEntity} 用的就是
     * {@code Minecraft.cameraEntity} 且不检查类型，观战非玩家实体时它读到的是别的实体的
     * {@code walkDist} 或直接 0f，套我们的修正是错的。</p>
     */
    public static Player gunCameraPlayer() {
        if (!ModConfigs.CLIENT.viewBobCapGuns.get()) {
            return null;
        }
        return Minecraft.getInstance().getCameraEntity() instanceof Player player ? player : null;
    }

    /**
     * 锚点侧修正量：把 TaCZ 存的原始锚点换算到封顶空间 {@code A' = A - L}。
     *
     * <p><b>字段处于替换态时必须返回 0。</b>持枪时 TaCZ 用 {@code ci.cancel()} 取消手部 pass 的
     * {@code bobView}，被取消那次走不到我们的 RETURN，四个字段带着封顶值活到枪渲染完，
     * 此时 TaCZ 算出来的本来就已减过滞后。我们与 TaCZ 两个 HEAD 注入的先后顺序不可控，
     * 两条路各自都只扣一次。</p>
     */
    public static float gunAnchorCorrection() {
        Player player = gunCameraPlayer();
        if (player == null || phaseLag == 0.0F) {
            return 0.0F;
        }
        if (patched && savedPlayer == player) {
            return 0.0F;
        }
        return phaseLag;
    }

    /**
     * {@code getWalkDist()} 侧修正量。除了滞后本身，还必须把<b>帧内插值口径</b>一起换掉：
     * TaCZ 用未封顶的每 tick 增量 {@code d_raw = walkDist - walkDistO} 做 partialTick 插值，
     * 只减一个常数滞后会让相位在一个 tick 内多走 {@code d_raw}，再在 tick 边界被增长了的
     * 滞后原样退回来——净速率是对的，但叠了一个 20 Hz 锯齿，持枪手部晃动因此发涩。
     * 所以要减的是 {@code L + (d_raw - d_capped)·partialTick}。
     */
    public static float gunPhaseCorrection(Player player, float partialTick) {
        if (player == null || phaseLag == 0.0F) {
            return 0.0F;
        }
        if (patched && savedPlayer == player) {
            return 0.0F;
        }
        float rawStep = player.walkDist - player.walkDistO;
        return phaseLag + (rawStep - appliedIncrement) * partialTick;
    }

    /** 每帧记录最终交给 TaCZ 的 walkDist，把"每 tick 回跳"与"真·tick 量化"区分成数字 */
    public static void recordGunSample(float value, Player player) {
        if (!Float.isNaN(gunLastValue)) {
            float delta = value - gunLastValue;
            gunLastDelta = delta;
            if (delta < -1.0E-4F) {
                gunBackSteps++;
            } else if (Math.abs(delta) < 1.0E-4F) {
                gunStillSamples++;
            }
        }
        gunLastValue = value;

        int tick = player == null ? -1 : player.tickCount;
        if (gunWindowTick < 0 || tick < gunWindowTick || tick - gunWindowTick >= GUN_WINDOW_TICKS) {
            gunWindowTick = tick;
            gunBackSteps = 0;
            gunStillSamples = 0;
        }
    }

    /** 由 TaCZ 注入调用：首次被调到即置位并留一行日志，作为 require=0 静默失效的探照灯 */
    public static void markGunHookSeen() {
        if (gunHookSeen) {
            return;
        }
        gunHookSeen = true;
        ProneAndSlideMod.LOGGER.info("[PAS bob] TaCZ getWalkDist 注入已命中，枪械走跑节拍交由封顶接管");
    }

    /** 配置参照速度换算成的每 tick 增量上限（与开关无关，示数器要能读到它） */
    public static float capPerTick() {
        double reference = ModConfigs.CLIENT.viewBobCapSpeed.get();
        return (float) reference * WALKDIST_PER_BLOCK_PER_TICK;
    }

    public static float rawIncrement() {
        return rawIncrement;
    }

    public static float appliedIncrement() {
        return appliedIncrement;
    }

    public static float phaseLag() {
        return phaseLag;
    }

    public static float appliedAmplitude() {
        return appliedAmplitude;
    }

    public static boolean gunHookSeen() {
        return gunHookSeen;
    }

    /** 上一帧到本帧我们交给 TaCZ 的 walkDist 差分（带符号） */
    public static float gunDelta() {
        return gunLastDelta;
    }

    /** 一秒窗口内相位倒退的采样数：锯齿 ≈20，真·tick 量化 ≈0 */
    public static int gunBackSteps() {
        return gunBackSteps;
    }

    /** 一秒窗口内相位没变的采样数：真·tick 量化时约占每秒帧数的三分之二 */
    public static int gunStillSamples() {
        return gunStillSamples;
    }

    /** 竖直弹跳次数/秒：竖直周期恰为 1.0 个 walkDist 单位，每 tick 增量乘 20 即频率 */
    public static float verticalHz() {
        return appliedIncrement * 20.0F;
    }
}
