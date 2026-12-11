package com.proneandslide.movement;

import com.proneandslide.IPronePlayer;
import com.proneandslide.SlideData;
import com.proneandslide.config.ModConfigs;
import com.proneandslide.network.ClientboundSlideResultPacket;
import com.proneandslide.network.ModNetwork;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.network.PacketDistributor;

/**
 * 滑铲核心逻辑。服务端为权威模拟，客户端运行同一套代码做本地预测；
 * 权威状态（sliding 标志）通过 SynchedData 广播。
 *
 * 速度约定：配置使用 m/s，游戏内部为 blocks/tick（1 m/s = 0.05 b/t）。
 */
public final class SlideManager {

    /** 滑铲结束后的跳跃窗口（ticks） */
    public static final int JUMP_WINDOW_TICKS = 8;
    /** 滑铲冷却（ticks），防止抖动连发 */
    private static final int COOLDOWN_TICKS = 5;
    /** 服务端允许的最大入场水平速度（防作弊 clamp，b/t） */
    private static final double MAX_ENTRY_SPEED = 0.65D;

    private SlideManager() {
    }

    // =====================================================================
    // 触发
    // =====================================================================

    /**
     * 尝试开始滑铲。
     *
     * @param sendResult 服务端验证后是否回发结果包（客户端预测调用时传 false）
     */
    public static void tryStart(Player player, boolean sendResult) {
        IPronePlayer pronePlayer = (IPronePlayer) player;
        if (canStart(player, pronePlayer.pas$slideData())) {
            start(player);
            if (sendResult && !player.level().isClientSide) {
                ModNetwork.CHANNEL.send(PacketDistributor.PLAYER.with(() -> (ServerPlayer) player),
                        new ClientboundSlideResultPacket(true));
            }
        } else if (sendResult && !player.level().isClientSide) {
            ModNetwork.CHANNEL.send(PacketDistributor.PLAYER.with(() -> (ServerPlayer) player),
                    new ClientboundSlideResultPacket(false));
        }
    }

    /**
     * 是否满足滑铲触发条件。客户端与服务端使用同一判定（服务端为准）。
     */
    public static boolean canStart(Player player, SlideData data) {
        if (!ModConfigs.SERVER.slideEnabled.get()) {
            return false;
        }
        if (data.sliding || data.cooldown > 0) {
            return false;
        }
        if (!player.isSprinting() || !player.onGround()) {
            return false;
        }
        if (player.isInWater() || player.onClimbable() || player.isPassenger()
                || player.isFallFlying() || player.isSleeping() || !player.isAlive()) {
            return false;
        }
        return !player.getAbilities().flying;
    }

    /**
     * 滑铲的理论最高初速（b/t）：入场水平速度上限 + 初始推进。
     * 相机视角晃动据此把幅度归一化（达到该速度时晃动幅度取满值，见 CameraOffsetHandler）。
     */
    public static double maxEntrySpeed() {
        return MAX_ENTRY_SPEED + ModConfigs.SERVER.slideInitialBoost.get() / 20.0D;
    }

    private static void start(Player player) {
        IPronePlayer pronePlayer = (IPronePlayer) player;
        SlideData data = pronePlayer.pas$slideData();

        // 爬行中疾跑起身，随后滑铲：滑铲是激进动作，强制立即清场（不等起身过渡/后摇）
        if (pronePlayer.pas$isProne()) {
            ProneManager.setProne(player, false, true);
        }

        Vec3 dir = computeSlideDirection(player);
        double boost = ModConfigs.SERVER.slideInitialBoost.get() / 20.0D;
        double currentSpeed = player.getDeltaMovement().horizontalDistance();
        double clamped = Math.min(currentSpeed, MAX_ENTRY_SPEED);
        double startSpeed = (clamped + boost) * gunSlowFactor(player);

        data.sliding = true;
        data.ticks = 0;
        data.dir = dir;
        data.speed = startSpeed;
        data.reflected = false;

        player.setSprinting(true);
        pronePlayer.pas$setSliding(true);
        player.setPose(Pose.SWIMMING);
        player.refreshDimensions();

        Vec3 motion = player.getDeltaMovement();
        player.setDeltaMovement(dir.x * startSpeed, motion.y, dir.z * startSpeed);

        if (!player.level().isClientSide) {
            // 对除本人外的玩家播放音效；本地玩家的音效由客户端按配置播放
            player.level().playSound(player, player.getX(), player.getY(), player.getZ(),
                    SoundEvents.GENERIC_SMALL_FALL, SoundSource.PLAYERS, 0.5F, 0.8F);
        }
    }

    /**
     * 根据移动输入（W/A/S/D）计算滑铲方向，支持全向（前/左/右/后）；无输入时使用视线水平方向。
     * xxa = 左右（strafe，左为正）、zza = 前后（forward，前为正）。
     */
    private static Vec3 computeSlideDirection(Player player) {
        float xxa = player.xxa;
        float zza = player.zza;
        float len = Mth.sqrt(xxa * xxa + zza * zza);
        if (len > 0.01F) {
            float nx = xxa / len;
            float nz = zza / len;
            float yawRad = player.getYRot() * ((float) Math.PI / 180F);
            float sin = Mth.sin(yawRad);
            float cos = Mth.cos(yawRad);
            // 与 LivingEntity.getInputVector 一致的方向公式
            return new Vec3(nx * cos - nz * sin, 0.0D, nz * cos + nx * sin);
        }
        Vec3 look = player.getLookAngle();
        Vec3 flat = new Vec3(look.x, 0.0D, look.z);
        return flat.lengthSqr() < 1.0E-6 ? new Vec3(0, 0, 1) : flat.normalize();
    }

    // =====================================================================
    // 每 tick 模拟（PlayerTickEvent.END，双端）
    // =====================================================================

    /**
     * TaCZ 持枪/举镜减速系数（0~1）。
     *
     * <p>本模组滑铲直接写入 {@code deltaMovement}，不经 {@code moveRelative}，天然漏掉
     * TaCZ 对 {@code MOVEMENT_SPEED} 属性施加的减速（疾跑与爬行经 moveRelative 自动继承）。
     * 此处按"当前实际移动速度 / 冲刺基准速度"的比例还原该减速：不持枪时比例为 1（不影响滑铲），
     * 持枪/举镜等属性被 TaCZ 降低时比例 < 1，滑铲随之按同一倍率减速。范围限制在 0~1，仅减速、
     * 不加速，避免把其他增益（如速度药水）额外放大地灌进滑铲。</p>
     */
    private static double gunSlowFactor(Player player) {
        double base = player.getAttributeBaseValue(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
        // 原版疾跑以 MULTIPLY_TOTAL +0.3 作用于 MOVEMENT_SPEED，故冲刺基准 = base * 1.3。
        double reference = base * (player.isSprinting() ? 1.3 : 1.0);
        if (reference <= 1.0E-6D) {
            return 1.0D;
        }
        return Mth.clamp(player.getSpeed() / reference, 0.0D, 1.0D);
    }

    public static void tick(Player player) {
        IPronePlayer pronePlayer = (IPronePlayer) player;
        SlideData data = pronePlayer.pas$slideData();

        // 客户端收敛：权威同步位已被服务端清除（服务端先结束——客户端 TPS 偏低/网络偏移时
        // 必然发生）而本地预测仍在滑行。若不收敛，本地会持续覆盖水平速度形成"幽灵滑行"，
        // 且 requestStop/setProne 因 data.sliding 分叉而失效——玩家表现为"运动已被服务端
        // 校正停下、状态却还在滑铲，按趴下/起身全无反应"。此处一旦发现位与本地不符即立即结束，
        // 与位置校正（本就来自服务端）保持同步；服务端不会进入此分支（双端同写不存在分叉）。
        if (data.sliding && player.level().isClientSide && !pronePlayer.pas$isSliding()) {
            end(player, false);
        }

        if (!data.sliding) {
            if (data.cooldown > 0) {
                data.cooldown--;
            }
            if (data.jumpWindow > 0) {
                data.jumpWindow--;
            }
            return;
        }

        // 异常状态：水中、梯子、鞘翅、骑乘等，立即结束
        if (player.isInWater() || player.onClimbable() || player.isPassenger()
                || player.isFallFlying() || player.isSleeping() || !player.isAlive()) {
            requestStop(player);
            return;
        }

        data.ticks++;

        // 滑铲跳跃：本地玩家在滑铲中按下跳跃键即起跳（实现见客户端 ClientSideActionsImpl：
        // 公共逻辑不得引用客户端类，否则专用服务端会在此类加载时崩溃）；服务端随 motion.y 检测随后收尾。
        if (player.level().isClientSide && ClientSideActions.handleSlideJump(player)) {
            return;
        }

        // 撞墙镜面反射（反射 tick 不衰减）
        boolean reflected = handleReflection(player, data);

        // 速度衰减
        if (!reflected) {
            data.speed *= ModConfigs.SERVER.slideDecay.get();
        }

        // 结束条件：超时或速度过低（纯滑铲自然结束）
        double minSpeed = ModConfigs.SERVER.slideMinSpeed.get() / 20.0D;
        if (data.ticks > ModConfigs.SERVER.slideDuration.get() || data.speed < minSpeed) {
            ClientSideActions.clearCrouchState(player); // 自然结束必须回到站立，而非停留潜行
            requestStop(player);
            return;
        }

        // 覆盖水平速度（保持 y 分量交给原版重力/跳跃）。
        // 乘上持枪/举镜减速系数，使滑铲与疾跑/爬行享受一致的 TaCZ 减速。
        Vec3 motion = player.getDeltaMovement();
        double spd = data.speed * gunSlowFactor(player);
        player.setDeltaMovement(data.dir.x * spd, motion.y, data.dir.z * spd);

        // 滑铲中跳跃：立即结束并进入跳跃窗口（jumpFromGround 已应用继承速度）
        if (motion.y > 0.1D) {
            data.jumpVec = data.dir.scale(data.speed);
            data.jumpWindow = JUMP_WINDOW_TICKS;
            end(player, false);
        }
    }

    /**
     * 撞墙镜面反射。使用上半身碰撞箱区分真墙（完整方块）与楼梯等非实心结构，
     * 反射后速度不衰减。
     */
    private static boolean handleReflection(Player player, SlideData data) {
        if (!player.horizontalCollision) {
            return false;
        }
        if (!upperBodyHitsFullCube(player)) {
            return false;
        }
        Vec3 motion = player.getDeltaMovement();
        boolean hitX = Math.abs(motion.x) < 1.0E-7D && Math.abs(data.dir.x) > 1.0E-4D;
        boolean hitZ = Math.abs(motion.z) < 1.0E-7D && Math.abs(data.dir.z) > 1.0E-4D;
        if (!hitX && !hitZ) {
            return false;
        }
        data.dir = new Vec3(hitX ? -data.dir.x : data.dir.x, 0.0D, hitZ ? -data.dir.z : data.dir.z);
        data.reflected = true;
        return true;
    }

    /**
     * 检查玩家碰撞箱的上半身范围是否与完整方块重叠。
     */
    private static boolean upperBodyHitsFullCube(Player player) {
        AABB box = player.getBoundingBox();
        double mid = box.minY + (box.maxY - box.minY) * 0.5D;
        AABB upper = new AABB(
                box.minX - 0.05D, mid, box.minZ - 0.05D,
                box.maxX + 0.05D, box.maxY + 0.05D, box.maxZ + 0.05D);
        int minX = Mth.floor(upper.minX);
        int minY = Mth.floor(upper.minY);
        int minZ = Mth.floor(upper.minZ);
        int maxX = Mth.floor(upper.maxX);
        int maxY = Mth.floor(upper.maxY);
        int maxZ = Mth.floor(upper.maxZ);
        for (BlockPos pos : BlockPos.betweenClosed(minX, minY, minZ, maxX, maxY, maxZ)) {
            BlockState state = player.level().getBlockState(pos);
            if (state.isCollisionShapeFullBlock(player.level(), pos)) {
                return true;
            }
        }
        return false;
    }

    // =====================================================================
    // 结束 / 取消
    // =====================================================================

    /**
     * 结束滑铲。恢复疾跑，开启跳跃窗口。
     */
    public static void end(Player player, boolean jumped) {
        IPronePlayer pronePlayer = (IPronePlayer) player;
        SlideData data = pronePlayer.pas$slideData();
        if (!data.sliding) {
            return;
        }
        data.sliding = false;
        data.cooldown = COOLDOWN_TICKS;
        data.jumpVec = data.dir.scale(data.speed);
        if (data.jumpWindow <= 0 && !jumped) {
            data.jumpWindow = JUMP_WINDOW_TICKS;
        }

        pronePlayer.pas$setSliding(false);
        player.setSprinting(true); // 滑铲结束自动恢复疾跑

        // 姿态交还原版自动机（PlayerPoseMixin 不再锁定，updatePlayerPose 自动恢复）
        if (!pronePlayer.pas$isProne() && player.getPose() == Pose.SWIMMING) {
            player.setPose(Pose.STANDING);
            player.refreshDimensions();
        }
    }

    /**
     * 客户端预测被服务端拒绝时取消本地状态。
     */
    public static void cancelLocal(Player player) {
        IPronePlayer pronePlayer = (IPronePlayer) player;
        SlideData data = pronePlayer.pas$slideData();
        if (!data.sliding) {
            return;
        }
        data.sliding = false;
        data.cooldown = COOLDOWN_TICKS;
        pronePlayer.pas$setSliding(false);
        if (!pronePlayer.pas$isProne() && player.getPose() == Pose.SWIMMING) {
            player.setPose(Pose.STANDING);
            player.refreshDimensions();
        }
    }

    /**
     * 结束滑铲并（客户端侧）通知服务端收敛。所有"本地主动结束"路径共用：
     * HOLD 松开/打断/起身、自然结束、异常结束。
     *
     * <p>守卫用运行时 {@code data.sliding} 而非同步位：位与本地可能因网络时序短暂分叉
     * （服务端已结束的位已清、本地还在模拟），此时仍必须结束本地并把 STOP_SLIDE 发出，
     * 否则本地卡在滑铲状态无法退出。服务端对 STOP_SLIDE 有幂等守卫，重复/迟到均安全。</p>
     */
    public static void requestStop(Player player) {
        IPronePlayer pronePlayer = (IPronePlayer) player;
        if (!pronePlayer.pas$slideData().sliding) {
            return;
        }
        end(player, false);
        if (player.level().isClientSide) {
            ModNetwork.CHANNEL.sendToServer(
                    new com.proneandslide.network.ServerboundActionPacket(
                            com.proneandslide.network.ServerboundActionPacket.STOP_SLIDE));
        }
    }
}
