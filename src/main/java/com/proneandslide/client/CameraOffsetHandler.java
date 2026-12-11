package com.proneandslide.client;

import com.proneandslide.IPronePlayer;
import com.proneandslide.SlideData;
import com.proneandslide.compat.TaCZCompat;
import com.proneandslide.config.ModConfigs;
import com.proneandslide.mixin.client.GameRendererAccessor;
import net.minecraft.core.BlockPos;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * 本地玩家相机偏移处理：爬行时的水平前移 + 滑铲时的竖直视角晃动。
 * 相机/眼镜高度由 PlayerEyeHeightClientMixin 覆写 getStandingEyeHeight 决定，
 * 此处只负责叠加在相机位置上的偏移。
 *
 * <p><b>轨迹对称</b>：水平前移<b>不自己推进任何曲线</b>，只取
 * {@link AnimationController#proneAmount} 那个姿态量 u（0=站立，1=趴下到位）再做一次
 * 形状映射：{@code 前移 = 满量 × sqrt(1 - (1 - u)²)}，即"前移领先、下潜滞后"的那条
 * 四分之一圆弧（弧凸向前上方）。因为垂直与水平是<b>同一个 u 的两个函数</b>，起身在构造上就是趴下的倒放，
 * 两条轨迹必然重合。曾经两条轴各自维护时钟（垂直 0.70 / 水平 0.50 指数），才使
 * 趴下弧与起身弧关于正方形中心 180° 对称地错开。逐 tick 计算目标、帧内按 partialTick
 * 插值，与原版相机眼高的 eyeHeightOld/eyeHeight 同构，帧率无关、无步进。</p>
 *
 * <p><b>防穿墙</b>：前移沿水平朝向（yaw）。为杜绝前移后视野边缘看到墙内，从"前移后的
 * 相机位置"按玩家真实渲染 FOV 与屏幕宽高比换算，发射 9 条射线覆盖视野：
 * 屏幕中心 + 四个角 + 四条边的中点。任一方向在 FOV_PROBE 内撞到方块即判断会透视，
 * 用二分求出最大"安全前移量"。墙距是纯空间量（与过渡进度无关），按满配置前移量
 * 搜索、逐 tick 指数平滑仅用于消除转头/贴墙时的跳变；开阔地恒为满值，不干扰过渡
 * 曲线。最终前移 = min(过渡曲线, 平滑墙距)。</p>
 *
 * <p><b>滑铲视角弹跳</b>：叠在眼高轨迹上的一发<b>小</b>竖直偏移——入场后先掉到轨迹之下
 * （深度 = {@code camera.slide_view_bob_amplitude}，默认 0.03 格，与原版走路晃动同量级），
 * 再弹起越过轨迹、回到轨迹，一次即收。整条曲线只是滑铲年龄 {@code SlideData#ticks} 的函数，
 * 结构上不存在第二发（见 {@link #bounceOffset}）；站立→滑铲那段大幅下潜不归它管，那是
 * {@link AnimationController} 的眼高平滑。只改相机位置的竖直分量
 * （纯上下平移，<b>不含任何滚转/倾斜</b>），不写 {@code Entity.eyeHeight} 字段——那个字段还经
 * {@code getEyePosition()} 参与 TaCZ 的弹道/近战原点与爆头判定，弹跳只属于本相机。
 * 帧内合成见 {@link #bobOffset}。</p>
 *
 * <p><b>竖直防穿墙</b>：进入/退出滑铲、趴下/起身（含飞扑）这几段过渡里，相机沿竖直方向
 * 走过眼高轨迹，而轨迹的端点（滑铲眼高 0.8）与本模组的滑铲碰撞箱同高，<b>不再由碰撞箱兜底</b>；
 * 原版相机自己也没有任何竖直检测（1.20.1 的 {@code Camera#tick} 只做指数平滑）。所以这里对
 * 本帧最终相机位置补一道竖直夹取：相机上方（含 margin 内的相邻格）有碰撞形状罩着时，按
 * 该形状的下表面把相机压回去，见 {@link #verticalGuard}。水平前移仍由上面那套 9 射线探测
 * 负责，两者叠加在同一个偏移向量上，都只作用于本地玩家相机。</p>
 */
public final class CameraOffsetHandler {

    /** 视野内探测长度（格）：该距离内有墙则视为会透视穿墙，收缩前移 */
    private static final double FOV_PROBE = 0.16D;

    /**
     * 竖直防穿墙安全间距（格）：相机必须留在上方几何体<b>下表面</b>这么远之下，
     * 否则近裁剪面会贴进天花板，看到一片实心。
     */
    private static final double HEADROOM_MARGIN = 0.05D;

    /** 二分迭代次数，决定安全前移量精度 */
    private static final int BINARY_ITER = 8;

    /** 墙距逐 tick 指数平滑系数（0~1，越小越顺滑、越大反应越快） */
    private static final double SAFE_SMOOTH = 0.5D;

    /**
     * 下潜段时长（tick）：弹跳偏移从 0 掉到最深点所用的 tick 数。
     *
     * <p>时长是<b>固定拍数</b>，不随幅度变：整发弹跳只有百分之几格，若照搬原版重力
     * 0.08 格/tick²，0.03 格不到 1 tick 就掉到底，整发短到根本看不见，而且"改幅度"会
     * 连带把时长一起改掉。固定拍数后，幅度那个配置项只管大小、不管快慢。</p>
     */
    private static final int BOB_DIVE_TICKS = 3;

    /** 弹起段时长（tick）：从最深点越过轨迹、再并回轨迹所用的 tick 数 */
    private static final int BOB_REBOUND_TICKS = 5;

    /**
     * 弹起段的衰减指数：crest = 2^−该值 ≈ 0.35 倍下潜深度。
     * 取 1.5 时"离开谷底"与"落回轨迹"两端的瞬时速度都为 0，两个极值因此都是<b>停留</b>
     * 而不是掠过，见 {@link #bounceOffset}。
     */
    private static final double BOB_REBOUND_DAMP = 1.5D;

    /**
     * 离场/关闭/锁镜时弹跳偏移的指数收敛系数（0~1）：偏移不硬切，逐 tick 乘
     * {@code 1 - 该值} 回到 0，相机便慢慢并回眼高轨迹本身。0.15 ≈ 4 tick 半衰。
     */
    private static final double BOB_RELEASE_FACTOR = 0.15D;

    /** 上一 tick 的前移目标（帧内插值起点，与原版相机 eyeHeightOld 同构） */
    private static double prevTickOffset;

    /** 本 tick 的前移目标 */
    private static double currTickOffset;

    /** 上一 tick 的平滑墙距（帧内插值起点） */
    private static double prevSafe;

    /** 本 tick 的平滑墙距 */
    private static double currSafe;

    /**
     * 上一 tick / 本 tick 的弹跳竖直偏移（格，叠加在眼高轨迹<b>之上</b>的增量，负=低于轨迹）。
     * 曲线本身不在这里推进，只按 {@code SlideData#ticks}（滑铲自己的年龄）取值，
     * 见 {@link #bounceOffset}；帧内按 partialTick 线性插值，与原版相机
     * eyeHeightOld/eyeHeight 同构，所以帧率无关、进出无步进。
     */
    private static double bobOffPrev;
    private static double bobOffCurr;

    /**
     * 本段滑铲是否已因举镜（TaCZ）锁掉弹跳。与相机倾斜的 {@code SLIDE_TILT_CANCELED}
     * 同一套语义：只要在这段滑铲里举起过枪镜，剩余时间一律不再弹，松开枪镜也不恢复；
     * 滑铲结束复位。
     */
    private static boolean bobAimCanceled;

    private static LocalPlayer lastPlayer;
    private static int lastTickCount = -1;

    /** 本帧实际施加的前移量（仅诊断用：/pas_state 打轨迹点） */
    private static double lastApplied;

    /** 供 /pas_state 读取本帧真实前移量，与姿态量 u 一起构成轨迹采样点 */
    public static double lastAppliedOffset() {
        return lastApplied;
    }

    /** 本帧实际施加的弹跳竖直偏移（不含防穿墙夹取，仅诊断用：示数器 HUD） */
    private static double lastBob;

    /** 示数器 HUD 读取本帧弹跳偏移目标值，与"相机实测视高"对照才能看出有没有被吃掉 */
    public static double lastBobOffset() {
        return lastBob;
    }

    private CameraOffsetHandler() {
    }

    /**
     * 计算本帧相机偏移。返回 null 表示无偏移。
     */
    public static Vec3 computeOffset(Camera camera, Entity entity, float partialTick) {
        if (!(entity instanceof LocalPlayer player)) {
            resetState();
            return null;
        }
        if (player != lastPlayer) {
            resetState();
            lastPlayer = player;
        }

        double maxOffset = ModConfigs.CLIENT.proneCameraOffset.get();
        // 前移方向取水平朝向（yaw），视角垂直时仍稳定，避免前移瞬移失效。
        float yaw = entity.getViewYRot(partialTick);
        float pitch = entity.getViewXRot(partialTick);

        // 逐 tick 推进前移目标与墙距；帧间按 partialTick 插值（帧率无关、无步进）
        if (player.tickCount != lastTickCount) {
            lastTickCount = player.tickCount;
            prevTickOffset = currTickOffset;
            currTickOffset = computeTickTarget(player, maxOffset);
            // 用 GameRenderer 实际的渲染 FOV（含疾跑/平滑等动态倍率），让采样角与真实投影一致
            float renderFov = (float) ((GameRendererAccessor) Minecraft.getInstance().gameRenderer)
                    .pas$getFov(camera, partialTick, true);
            double wallLimit = maxSafeOffset(player, camera.getPosition(), yaw, pitch, renderFov, maxOffset);
            prevSafe = currSafe;
            if (Math.abs(wallLimit - currSafe) < 0.005D) {
                currSafe = wallLimit;
            } else {
                currSafe += (wallLimit - currSafe) * SAFE_SMOOTH;
            }
            advanceSlideBob(player);
        }

        double offset = Mth.lerp(partialTick, prevTickOffset, currTickOffset);
        double applied = 0.0D;
        if (offset >= 0.005D) {
            // 不清零墙距：站立时逐 tick 持续跟踪当前墙距，下次趴下无陈旧值
            double safe = Mth.lerp(partialTick, prevSafe, currSafe);
            applied = Math.min(offset, safe);
            if (applied < 0.005D) {
                applied = 0.0D;
            }
        }
        lastApplied = applied;
        Vec3 direction = Vec3.directionFromRotation(0.0F, yaw);
        double bob = bobOffset(partialTick);
        lastBob = bob;
        double y = bob;
        if (AnimationController.ownsCameraVertical(player)) {
            // 竖直防穿墙对"最终相机位置"生效：前移与晃动都可能把相机顶进天花板。
            // 必须在那个"无偏移就返回 null"的短路之前求值——前移量配成 0 且不晃动时，
            // 起身抬眼顶到天花板仍是要拦的情形。
            Vec3 finalPos = camera.getPosition().add(direction.scale(applied)).add(0.0D, bob, 0.0D);
            y += verticalGuard(entity, finalPos);
        }
        if (applied < 0.005D && Math.abs(y) < 1.0E-4D) {
            return null;
        }
        // 晃动与防穿墙夹取都只是平移相机、不旋转：不引入任何滚转/倾斜
        return direction.scale(applied).add(0.0D, y, 0.0D);
    }

    private static void resetState() {
        prevTickOffset = 0.0D;
        currTickOffset = 0.0D;
        prevSafe = 0.0D;
        currSafe = 0.0D;
        lastTickCount = -1;
        bobOffPrev = 0.0D;
        bobOffCurr = 0.0D;
        bobAimCanceled = false;
    }

    /**
     * 本 tick 的前移目标：满配置量 × 弧线形状(姿态量 u)。
     *
     * <p>u 与垂直眼高同源（{@link AnimationController#proneAmount}），这里只做一次
     * 空间形状映射 {@code sqrt(1 - (1 - u)²)}：u 是已实现的下潜比例，前移量按四分之一圆
     * 跟上，所以"前移领先、下潜滞后"（弧凸向前上方）；起身是同一个 u 反向走过同一条曲线。
     * 换掉旧的 {@code 1 - sqrt(1 - u²)} 只是把弧绕正方形对角翻成补弧，两条轴共用 u 的
     * 对称性不受影响。</p>
     */
    private static double computeTickTarget(LocalPlayer player, double maxOffset) {
        float u = AnimationController.proneAmount(player);
        if (u <= 0.0F) {
            return 0.0D;
        }
        double du = Mth.clamp(u, 0.0F, 1.0F);
        double rem = 1.0D - du;
        double shaped = Math.sqrt(Math.max(0.0D, 1.0D - rem * rem));
        return maxOffset * shaped;
    }

    /**
     * 逐 tick 推进滑铲入场的<b>一次性</b>弹跳（只作用于本地玩家相机）。
     *
     * <p>曲线不自己走时钟：整发弹跳是滑铲年龄 {@link SlideData#ticks} 的纯函数
     * （{@link #bounceOffset}），入场起算 0 → 下潜到 −幅度 → 弹起越过 +幅度×0.35 → 归 0，
     * 此后恒为 0。所以"一次滑铲只有一发"是结构上的必然，不可能跑完又起第二发。</p>
     *
     * <ul>
     *   <li><b>只是叠在轨迹上的小晃动</b>：站立→滑铲那段大幅下潜本来就由眼高轨迹
     *       （{@link AnimationController} 的逐 tick 平滑）走完，这里只在那条轨迹上再叠一个
     *       百分之几格的竖直增量，量级与原版走路晃动相当。相机 Y = 眼高 + 本偏移，帧内两者
     *       各按 partialTick 线性插值，波形帧率无关。眼高字段本身不碰——TaCZ 的弹道/近战
     *       原点与爆头判定都读它。</li>
     *   <li><b>幅度只管大小</b>：下潜深度 = {@code camera.slide_view_bob_amplitude}，弹起 crest
     *       ≈ 它 × 0.35（由 {@link #BOB_REBOUND_DAMP} 定）；两段拍数由
     *       {@link #BOB_DIVE_TICKS} 与 {@link #BOB_REBOUND_TICKS} 钉死，改幅度不改快慢。
     *       配 0 即无弹跳。</li>
     *   <li><b>离场缓慢并回</b>：滑铲结束、关掉开关或本段被举镜锁掉时，残余偏移按
     *       {@link #BOB_RELEASE_FACTOR} 指数收敛到 0，相机慢慢并回眼高轨迹本身——
     *       弹跳没走完就离场也不会看到视角被硬拽回去。</li>
     *   <li><b>举镜</b>：与滑铲相机倾斜同一套整段锁定语义，见 {@link #bobAimCanceled}。</li>
     * </ul>
     */
    private static void advanceSlideBob(LocalPlayer player) {
        SlideData data = ((IPronePlayer) player).pas$slideData();
        boolean sliding = data.sliding;
        if (sliding) {
            // 举镜锁定与倾斜同步：本段滑铲举过镜就整段锁掉，之后松开也不再恢复
            if (TaCZCompat.isAiming(player)) {
                bobAimCanceled = true;
            }
        } else {
            bobAimCanceled = false;
        }

        double prev = bobOffCurr;
        double next;
        if (sliding && ModConfigs.CLIENT.slideViewBobEnabled.get() && !bobAimCanceled) {
            next = bounceOffset(data.ticks);
        } else {
            // 不在"本段滑铲且未被锁掉"的状态里就不再接收支线，残余偏移指数并回，不硬切
            next = prev * (1.0D - BOB_RELEASE_FACTOR);
            if (Math.abs(next) < 5.0E-4D) {
                next = 0.0D;
            }
        }
        bobOffPrev = prev;
        bobOffCurr = next;
    }

    /**
     * 滑铲开始后第 age 个 tick 的弹跳偏移（格，负=低于眼高轨迹）：下潜段在
     * {@link #BOB_DIVE_TICKS} tick 内掉到 −幅度，弹起段越过轨迹到 +幅度×≈0.35、
     * 再并回轨迹，之后恒为 0。
     *
     * <p>两段都用<b>余弦瓣</b>而不是自由落体的抛物线，这是"配置值看着偏小"的根因所在：
     * 抛物线的极值是一个<b>点</b>，而曲线只在整 tick 采样，配 0.2 时相机真正低于
     * 75% 深度的时间只有 0.73 tick（36 ms，约 2 帧），倒是 35% 高的弹起段有 125 ms——
     * 眼睛整合到的幅度于是由小的那一瓣说了算。余弦瓣在谷底与crest附近速度趋零，
     * 极值附近停留约 2 tick，配置值才等于看得见的幅度。拍数、两极值、总时长都照旧。</p>
     */
    private static double bounceOffset(int age) {
        double dip = Math.max(0.0D, ModConfigs.CLIENT.slideViewBobAmplitude.get());
        if (dip <= 0.0D) {
            return 0.0D;
        }
        double t = (double) age;
        if (t < (double) BOB_DIVE_TICKS) {
            return -dip * (1.0D - Math.cos(Math.PI * t / (double) BOB_DIVE_TICKS)) * 0.5D;
        }
        double u = (t - (double) BOB_DIVE_TICKS) / (double) BOB_REBOUND_TICKS;
        if (u >= 1.0D) {
            return 0.0D;
        }
        // u=0 落在谷底 −dip，u=0.5 到 crest +dip·2^-1.5，u=1 回到 0；两端导数都为 0
        return -dip * Math.cos(2.0D * Math.PI * u) * Math.pow(1.0D - u, BOB_REBOUND_DAMP);
    }

    /**
     * 本帧的竖直偏移（格）：两端点按 partialTick 线性插值。相机 Y 是"插值后的眼高 +
     * 插值后的偏移"，两者相加正好落在抛物线上，所以帧率无关、进出无步进。
     * 纯竖直——不产生任何滚转或俯仰。
     */
    private static double bobOffset(float partialTick) {
        if (bobOffPrev == 0.0D && bobOffCurr == 0.0D) {
            return 0.0D;
        }
        return Mth.lerp((double) partialTick, bobOffPrev, bobOffCurr);
    }

    /**
     * 求最大的安全前移量：在 [0, maxOffset] 内二分，找到能让前移后相机位置
     * 满足 9 条覆盖视线（中心/角/边中点）均无近墙的最大距离。
     */
    private static double maxSafeOffset(Entity entity, Vec3 from, float yaw, float pitch,
                                         float renderFov, double maxOffset) {
        double lo = 0.0D;
        double hi = maxOffset;
        Vec3 horiz = Vec3.directionFromRotation(0.0F, yaw);
        for (int i = 0; i < BINARY_ITER; i++) {
            double mid = (lo + hi) * 0.5D;
            if (viewOkay(entity, from.add(horiz.scale(mid)), yaw, pitch, renderFov)) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    /**
     * 从前移后的相机位置，按真实渲染 FOV 向 9 个方向发射线检测近墙。
     *
     * 视线方向 = normalize(forward + sx*tan(半分FOV)*right + sz*tan(半垂直FOV)*camUp)
     * 其中 sx/sz 取四角 (±1,±1) 与四边中点 (±1,0)/(0,±1)，再加屏幕中心 (0,0)。
     * 任一方向在 FOV_PROBE 内撞方块，或相机已陷入实心，即返回 false。
     */
    private static boolean viewOkay(Entity entity, Vec3 viewPos, float yaw, float pitch, float renderFov) {
        // 相机已进入实心方块：无论如何都会透视，直接判不安全
        if (insideSolid(entity, viewPos)) {
            return false;
        }

        double halfH = Math.toRadians(Math.min(renderFov, 170.0D) * 0.5D);
        // 垂直张角需要屏幕宽高比换算（半垂直FOV）
        double width = Minecraft.getInstance().getWindow().getGuiScaledWidth();
        double height = Minecraft.getInstance().getWindow().getGuiScaledHeight();
        double tanH = Math.tan(halfH);
        double tanV = Math.min(tanH * height / width, Math.tan(85.0D * Math.PI / 180.0D));

        Vec3 forward = Vec3.directionFromRotation(pitch, yaw).normalize();
        Vec3 worldUp = Math.abs(forward.y) < 0.9999D ? new Vec3(0, 1, 0) : new Vec3(1, 0, 0);
        Vec3 right = forward.cross(worldUp).normalize();
        Vec3 camUp = right.cross(forward).normalize();

        // 四角 (sx,sz) = (±1, ±1)
        for (double sx : new double[]{-1, 1}) {
            for (double sz : new double[]{-1, 1}) {
                if (blocked(entity, viewPos, ray(forward, right, camUp, sx * tanH, sz * tanV))) {
                    return false;
                }
            }
        }
        // 四边中点 (sx,sz) = (±1,0) / (0,±1)
        for (int sx : new int[]{-1, 1}) {
            if (blocked(entity, viewPos, ray(forward, right, camUp, sx * tanH, 0))) {
                return false;
            }
        }
        for (int sz : new int[]{-1, 1}) {
            if (blocked(entity, viewPos, ray(forward, right, camUp, 0, sz * tanV))) {
                return false;
            }
        }
        // 屏幕中心 (0,0)
        if (blocked(entity, viewPos, forward)) {
            return false;
        }
        return true;
    }

    private static Vec3 ray(Vec3 forward, Vec3 right, Vec3 camUp, double dx, double dy) {
        return forward.add(right.scale(dx)).add(camUp.scale(dy)).normalize();
    }

    /** 相机位置所在方块是否为实心（会直接导致透视） */
    private static boolean insideSolid(Entity entity, Vec3 pos) {
        return solidAt(entity, BlockPos.containing(pos.x, pos.y, pos.z));
    }

    /** 该格是否有实体碰撞形状——有形状就会挡住视线，相机陷进去就是透视 */
    private static boolean solidAt(Entity entity, BlockPos pos) {
        var state = entity.level().getBlockState(pos);
        return !state.isAir() && !state.getCollisionShape(entity.level(), pos).isEmpty();
    }

    /**
     * 竖直防穿墙：若本帧最终相机位置陷入实心、或离上方几何体的下表面不足
     * {@link #HEADROOM_MARGIN}，返回把相机压回该下表面之下的 Y 修正（恒 ≤0）。
     *
     * <p>逐格扫描相机所在格到"相机 + margin"所在格（最多两格），取实际<b>碰撞形状</b>
     * 而不是整格：半砖、楼梯、栅栏这类只占部分的方块，其下表面在格内非整数处，按整格算
     * 会把相机白白压低半格。判定也按 XZ 过滤，只考虑真的罩在相机头上那些 box。</p>
     *
     * <p>相机已经越过 box 下表面（陷在里面）时，limit 就是那个 box 的底边，一步压出去——
     * 眼高离场速率可达 0.57 格/tick，逐帧检测必须能整段脱出，不能只退 margin。</p>
     *
     * <p>只压不抬：净空恢复后修正自动归 0，相机回到眼高轨迹本身，不残留向下偏移，也因此
     * 不需要逐 tick 平滑——修正量本身就是"越过下表面的深度"，随轨迹连续变化。</p>
     */
    private static double verticalGuard(Entity entity, Vec3 camPos) {
        Level level = entity.level();
        double[] limit = {Double.POSITIVE_INFINITY};
        BlockPos.MutableBlockPos cell = new BlockPos.MutableBlockPos(camPos.x, Mth.floor(camPos.y), camPos.z);
        int lastCell = Mth.floor(camPos.y + HEADROOM_MARGIN);
        while (cell.getY() <= lastCell) {
            VoxelShape shape = level.getBlockState(cell).getCollisionShape(level, cell);
            if (!shape.isEmpty()) {
                double cx = cell.getX();
                double cy = cell.getY();
                double cz = cell.getZ();
                shape.forAllBoxes((x1, y1, z1, x2, y2, z2) -> {
                    boolean overCamera = camPos.x >= cx + x1 && camPos.x < cx + x2
                            && camPos.z >= cz + z1 && camPos.z < cz + z2;
                    // box 顶边在相机之上 = 这块几何体罩在头上（或相机已在其中）
                    if (overCamera && camPos.y < cy + y2) {
                        limit[0] = Math.min(limit[0], cy + y1);
                    }
                });
            }
            cell.setY(cell.getY() + 1);
        }
        if (Double.isInfinite(limit[0])) {
            return 0.0D;
        }
        return Math.min(0.0D, limit[0] - HEADROOM_MARGIN - camPos.y);
    }

    private static boolean blocked(Entity entity, Vec3 pos, Vec3 dir) {
        Vec3 to = pos.add(dir.scale(FOV_PROBE));
        BlockHitResult hit = entity.level().clip(new ClipContext(
                pos, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, entity));
        return hit.getType() == HitResult.Type.BLOCK;
    }
}
