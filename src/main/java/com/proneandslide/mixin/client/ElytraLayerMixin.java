package com.proneandslide.mixin.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.proneandslide.client.AnimationController;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.layers.ElytraLayer;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 让鞘翅在趴下/滑铲（以及任何 playerAnimator 驱动的躯干姿势）下紧跟玩家躯干；
 * 纯潜行除外，见 {@link #pas$followTorso} 内的说明。
 *
 * <p><b>为什么原版会悬空：</b>鞘翅不属于 PlayerModel，而是 {@link ElytraLayer} 自带的
 * {@code ElytraModel}；该模型的 left_wing/right_wing 直接挂在 root 下（没有 body 父节点），
 * {@code copyPropertiesTo} 只传递 attackTime/riding/young，{@code ElytraModel.setupAnim}
 * 又只算翅膀自身的扑动角度。于是 playerAnimator 写进 PlayerModel.body 的 torso 通道
 * （rotation 与 position）对鞘翅毫无影响，它永远保持竖直站立背姿。</p>
 *
 * <p><b>修法：</b>把父模型 {@code body} 这一 ModelPart 的最终变换原样叠加到鞘翅的渲染栈上，
 * 等价于把翅膀重新挂回躯干骨骼之下。playerAnimator 的
 * {@code AnimationApplier.updatePart} 是把 POSITION/ROTATION 通道直接写进
 * {@code part.x/y/z + xRot/yRot/zRot} 的，所以 {@code ModelPart.translateAndRotate}
 * 取到的就是躯干（含 jacket 层）本帧真正的位姿——位置通道与旋转通道都不缺，
 * 过渡帧由动画自身的淡入淡出给出，无须任何手工曲线。</p>
 *
 * <p><b>为什么注入在 pushPose 之后而不是 HEAD：</b>该 pushPose 已在原版全部渲染条件
 * （shouldRender / 玩家纹理分支）之内，且与方法末尾的 popPose 严格配对；在此处再压一层
 * 即可复用这些判断，不必重复校验，也不会把变换泄漏到本层之外。注意变换必须落在原版
 * {@code translate(0, 0, 0.125F)} 之前（即躯干为外层），否则那 0.125 的"离开背部"间隙
 * 会留在实体坐标系里、不再随身体朝向。</p>
 */
@Mixin(ElytraLayer.class)
public abstract class ElytraLayerMixin<T extends LivingEntity, M extends EntityModel<T>> {

    /** 本层本次 render 是否已压入躯干跟随栈，供 RETURN 对称弹出 */
    @Unique
    private boolean pas$torsoFollowPushed;

    @Inject(method = "render", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/vertex/PoseStack;pushPose()V", shift = At.Shift.AFTER))
    private void pas$followTorso(PoseStack poseStack, MultiBufferSource buffer, int packedLight,
                                 T entity, float limbSwing, float limbSwingAmount, float partialTick,
                                 float ageInTicks, float netHeadYaw, float headPitch, CallbackInfo ci) {
        pas$torsoFollowPushed = false;
        if (!(entity instanceof AbstractClientPlayer player)) {
            return;
        }
        if (!(((RenderLayerAccessor<T, M>) this).pas$getParentModel() instanceof HumanoidModel<?> humanoid)) {
            return;
        }
        // 潜行时不跟随：原版潜行是拿 body.xRot=0.5 / body.y=3.2 这套近似值把背"压"下去的，
        // 鞘翅一并跟着转反而与背部纹理穿模、观感更怪，所以此处保留原版表现。
        // 但本模组姿态激活时（滑铲本就要按住潜行键，起身还有淡出尾巴）必须照常跟随，
        // 否则滑铲途中鞘翅会失去贴合。
        if (humanoid.crouching && !AnimationController.isMovementPoseActive(player)) {
            return;
        }
        poseStack.pushPose();
        humanoid.body.translateAndRotate(poseStack);
        pas$torsoFollowPushed = true;
    }

    /**
     * 与 {@link #pas$followTorso} 配对弹出。@Inject 的回调必须声明目标方法的<b>完整</b>参数表
     * （省略尾部参数只对构造器注入成立），少写参数会在 mixin apply 阶段抛
     * InvalidInjectionException 并让整个 mixin 配置 APPLY 失败、客户端启动崩溃。
     */
    @Inject(method = "render", at = @At("RETURN"))
    private void pas$followTorsoReturn(PoseStack poseStack, MultiBufferSource buffer, int packedLight,
                                       T entity, float limbSwing, float limbSwingAmount, float partialTick,
                                       float ageInTicks, float netHeadYaw, float headPitch, CallbackInfo ci) {
        if (pas$torsoFollowPushed) {
            poseStack.popPose();
            pas$torsoFollowPushed = false;
        }
    }
}
