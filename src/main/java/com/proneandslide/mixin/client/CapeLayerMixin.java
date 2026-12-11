package com.proneandslide.mixin.client;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.layers.CapeLayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 让披风紧跟玩家躯干（趴下/滑铲，以及任何 playerAnimator 驱动的躯干姿势）。
 *
 * <p>披风的 {@code cloak} 骨骼同样是 PlayerModel root 的直接子节点（baked 枢轴 (0,0,0)，
 * 与 body 的枢轴重合），而 {@code PlayerModel.renderCloak} 只做 {@code cloak.render}，
 * 从不取用 body 的位姿；原版是靠 {@code setupAnim} 里给 cloak 硬编的 y/z 小偏移来近似
 * 潜行时的下坠。于是 playerAnimator 写入 torso 的旋转/位移通道对披风完全无效，趴下时
 * 躯干已经水平贴地，披风却仍然从背脊处竖直垂下。</p>
 *
 * <p>与鞘翅同一修法：把父模型 body 的最终变换叠加到披风的渲染栈上（见
 * {@link ElytraLayerMixin}）。这里必须落在原版那串飘动模拟旋转
 * （XP {@code 6+f2/2+f1} / ZP / YP）<b>之前</b>，即躯干为外层——披风布料模拟的角度本来就是
 * 相对背部定义的，套在躯干之下才能趴下时顺着后背飘，而不是绕世界竖直轴乱摆。</p>
 */
@Mixin(CapeLayer.class)
public abstract class CapeLayerMixin {

    /** 本次 render 是否已压入躯干跟随栈，供 RETURN 对称弹出 */
    @Unique
    private boolean pas$torsoFollowPushed;

    @Inject(method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;"
            + "ILnet/minecraft/client/player/AbstractClientPlayer;FFFFFF)V",
            at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/PoseStack;pushPose()V",
                    shift = At.Shift.AFTER))
    private void pas$followTorso(PoseStack poseStack, MultiBufferSource buffer, int packedLight,
                                 AbstractClientPlayer player, float limbSwing, float limbSwingAmount,
                                 float partialTick, float ageInTicks, float netHeadYaw, float headPitch,
                                 CallbackInfo ci) {
        pas$torsoFollowPushed = false;
        PlayerModel<AbstractClientPlayer> model =
                ((RenderLayerAccessor<AbstractClientPlayer, PlayerModel<AbstractClientPlayer>>) this).pas$getParentModel();
        poseStack.pushPose();
        model.body.translateAndRotate(poseStack);
        pas$torsoFollowPushed = true;
    }

    /**
     * 与 {@link #pas$followTorso} 配对弹出。回调参数表必须与目标方法<b>完全一致</b>
     * （省略尾部参数只对构造器注入成立），否则 mixin apply 阶段会抛 InvalidInjectionException
     * 并使整个配置 APPLY 失败、客户端启动崩溃。
     */
    @Inject(method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;"
            + "ILnet/minecraft/client/player/AbstractClientPlayer;FFFFFF)V", at = @At("RETURN"))
    private void pas$followTorsoReturn(PoseStack poseStack, MultiBufferSource buffer, int packedLight,
                                       AbstractClientPlayer player, float limbSwing, float limbSwingAmount,
                                       float partialTick, float ageInTicks, float netHeadYaw, float headPitch,
                                       CallbackInfo ci) {
        if (pas$torsoFollowPushed) {
            poseStack.popPose();
            pas$torsoFollowPushed = false;
        }
    }
}
