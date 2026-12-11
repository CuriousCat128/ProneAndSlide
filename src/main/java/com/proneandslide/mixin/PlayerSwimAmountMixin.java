package com.proneandslide.mixin;

import com.proneandslide.IPronePlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 爬行且持枪（TaCZ 等枪械模组）时强制 swimAmount = 1.0，
 * 为枪械渲染提供 -90 度俯卧旋转基础。
 * getSwimAmount(F)F 声明在 LivingEntity 中，因此目标为 LivingEntity。
 */
@Mixin(LivingEntity.class)
public abstract class PlayerSwimAmountMixin {

    @Inject(method = "getSwimAmount(F)F", at = @At("HEAD"), cancellable = true)
    private void pas$proneSwimAmount(float partialTick, CallbackInfoReturnable<Float> cir) {
        LivingEntity self = (LivingEntity) (Object) this;
        if (self instanceof Player player && player instanceof IPronePlayer prone
                && prone.pas$isProne() && pas$holdingGun(player)) {
            cir.setReturnValue(1.0F);
        }
    }

    @Unique
    private static boolean pas$holdingGun(Player player) {
        return pas$isGun(player.getItemInHand(InteractionHand.MAIN_HAND))
                || pas$isGun(player.getItemInHand(InteractionHand.OFF_HAND));
    }

    @Unique
    private static boolean pas$isGun(ItemStack stack) {
        if (stack.isEmpty()) {
            return false;
        }
        var key = net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(stack.getItem());
        // 宽松匹配常见枪械模组的命名空间
        return key != null && key.getNamespace().contains("tacz");
    }
}
