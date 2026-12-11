package com.proneandslide.mixin;

import com.proneandslide.IPronePlayer;
import com.proneandslide.SlideData;
import com.proneandslide.config.ModConfigs;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 滑铲中或滑铲结束后的跳跃窗口内跳跃时，水平速度继承滑铲末端速度。
 */
@Mixin(LivingEntity.class)
public abstract class PlayerJumpMixin {

    /** 匍匐（爬行）期间禁止跳跃，客户端与服务端均生效 */
    @Inject(method = "jumpFromGround", at = @At("HEAD"), cancellable = true)
    private void pas$blockJumpWhenProne(CallbackInfo ci) {
        LivingEntity self = (LivingEntity) (Object) this;
        if (self instanceof IPronePlayer player && player.pas$isProne()) {
            ci.cancel();
        }
    }

    @Inject(method = "jumpFromGround", at = @At("RETURN"))
    private void pas$slideJump(CallbackInfo ci) {
        LivingEntity self = (LivingEntity) (Object) this;
        if (!(self instanceof IPronePlayer player)) {
            return;
        }
        SlideData data = player.pas$slideData();
        if (data.sliding || data.jumpWindow > 0) {
            Vec3 inherit = data.sliding ? data.dir.scale(data.speed) : data.jumpVec;
            double boost = ModConfigs.SERVER.slideJumpBoost.get();
            Vec3 motion = self.getDeltaMovement();
            self.setDeltaMovement(inherit.x * boost, motion.y, inherit.z * boost);
        }
    }
}
