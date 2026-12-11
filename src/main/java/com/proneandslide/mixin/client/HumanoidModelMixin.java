package com.proneandslide.mixin.client;

import com.proneandslide.IPronePlayer;
import com.proneandslide.client.AnimationController;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 中和爬行时 HumanoidModel 的游泳基础姿势。
 *
 * HumanoidModel.prepareMobModel 读取 getSwimAmount 后，setupAnim 会让
 * 模型头/四肢向原版爬行基础姿势插值（低头、四肢爬行摆动），与
 * playerAnimator 的 crawl 动画叠加会导致模型抽搐。此处将模型内部使用的
 * swimAmount 置 0，姿势完全由动画控制；TaCZ 直接调用
 * player.getSwimAmount() 的路径不受影响。
 *
 * <p>说明：滑铲/爬行期间"头部跟随视角"与"持枪爬行 90° 方向修正"不在本类处理，
 * 而是放在 {@link PlayerModel}（<code>setupAnim</code> TAIL）中执行。原因：玩家的
 * {@code setupAnim} 会先调用父类（本类）再调用 playerAnimator 的动画应用注入，
 * 若在父类 TAIL 修改 body/head 会被 playerAnimator 覆盖。只有一切动画层都应用完毕
 * 的最终时刻（PlayerModel.setupAnim TAIL）修改才生效。</p>
 */
@Mixin(HumanoidModel.class)
public abstract class HumanoidModelMixin {

    @Redirect(
            method = "prepareMobModel",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/entity/LivingEntity;getSwimAmount(F)F")
    )
    private float pas$noSwimModelPose(LivingEntity entity, float partialTick) {
        if (entity instanceof AbstractClientPlayer acp && entity instanceof IPronePlayer prone
                && (prone.pas$isProne() || prone.pas$isSliding() || AnimationController.isMovementPoseActive(acp))
                && !AnimationController.yieldsToTaCZCrawl(acp)) {
            // PASPROBE TEMP（诊断完成后随探针一并删除）
            com.proneandslide.client.SelfTestProbe.logRenderDecision(acp, "ModelSwim",
                    "neutralized pose=" + acp.getPose() + " state=" + AnimationController.postureStateName(acp)
                            + " rawSwim=" + entity.getSwimAmount(partialTick));
            return 0.0F;
        }
        return entity.getSwimAmount(partialTick);
    }
}
