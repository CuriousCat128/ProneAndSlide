package com.proneandslide.mixin.client;

import com.proneandslide.IPronePlayer;
import com.proneandslide.client.AnimationController;
import com.proneandslide.compat.TaCZCompat;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 在玩家模型姿势完全确定后的最后时刻修正：头部跟随相机。
 *
 * <p><b>为什么必须在这里：</b>原版 {@code PlayerModel.setupAnim} 首先调用父类
 * {@code HumanoidModel.setupAnim}（父类内做的所有 body/head 修正都会在返回后丢失），
 * 然后在首条 {@code leftPants.copyFrom(leftLeg)} 处触发 playerAnimator 的动画应用
 * （覆盖 body/head/四肢的旋转）。因此一切动画层叠加完后，才能确定模型最终姿势；
 * 在本方法（{@code PlayerModel.setupAnim} 的 TAIL）修改头部才会最终生效且不会被
 * 任何下层动画覆盖。</p>
 *
 * <p><b>头部跟随：</b>本模组滑铲/爬行动画不含头部旋转通道，头部会透传到 TaCZ 的 lie_*
 * 持枪动画，出现异常偏转；此处按原版相同公式用 {@code netHeadYaw}/{@code headPitch}
 * 重设头部，让头部自由跟随视角，同时清除 TaCZ 造成的偏移。</p>
 *
 * <p><b>持枪爬行方向不做修正：</b>持枪爬行时应播放 TaCZ 原本的 lie_* 爬行动画。该动画是
 * 设计在渲染层 -90° 旋转基础上表现的（见 {@code PlayerRendererMixin}：持枪爬行放行 -90°），
 * 身体骨骼摆放由 TaCZ 自然控制，本模组不叠加任何 body 修正，避免双重旋转叠加。
 * 但头部仍然需要重设：lie_* 动画烘焙了固定的头部俯仰通道（-77.5°，TaCZ 趴下的"限位"），
 * 此处按相机重设头部即可去除该限位、恢复自由视角。</p>
 *
 * <p><b>持枪爬行的轴向重映射：</b>渲染层对整个模型施加 Axis.XP -90° 旋转（vanilla
 * 游泳姿态），头骨骼局部坐标系随之错位——站立时头的"竖直/俯仰/偏航"三轴在趴下后分别
 * 变为"身体纵轴/俯仰/竖直"。因此视角量到头骨骼的映射必须换轴：</p>
 * <ul>
 *   <li><b>俯仰（视角 pitch）</b>→ head.xRot：局部值与世界俯仰相差 90°（实测：local=pitch
 *       时头多低 90°，local=pitch+90 时多低 180°），故须 <code>pitch - 90°</code>。</li>
 *   <li><b>偏航（视角 yaw 差 netHeadYaw）</b>→ head.zRot：局部 Y 轴趴下后沿身体纵轴，
 *       绕它旋转表现为<b>歪头</b>；绕局部 Z（趴下后竖直）才是<b>扭头</b>。符号经与
 *       xRot 同套变换校准为 <code>-netHeadYaw</code>。</li>
 *   <li>head.yRot 归零（否则歪头）。</li>
 * </ul>
 * <p>其余姿态（滑铲、徒手爬行）渲染层旋转已被中和为 0，直接用 vanilla 映射。</p>
 */
@Mixin(PlayerModel.class)
public abstract class PlayerModelMixin {

    @Inject(method = "setupAnim(Lnet/minecraft/world/entity/LivingEntity;FFFFF)V",
            at = @At("TAIL"))
    private void pas$proneFinalize(LivingEntity entity, float limbSwing, float limbSwingAmount,
                                   float ageInTicks, float netHeadYaw, float headPitch, CallbackInfo ci) {
        if (!(entity instanceof AbstractClientPlayer acp && entity instanceof IPronePlayer prone)) {
            return;
        }
        // PASPROBE TEMP：记录动画应用完毕的骨骼值（诊断完成后随探针一并删除）
        com.proneandslide.client.SelfTestProbe.logModel(acp, (PlayerModel<?>) (Object) this);
        boolean ours = prone.pas$isProne() || prone.pas$isSliding()
                || AnimationController.isMovementPoseActive(acp);
        if (!ours || AnimationController.yieldsToTaCZCrawl(acp)) {
            return;
        }
        PlayerModel<?> self = (PlayerModel<?>) (Object) this;
        // 头部自由跟随相机，覆盖 TaCZ lie_* 动画烘焙的头部通道（-77.5° 固定值），去除趴下限位；身体不做修正。
        boolean gunProne = prone.pas$isProne() && TaCZCompat.holdingGun(acp);
        if (gunProne) {
            // 持枪趴下（渲染层放行 -90°，见 PlayerRendererMixin）：轴向重映射（见类注释）。
            self.head.yRot = 0.0F;
            self.head.xRot = (headPitch - 90.0F) * 0.017453292F;
            self.head.zRot = -netHeadYaw * 0.017453292F;
        } else {
            // 滑铲/徒手爬行：渲染层旋转已被中和，vanilla 映射（yRot 用 yaw 差、xRot 用俯仰角）。
            self.head.yRot = netHeadYaw * 0.017453292F;
            self.head.xRot = headPitch * 0.017453292F;
            self.head.zRot = 0.0F;
        }
        self.hat.copyFrom(self.head);
    }
}