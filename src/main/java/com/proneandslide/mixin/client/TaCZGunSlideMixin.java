package com.proneandslide.mixin.client;

import com.proneandslide.IPronePlayer;
import com.proneandslide.compat.TaCZCompat;
import com.tacz.guns.client.animation.statemachine.GunAnimationStateContext;
import com.tacz.guns.resource.pojo.data.gun.GunData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * TaCZ 兼容：滑铲期间保持战术据枪/战术侧瞄（斜握）姿态。
 *
 * <p>TaCZ 第一人称枪械状态机的 {@code shouldSlide()} 返回
 * {@code isCrouching() && canSlide()}。ProneAndSlide 在滑铲时把玩家姿态锁定为
 * SWIMMING，导致 isCrouching() 变 false，于是滑铲进入中段后枪械从战术据枪
 * 突然跳回正常持枪。本 Mixin 在滑铲期间强制返回 canSlide()，让战术据枪姿态贯穿整个滑铲。</p>
 *
 * <p>@Pseudo：TaCZ 为可选依赖，未安装时本 Mixin 静默跳过，不影响 ProneAndSlide 加载。</p>
 *
 * <p>{@code require = 0} + 反射读字段：@Pseudo 只兜"类不存在"，方法/字段被 TaCZ 改名时
 * 默认 {@code defaultRequire = 1} 会让 mixin 配置 APPLY 失败、客户端启动直接崩溃
 * （Forge 内置 Mixin 0.8.5 没有 {@code @Optional} 可降级）。降级成"该条兼容不生效"
 * （此处即战术据枪在滑铲中可能跳回普通持枪）远比开不了游戏好。</p>
 *
 * <p>门控保持读瞬时滑铲标志、<b>不含</b>起身淡出尾巴：TaCZ 的 Lua 状态机据此触发
 * {@code slide_back} 复位动画，把尾巴也算进去会白白压住复位动画若干 tick。</p>
 */
@Pseudo
@Mixin(value = GunAnimationStateContext.class, remap = false)
public abstract class TaCZGunSlideMixin {

    @Inject(method = "shouldSlide", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void pas$forceTacticalHoldDuringSlide(CallbackInfoReturnable<Boolean> cir) {
        if (!(Minecraft.getInstance().cameraEntity instanceof LocalPlayer lp)
                || !(lp instanceof IPronePlayer prone) || !prone.pas$isSliding()) {
            return;
        }
        // 字段读不到（TaCZ 改名/换类型）时不接管，交回 TaCZ 原生 isCrouching() && canSlide()
        if (TaCZCompat.readField(this, "gunData") instanceof GunData gunData) {
            cir.setReturnValue(gunData.canSlide());
        }
    }
}