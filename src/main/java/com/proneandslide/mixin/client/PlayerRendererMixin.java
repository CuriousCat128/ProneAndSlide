package com.proneandslide.mixin.client;

import com.proneandslide.IPronePlayer;
import com.proneandslide.client.AnimationController;
import com.proneandslide.compat.TaCZCompat;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 中和运动姿态下的原版游泳渲染旋转（-90°），避免与本模组动画双重叠加。
 *
 * <ul>
 *   <li><b>滑铲、徒手爬行</b>：本模组的 crawl/slide 动画自带躺卧姿态，因此中和
 *       renderer 的 -90° 旋转（返回 0）。</li>
 *   <li><b>持枪爬行</b>：{@code PlayerSwimAmountMixin} 强制 {@code getSwimAmount()}=1.0，
 *       TaCZ 据此播放其 {@code lie_*} 持枪爬行动画。TaCZ 的这套动画是设计在原版 -90°
 *       渲染旋转基础上表现的（身体水平前进）；若中和掉该旋转，身体会在绕臂前进的同时
 *       保持近乎直立，看起来像"向上爬"。因此在持枪爬行时必须<b>放行</b> -90° 旋转，
 *       让 TaCZ 呈现其原本的水平爬行姿态。</li>
 * </ul>
 *
 * 仅拦截渲染路径内部对该方法的调用（本方法），TaCZ 等直接调用
 * {@code player.getSwimAmount()} 的代码不受影响。
 */
@Mixin(PlayerRenderer.class)
public abstract class PlayerRendererMixin {

    @Redirect(
            method = "setupRotations",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/player/AbstractClientPlayer;getSwimAmount(F)F")
    )
    private float pas$noSwimRenderRotation(AbstractClientPlayer player, float partialTick) {
        if (player instanceof IPronePlayer prone
                && (prone.pas$isSliding() || AnimationController.isMovementPoseActive(player))
                && !AnimationController.yieldsToTaCZCrawl(player)) {
            // 持枪爬行：放行 -90° 旋转以配合 TaCZ lie_* 动画；其余姿态中和。
            boolean gunProne = prone.pas$isProne() && TaCZCompat.holdingGun(player);
            if (!gunProne) {
                // PASPROBE TEMP（诊断完成后随探针一并删除）
                com.proneandslide.client.SelfTestProbe.logRenderDecision(player, "SwimBranch",
                        "neutralized pose=" + player.getPose() + " state=" + AnimationController.postureStateName(player)
                                + " rawSwim=" + player.getSwimAmount(partialTick));
                return 0.0F;
            }
        }
        float raw = player.getSwimAmount(partialTick);
        if (raw > 0.0F && player instanceof IPronePlayer prone2
                && (prone2.pas$isProne() || prone2.pas$isSliding() || AnimationController.isMovementPoseActive(player))) {
            // PASPROBE TEMP：姿态玩家未被中和（-90° 会生效），重点排查（诊断完成后随探针一并删除）
            com.proneandslide.client.SelfTestProbe.logRenderDecision(player, "SwimBranch",
                    "PASSTHROUGH pose=" + player.getPose() + " yields=" + AnimationController.yieldsToTaCZCrawl(player)
                            + " rawSwim=" + raw);
        }
        return raw;
    }
}
