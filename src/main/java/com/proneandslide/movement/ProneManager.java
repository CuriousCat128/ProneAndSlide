package com.proneandslide.movement;

import com.proneandslide.IPronePlayer;
import com.proneandslide.SlideData;
import com.proneandslide.config.ModConfigs;
import com.proneandslide.network.ModNetwork;
import com.proneandslide.network.ServerboundActionPacket;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * 爬行（匍匐）逻辑。碰撞箱 0.6 x 0.6（见 PlayerDimensionsMixin），
 * 移动速度为原版潜行倍率（SWIMMING 姿态减速 0.3，无任何额外速度修饰——
 * 速度修饰符会连带 FOV 抖动）。
 * 状态经 SynchedData 同步，服务端权威。
 *
 * <p><b>眼高过渡（proneTransition，双端各自维护）</b>：过渡即眼高变化本身，
 * 无特殊速度、无额外锁定窗口：</p>
 * <ul>
 *   <li><b>入场（&gt;0 倒数）</b>：按下趴下键立即进入趴姿（碰撞箱/动画/姿态照常），
 *       眼高从当前值经 {@link #PRONE_EYE_TRANSITION_TICKS} 收敛到趴下眼高。</li>
 *   <li><b>离场（&lt;0 倒数）</b>：起身请求即刻翻转 prone 位（站立碰撞箱、CRAWL_OUT
 *       动画淡出），眼高从当前值同曲线同时长回升到站立眼高——趴下与起身的相机
 *       移动轨迹相同（互为倒放）、结束时间统一。</li>
 *   <li><b>起身意图（=-1 保持）</b>：头顶被阻挡时不起身，保持趴下等待让位，
 *       让位后自动开始离场。</li>
 * </ul>
 *
 * <p><b>飞扑后摇（diveRecovery）</b>：飞扑落地后 {@code dive.recovery_ticks} 内禁止
 * 起身（只能趴着），滞空不消耗。防止"飞扑末尾变趴又立即起身"沦为无后摇大跳。</p>
 */
public final class ProneManager {

    /**
     * 趴下/起身的眼高过渡时长（ticks）：原指数平滑收敛时长（约 6t）+ 2t。
     * 入场与离场共用此时长与同一条 INOUTSINE 曲线（AnimationController 插值），
     * 保证趴下与起身的相机移动轨迹相同、同起同止。配置项已按用户要求移除。
     */
    public static final int PRONE_EYE_TRANSITION_TICKS = 8;

    private ProneManager() {
    }

    /**
     * 设置爬行状态。服务端验证条件；客户端调用同样逻辑做本地预测。
     */
    public static void setProne(Player player, boolean prone) {
        setProne(player, prone, false);
    }

    /**
     * 设置爬行状态。
     *
     * @param force true 时绕过后摇并跳过眼高过渡立即生效（异常状态自动退出、滑铲入场清场用）
     */
    public static void setProne(Player player, boolean prone, boolean force) {
        IPronePlayer pronePlayer = (IPronePlayer) player;
        SlideData slideData = pronePlayer.pas$slideData();

        if (prone) {
            if (!ModConfigs.SERVER.proneEnabled.get()) {
                return;
            }
            if (pronePlayer.pas$isProne()) {
                // 已趴下：取消起身意图（-1）保持趴下；其余情况无事可做
                if (slideData.proneTransition < 0) {
                    slideData.proneTransition = 0;
                }
                return;
            }
            if (slideData.sliding) {
                return;
            }
            if (player.isInWater() || player.isPassenger() || player.isFallFlying()
                    || player.isSleeping() || !player.isAlive()) {
                return;
            }
            if (player.getAbilities().flying) {
                return;
            }
            // 滑铲（被打断/刚结束）后立即趴下：清除滑铲残余水平动量，趴下即落位。
            // 否则身体无输入仍带速滑行——观察端只能按位移判定爬行（远端 xxa/zza 恒为 0），
            // 残余滑行会被判成"主动爬行"而播放爬行循环；本地玩家读按键则为静止待机，
            // 同一玩家两端表现不一致。cooldown>0 即"刚结束滑铲"（end() 统一置位，双端一致）。
            if (slideData.cooldown > 0 && player.onGround()) {
                Vec3 motion = player.getDeltaMovement();
                player.setDeltaMovement(0.0D, motion.y, 0.0D);
            }
            pronePlayer.pas$setProne(true);
            player.setPose(Pose.SWIMMING);
            player.refreshDimensions();
            // 清掉进入爬行前残留的疾跑标志/速度加成（如飞扑时按住疾跑键进入），
            // 配合 PlayerSprintBlockMixin 拦截后续 setSprinting(true)，让爬行速率稳定为基准值。
            player.setSprinting(false);
            // 入场眼高过渡：从当前眼高收敛到趴下眼高（飞扑入场由 startDive 管理，不叠加）
            slideData.proneTransition = force ? 0 : PRONE_EYE_TRANSITION_TICKS;
        } else {
            if (!pronePlayer.pas$isProne()) {
                return;
            }
            // 已在起身流程（离场倒数或意图等待）中：忽略重复请求
            if (slideData.proneTransition < 0) {
                return;
            }
            // 飞扑后摇：非强制起身一律拒绝（这段时间只能趴着）
            if (!force && slideData.diveRecovery > 0) {
                return;
            }
            if (force || canStandUpClear(player)) {
                // 立即翻转 prone 位：站立碰撞箱、CRAWL_OUT 动画淡出、眼高开始回升（离场过渡）
                pronePlayer.pas$setProne(false);
                slideData.proneTransition = force ? 0 : -PRONE_EYE_TRANSITION_TICKS;
                slideData.diveRecovery = 0;
                if (!slideData.sliding && player.getPose() == Pose.SWIMMING) {
                    player.setPose(Pose.STANDING);
                    player.refreshDimensions();
                }
            } else {
                // 头顶受阻：记录起身意图，保持趴下等待让位（tick 中让位后自动开始离场）
                slideData.proneTransition = -1;
            }
        }
    }

    /**
     * 疾跑飞扑：快速进入趴姿并沿输入方向前冲一段。双端调用同一逻辑（客户端预测，服务端权威）。
     */
    public static void startDive(Player player) {
        IPronePlayer pronePlayer = (IPronePlayer) player;
        SlideData slideData = pronePlayer.pas$slideData();
        if (!ModConfigs.SERVER.proneEnabled.get() || !ModConfigs.SERVER.diveEnabled.get()) {
            return;
        }
        if (pronePlayer.pas$isProne() || pronePlayer.pas$isSliding()) {
            return;
        }
        if (!player.isSprinting() || !player.onGround()) {
            return;
        }
        if (player.isInWater() || player.isPassenger() || player.isFallFlying()
                || player.isSleeping() || !player.isAlive()) {
            return;
        }
        if (player.getAbilities().flying) {
            return;
        }
        pronePlayer.pas$setProne(true);
        player.setPose(Pose.SWIMMING);
        player.refreshDimensions();

        // 飞扑进入趴姿后立即清掉疾跑标志/速度加成（即将按住疾跑），保证爬行速率稳定为基准值。
        player.setSprinting(false);

        // 飞扑是激进入场：不叠加入场眼高过渡；武装落地后摇（滞空保持，落地起倒数）
        slideData.proneTransition = 0;
        slideData.diveRecovery = ModConfigs.SERVER.diveRecoveryTicks.get();

        Vec3 dir = diveDirection(player);
        double h = ModConfigs.SERVER.diveBoost.get();
        double v = ModConfigs.SERVER.diveVertical.get();
        player.setDeltaMovement(dir.x * h, v, dir.z * h);
    }

    /**
     * 飞扑方向：依据移动输入（W/A/S/D），无输入时使用视线水平方向。
     * xxa = 左右（strafe，左为正）、zza = 前后（forward，前为正）。
     */
    private static Vec3 diveDirection(Player player) {
        float xxa = player.xxa;
        float zza = player.zza;
        float len = Mth.sqrt(xxa * xxa + zza * zza);
        if (len > 0.01F) {
            float nx = xxa / len;
            float nz = zza / len;
            float yawRad = player.getYRot() * ((float) Math.PI / 180F);
            float sin = Mth.sin(yawRad);
            float cos = Mth.cos(yawRad);
            return new Vec3(nx * cos - nz * sin, 0.0D, nz * cos + nx * sin);
        }
        Vec3 look = player.getLookAngle();
        Vec3 flat = new Vec3(look.x, 0.0D, look.z);
        return flat.lengthSqr() < 1.0E-6 ? new Vec3(0, 0, 1) : flat.normalize();
    }

    /**
     * 每 tick 维护（PlayerTickEvent.END，双端）。
     */
    public static void tick(Player player) {
        IPronePlayer pronePlayer = (IPronePlayer) player;
        SlideData slideData = pronePlayer.pas$slideData();

        if (!pronePlayer.pas$isProne()) {
            // 离场过渡倒数（prone 位已翻转，眼高回升中）
            if (player.isInWater() || player.isFallFlying() || player.isPassenger()) {
                // 异常状态直接结束过渡，交还原版
                slideData.proneTransition = 0;
            } else if (slideData.proneTransition < 0) {
                slideData.proneTransition++;
            } else if (slideData.proneTransition > 0) {
                // 防御：非常规路径退出趴下时清掉残留的入场倒数
                slideData.proneTransition = 0;
            }
            return;
        }

        // 异常状态自动退出（水中、鞘翅、骑乘、睡眠、死亡）——强制立即生效，不等过渡/后摇
        if (player.isInWater() || player.isPassenger() || player.isFallFlying()
                || player.isSleeping() || !player.isAlive()) {
            setProne(player, false, true);
            return;
        }

        // 快速起身：疾跑时自动退出爬行。爬行姿态被 PlayerPoseMixin 锁定为 SWIMMING，
        // 原版 player.isSprinting() 恒为 false，因此客户端需直接检测疾跑键；服务端仍按原版判定。
        // HOLD 爬行模式强制禁用疾跑起身（双端统一判定）：否则"HOLD 按住爬行键 + 按住疾跑"
        // 会与 ClientInputHandler 的"仍按住爬行键→重新趴下"每帧互相打架，导致 pas$isProne()
        // 逐 tick 翻转、爬行动画与眼高/姿态高频抖动。HOLD 排除必须放在外层对双端生效：
        // 单人游戏 integrated server 也读客户端 proneMode，若仅客户端排除，服务端兜底
        // （isSprinting 判定）仍可能绕过排除把玩家拉起。专用服务器读不到客户端配置，
        // get() 返回默认 TOGGLE，但趴行期 isSprinting 被 PlayerSprintBlockMixin 恒置
        // false，兜底不会触发，行为安全。
        if (ModConfigs.SERVER.proneSprintStandUp.get()
                && ModConfigs.CLIENT.proneMode.get() != ModConfigs.ProneMode.HOLD) {
            // 已在起身流程（离场倒数/意图/后摇）中不再重复触发（setProne 会拒绝，但客户端会每 tick 重发包）
            boolean standUpPending = slideData.proneTransition < 0 || slideData.diveRecovery > 0;
            if (player.level().isClientSide) {
                if (ClientSideActions.isLocalSprintKeyDown(player) && !standUpPending) {
                    setProne(player, false);
                    ModNetwork.CHANNEL.sendToServer(
                            new ServerboundActionPacket(ServerboundActionPacket.SET_PRONE, false));
                    return;
                }
            } else if (player.isSprinting()) {
                setProne(player, false);
            }
        }

        // 飞扑后摇：仅着地时倒数（滞空保持满值，落地起 N tick 内只能趴着）
        if (slideData.diveRecovery > 0 && player.onGround()) {
            slideData.diveRecovery--;
        }

        // 眼高过渡倒数
        if (slideData.proneTransition > 0) {
            // 入场过渡（眼高下降中）
            slideData.proneTransition--;
        } else if (slideData.proneTransition == -1) {
            // 起身意图：头顶让位后自动开始离场过渡
            if (canStandUpClear(player)) {
                pronePlayer.pas$setProne(false);
                slideData.proneTransition = -PRONE_EYE_TRANSITION_TICKS;
                if (!slideData.sliding && player.getPose() == Pose.SWIMMING) {
                    player.setPose(Pose.STANDING);
                    player.refreshDimensions();
                }
            }
        } else if (slideData.proneTransition < -1) {
            // 防御：prone 位为 true 时不应出现离场倒数
            slideData.proneTransition = 0;
        }
    }

    /**
     * 起身是否无碰撞阻挡（站立碰撞箱能放下）。
     */
    private static boolean canStandUpClear(Player player) {
        AABB box = player.getDimensions(Pose.STANDING)
                .makeBoundingBox(player.getX(), player.getY(), player.getZ());
        return player.level().noCollision(player, box);
    }
}
