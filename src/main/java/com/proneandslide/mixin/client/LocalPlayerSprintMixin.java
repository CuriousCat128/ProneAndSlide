package com.proneandslide.mixin.client;

import com.proneandslide.config.ModConfigs;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec2;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 全向移动：任意方向（侧移、后退）输入都可以启动并保持疾跑，
 * 速度与前方疾跑一致（原版 moveRelative 对单位化输入向量施加同一速度）。
 *
 * <p><b>保持疾跑不能 @Redirect 那个 hasForwardImpulse 调用</b>：DoubleTime 的
 * OmniMovementMixin 也重定向了 aiStep 里同一条指令；Mixin 对同一指令只允许一个
 * 重定向器，两边默认优先级都是 1000，后应用的一方被跳过并因 require=1 硬崩。
 * 这里改为改写原版疾跑保持判定的布尔局部量：aiStep 中
 * {@code flag7 = !input.hasForwardImpulse() || !food}（第一个 istore 到 slot 9），
 * 全向输入时把它按 {@code hasForwardImpulse()==true} 的等价结果重算，
 * 与任何重定向该调用的模组都能共存。</p>
 */
@Mixin(LocalPlayer.class)
public abstract class LocalPlayerSprintMixin {

    /**
     * 疾跑启动判定：原版要求前进输入 >= 0.8，全向模式下任意分量绝对值 >= 0.8 即可
     * （后退输入 forwardImpulse 为负，因此需要取绝对值）。
     */
    @Inject(method = "hasEnoughImpulseToStartSprinting", at = @At("HEAD"), cancellable = true)
    private void pas$omniSprintStart(CallbackInfoReturnable<Boolean> cir) {
        if (!ModConfigs.SERVER.omniEnabled.get()) {
            return;
        }
        LocalPlayer self = (LocalPlayer) (Object) this;
        if (self.input == null) {
            return;
        }
        Vec2 move = self.input.getMoveVector();
        if (Math.abs(move.x) >= 0.8F || Math.abs(move.y) >= 0.8F) {
            cir.setReturnValue(true);
        }
    }

    /**
     * 疾跑保持判定：原版 {@code flag7 = !hasForwardImpulse() || !hasEnoughFoodToStartSprinting()}，
     * 随后据此取消疾跑。全向模式下把第一项视为不成立，等价于在原版眼中"仍有前进输入"。
     *
     * <p>用 {@code @ModifyVariable} 定位 aiStep 中 flag7 的唯一一次写入（第一个写入 slot 9
     * 的布尔量，紧随 {@code hasEnoughFoodToStartSprinting} 调用），避开对
     * {@code Input.hasForwardImpulse()} 调用的重定向冲突。</p>
     */
    @Shadow
    protected abstract boolean hasEnoughFoodToStartSprinting();

    @ModifyVariable(
            method = "aiStep",
            at = @At(value = "STORE", ordinal = 0),
            index = 9
    )
    private boolean pas$omniSprintKeep(boolean flag7) {
        if (!ModConfigs.SERVER.omniEnabled.get()) {
            return flag7;
        }
        LocalPlayer self = (LocalPlayer) (Object) this;
        if (self.input == null) {
            return flag7;
        }
        Vec2 move = self.input.getMoveVector();
        if (move.x == 0.0F && move.y == 0.0F) {
            return flag7;
        }
        // 等同于 hasForwardImpulse() == true 时原版算出的 flag7：!true || !food
        return !this.hasEnoughFoodToStartSprinting();
    }
}
