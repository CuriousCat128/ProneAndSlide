package com.proneandslide.mixin.client;

import com.proneandslide.IPronePlayer;
import com.proneandslide.client.AnimationController;
import com.proneandslide.movement.PostureEyeHeights;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 客户端眼睛高度（同时决定相机高度与 HitBoxes 的 eyes 高光线）：
 * - 滑铲 / 爬行：固定低眼高，取值与服务端共用 {@link PostureEyeHeights}。
 * - 起身过渡：改用 AnimationController 维护的平滑眼睛高度，避免姿态释放瞬间
 *   getStandingEyeHeight 直接返回站立眼高造成相机/身体上蹿抽动。
 * - 潜行：下移 1/16 格（纯相机表现，服务端保持原版）。
 *
 * <p>只注册在 mixins 配置的 client 列表：本类引用 {@code net.minecraft.client.*}，
 * 在专用服务端加载会抛 NoClassDefFoundError。服务端那份逻辑见
 * {@code mixin/PlayerEyeHeightMixin}，它在 {@code level().isClientSide} 时直接放行，
 * 因此两边不会互相压制，也不依赖两个 HEAD 注入的先后顺序。</p>
 *
 * <p>不读取 {@code Minecraft.getInstance()}，实体构造期间 level/player 可能为 null 也不会崩。</p>
 */
@Mixin(Player.class)
public abstract class PlayerEyeHeightClientMixin {

    @Inject(method = "getStandingEyeHeight", at = @At("HEAD"), cancellable = true)
    private void pas$clientEyeHeight(Pose pose, EntityDimensions size,
                                     CallbackInfoReturnable<Float> cir) {
        if (!((Object) this instanceof AbstractClientPlayer client)) {
            return;
        }
        // 有平滑记录时直接返回（含起身过渡期与站立后的 1.62）。
        // 必须先确认眼高归属：未主导时（TaCZ 自己爬行、正常游泳）残留记录会把 0.4 顶高。
        // 顺序要求：先查表（纯读、无副作用）再判归属。实体构造期间 Forge 的尺寸事件
        // 就会调到本方法（见 Entity.<init>），新建实例在表里必然没有记录，第一条语句即短路
        // 返回，不会在构造中途去读 SynchedEntityData 或反射进 TaCZ。
        Float smoothed = AnimationController.getSmoothedEyeY(client);
        if (smoothed != null && AnimationController.ownsEyeHeight(client)) {
            cir.setReturnValue(smoothed);
            return;
        }
        // 尚无记录（本帧尚未被动画层 tick）回退原逻辑，保持滑铲/爬行正确低眼高
        if (pose == Pose.CROUCHING) {
            // 远程玩家（本地玩家由 AnimationController 平滑路径覆盖）——潜行眼高同样降低 1/16 格
            cir.setReturnValue(AnimationController.SNEAK_EYE_HEIGHT);
            return;
        }
        if (pose != Pose.SWIMMING) {
            return;
        }
        IPronePlayer player = (IPronePlayer) this;
        if (player.pas$isSliding()) {
            cir.setReturnValue(PostureEyeHeights.SLIDE);
        } else if (player.pas$isProne()) {
            cir.setReturnValue(PostureEyeHeights.PRONE);
        }
    }
}
