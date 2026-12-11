package com.proneandslide.mixin;

import com.proneandslide.IPronePlayer;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 滑铲时碰撞箱 0.6(宽) x 0.8(高)，爬行时 0.6 x 0.6。
 * 通过 getDimensions 覆盖实现，所有端一致（SynchedData 驱动）。
 */
@Mixin(Player.class)
public abstract class PlayerDimensionsMixin {

    @Inject(method = "getDimensions", at = @At("HEAD"), cancellable = true)
    private void pas$getDimensions(Pose pose, CallbackInfoReturnable<EntityDimensions> cir) {
        IPronePlayer player = (IPronePlayer) this;
        if (player.pas$isSliding()) {
            cir.setReturnValue(EntityDimensions.scalable(0.6F, 0.8F));
        } else if (player.pas$isProne()) {
            cir.setReturnValue(EntityDimensions.scalable(0.6F, 0.6F));
        }
    }
}
