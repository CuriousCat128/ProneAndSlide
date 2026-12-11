package com.proneandslide.client;

import com.proneandslide.IPronePlayer;
import com.proneandslide.SlideData;
import com.proneandslide.config.ModConfigs;
import com.proneandslide.mixin.client.KeyMappingAccessor;
import com.proneandslide.movement.ClientSideActions;
import com.proneandslide.movement.SlideManager;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/**
 * {@link ClientSideActions} 的客户端实现。本类含 {@code net.minecraft.client.*} 引用，
 * 只允许在客户端被加载（ClientSetup 安装实例）；公共逻辑一律经桥接接口调用。
 */
public final class ClientSideActionsImpl implements ClientSideActions.Impl {

    public static final ClientSideActionsImpl INSTANCE = new ClientSideActionsImpl();

    private ClientSideActionsImpl() {
    }

    @Override
    public boolean isLocalPlayer(Player player) {
        return player instanceof LocalPlayer;
    }

    @Override
    public boolean isLocalSprintKeyDown(Player player) {
        Minecraft mc = Minecraft.getInstance();
        return mc.player == player && mc.options.keySprint.isDown();
    }

    @Override
    public boolean handleSlideJump(Player player) {
        if (!(player instanceof LocalPlayer lp) || !lp.input.jumping) {
            return false;
        }
        IPronePlayer pronePlayer = (IPronePlayer) lp;
        SlideData data = pronePlayer.pas$slideData();
        if (!data.sliding) {
            return false;
        }
        // 滑铲跳跃：本地玩家在滑铲中按下跳跃键即起跳，方向按当前按键（W/A/S/D）相对朝向计算，
        // 无按键时沿用滑铲方向，水平速度继承滑铲末端速度（任意方向均可跳出）。
        // 直接在客户端处理，不依赖原版 jumpFromGround 对方向/姿态的限制；服务端随 motion.y 检测随后收尾。
        double power = 0.42D; // 原版跳跃初速度
        Vec3 inherit = jumpDir(lp, data).scale(data.speed).scale(ModConfigs.SERVER.slideJumpBoost.get());
        lp.setDeltaMovement(inherit.x, power, inherit.z);
        SlideManager.end(lp, true);
        resumeRunningAfterJump(lp); // 滑铲跳后为站姿并自动疾跑（TOGGLE 潜行）
        data.jumpVec = inherit;
        data.jumpWindow = SlideManager.JUMP_WINDOW_TICKS;
        return true;
    }

    @Override
    public void clearCrouchState(Player player) {
        if (!player.level().isClientSide || !(player instanceof LocalPlayer lp)) {
            return;
        }
        // 潜行键在开启"切换潜行"时是 ToggleKeyMapping，其 setDown(false) 会把状态再次翻转，
        // 不能用于解除；故直接改写 KeyMapping.isDown 字段强行清除切换态，并同步清掉
        // input.shiftKeyDown。此后 KeyboardInput.tick 读到未按下，LocalPlayer.isCrouching()
        // 随之返回 false，玩家恢复站立而非停留潜行。
        //
        // 仅对本地玩家生效；被打断到爬行等保留潜行意图的路径不走此清理。
        Minecraft mc = Minecraft.getInstance();
        if (mc.options == null) {
            return;
        }
        KeyMapping shift = mc.options.keyShift;
        if (shift != null) {
            ((KeyMappingAccessor) (Object) shift).pas$setDownField(false);
        }
        lp.input.shiftKeyDown = false;
    }

    /**
     * 滑铲跳跃方向：优先按当前按键（W/A/S/D）相对玩家朝向计算出的世界方向，
     * 无按键时沿用滑铲方向（继承滑铲末端动量）。返回水平单位向量。
     */
    private static Vec3 jumpDir(LocalPlayer lp, SlideData data) {
        float xxa = lp.xxa;
        float zza = lp.zza;
        float len = Mth.sqrt(xxa * xxa + zza * zza);
        if (len < 0.01F) {
            Vec3 d = data.dir;
            return d.lengthSqr() < 1.0E-6 ? new Vec3(0, 0, 1) : d.normalize();
        }
        float nx = xxa / len;
        float nz = zza / len;
        float yawRad = Mth.DEG_TO_RAD * lp.getYRot();
        float sin = Mth.sin(yawRad);
        float cos = Mth.cos(yawRad);
        // 输入向量（前=+z，左=+x）相对朝向旋转到世界坐标
        return new Vec3(nx * cos - nz * sin, 0.0D, nz * cos + nx * sin);
    }

    /**
     * 滑铲跳离后以奔跑方式落地并解除潜行（修复 TOGGLE 潜行下滑铲跳会滞留蹲姿但站姿眼高的问题）。
     * 仅本地玩家、且滑铲模式为 TOGGLE 时生效。
     */
    private static void resumeRunningAfterJump(Player player) {
        if (!player.level().isClientSide || !(player instanceof LocalPlayer)) {
            return;
        }
        if (ModConfigs.CLIENT.slideMode.get() != ModConfigs.SlideTriggerMode.TOGGLE) {
            return;
        }
        INSTANCE.clearCrouchState(player);
        player.setSprinting(true);
    }
}
