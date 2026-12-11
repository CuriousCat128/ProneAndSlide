package com.proneandslide.mixin.client;

import com.proneandslide.IPronePlayer;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * TaCZ 兼容：解除本模组滑铲/爬行姿态下的视角俯仰限位。
 *
 * <p>TaCZ 的 {@code MouseHandlerMixin}（net.minecraft.client.MouseHandler）在持枪且
 * 姿态为 SWIMMING（不在水中）时钳制俯仰：上 45°、下 30°。该限位是为其趴下设计的，
 * 但判定条件只看 POSE，与本模组的滑铲/爬行（同样处于 SWIMMING）撞车，导致：</p>
 * <ul>
 *   <li>持枪滑铲时向上/向下看被卡住；</li>
 *   <li>持枪爬行时同样存在限位（此前已要求去除）。</li>
 * </ul>
 *
 * <p>TaCZ 的 {@code getCrawlPitch} 是其 mixin 合并进 {@code MouseHandler} 的私有静态方法，
 * 超限时把视角增量钳为 0。此处在本模组姿态（滑铲或爬行）激活时直接返回未钳制的输入，
 * 保留 TaCZ 的变焦灵敏度缩减、仅去掉趴下限位。</p>
 *
 * <p><b>1.2.0 改了签名</b>：1.1.x 是
 * {@code getCrawlPitch(LocalPlayer, double pitchDelta, double sensitivity)}，
 * 方法自己乘灵敏度；1.2.0 变成 {@code getCrawlPitch(LocalPlayer, double pitch)}，
 * 灵敏度已由调用方乘好，且钳制目标改为可配置的 {@code SyncConfig.CRAWL_MAX_*_ANGLE}。
 * 两个签名各留一条注入（显式描述符 + {@code require = 0}）：版本对不上的那条静默跳过，
 * 对上的那条原样放行输入，两种版本都能解除限位。</p>
 *
 * <p><b>优先级说明：</b>mixin 按优先级升序应用（低优先级先应用），本 mixin 声明
 * {@code priority = 1100}（TaCZ 默认 1000），确保在 TaCZ 之后应用、能找到被合并进
 * 目标类的 {@code getCrawlPitch} 方法。未安装 TaCZ 时该方法不存在，
 * {@code require = 0} 使注入静默跳过、不影响加载。</p>
 */
@Mixin(value = MouseHandler.class, priority = 1100)
public abstract class TaCZCrawlPitchMixin {

    /** TaCZ 1.1.x：result = pitchDelta * sensitivity，超限时钳制增量。 */
    @Inject(method = "getCrawlPitch(Lnet/minecraft/client/player/LocalPlayer;DD)D",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private static void pas$freeLookDuringModPostures(LocalPlayer player, double pitchDelta, double sensitivity,
                                                       CallbackInfoReturnable<Double> cir) {
        if (player instanceof IPronePlayer prone && (prone.pas$isSliding() || prone.pas$isProne())) {
            cir.setReturnValue(pitchDelta * sensitivity);
        }
    }

    /** TaCZ 1.2.0+：入参已乘过变焦灵敏度，直接放行。 */
    @Inject(method = "getCrawlPitch(Lnet/minecraft/client/player/LocalPlayer;D)D",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private static void pas$freeLookDuringModPostures120(LocalPlayer player, double pitch,
                                                          CallbackInfoReturnable<Double> cir) {
        if (player instanceof IPronePlayer prone && (prone.pas$isSliding() || prone.pas$isProne())) {
            cir.setReturnValue(pitch);
        }
    }
}
