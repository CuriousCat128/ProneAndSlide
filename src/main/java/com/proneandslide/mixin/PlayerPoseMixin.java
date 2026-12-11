package com.proneandslide.mixin;

import com.proneandslide.IPronePlayer;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 双端姿态锁定：滑铲/爬行期间强制 SWIMMING 姿态。
 *
 * 根因修复：Forge 的 forcedPose 是服务端本地字段，不会同步到客户端。
 * 仅靠服务端 setForcedPose 时，客户端姿态自动机每 tick 把 pose 打回
 * STANDING，pose 在网络同步与本地自动机之间反复翻转，造成：
 * - 模型姿势跳变（滑铲启动时的多余旋转）
 * - eyeHeight 在 0.4/1.62 间摇摆（爬行相机高度不变、模型抽搐）
 *
 * 本 mixin 基于 SynchedData 同步的位标志（双端一致）在 updatePlayerPose
 * 入口直接锁定姿态，消除摇摆。
 */
@Mixin(Player.class)
public abstract class PlayerPoseMixin {

    @Inject(method = "updatePlayerPose", at = @At("HEAD"), cancellable = true)
    private void pas$lockSwimmingPose(CallbackInfo ci) {
        IPronePlayer player = (IPronePlayer) this;
        if (player.pas$isSliding() || player.pas$isProne()) {
            Player self = (Player) (Object) this;
            if (self.getPose() != Pose.SWIMMING) {
                self.setPose(Pose.SWIMMING);
                self.refreshDimensions();
            }
            ci.cancel();
        }
        // 非激活状态走原版自动机，pose 自动恢复 STANDING（含尺寸刷新）
    }
}
