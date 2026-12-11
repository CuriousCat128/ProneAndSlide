package com.proneandslide.mixin.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.proneandslide.client.ViewBobController;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 原版视角摇晃的频率封顶/幅度缩放入口。
 *
 * <p>{@code GameRenderer#bobView} 是摇晃唯一的计算处，世界相机、主手、副手三个调用点共用它，
 * 且四个输入字段 {@code walkDist / walkDistO / oBob / bob} 全是 public，所以在这里 HEAD 换成
 * 等价值、RETURN 还原即可同时管住视角与第一人称手，既不需要 {@code @Redirect} 也不需要 Accessor。
 * 存档与还原的状态机在 {@link ViewBobController} 里（tick 首与帧尾还各有一个兜底还原），
 * 本类只负责贴注入点。</p>
 *
 * <p>只在方法体内改字段，是为了不把封顶写进 {@code walkDist} 本体：横扫判定
 * （{@code Player#attack} 里 {@code walkDist - walkDistO < getSpeed()}）、TaCZ 的移动散布
 * （{@code InaccuracyType}）与披风摆动（{@code CapeLayer}）都在窗口之外读取，于是玩法零泄漏。
 * 绝不 {@code cancel}，原版表达式照常执行。</p>
 */
@Mixin(GameRenderer.class)
public class GameRendererViewBobMixin {

    @Inject(method = "bobView", at = @At("HEAD"))
    private void pas$bobViewHead(PoseStack poseStack, float partialTick, CallbackInfo ci) {
        if (Minecraft.getInstance().getCameraEntity() instanceof Player player) {
            ViewBobController.beginFrame(player);
        }
    }

    @Inject(method = "bobView", at = @At("RETURN"))
    private void pas$bobViewReturn(PoseStack poseStack, float partialTick, CallbackInfo ci) {
        ViewBobController.restore();
    }
}
