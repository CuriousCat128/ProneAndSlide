package com.proneandslide.mixin;

import com.proneandslide.IPronePlayer;
import com.proneandslide.movement.PostureEyeHeights;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 服务端眼睛高度：只对齐趴下/滑铲这两个固定值，供 {@code Entity#getEyePosition()} 参与的
 * 服务端判定（TaCZ 枪托近战的锥体原点、{@code EntityUtil#getHitResult} 的爆头带
 * {@code [eye-0.25, eye+0.25]}）与客户端相机取值一致。逐帧平滑与潜行下移是纯相机表现，
 * 留在客户端（见 mixin/client/PlayerEyeHeightClientMixin），服务端保持原版。
 *
 * <p><b>本类不得出现任何 {@code net.minecraft.client.*} 引用</b>：它注册在 mixins（common）
 * 列表里，专用服务端没有客户端类。旧实现在这里无条件求值
 * {@code instanceof AbstractClientPlayer}，服务端加载不到该类会抛 NoClassDefFoundError；
 * 而 {@code getStandingEyeHeight} 在 {@code Entity.<init>} 的 Forge 尺寸事件
 * （Entity.java:261）与 {@code refreshDimensions()} 中就会被调用，正好落在构造进场玩家的
 * 路径上 —— 表现为第二名玩家加入即断线（客户端报 packet 错误），单人存档因客户端类齐全而
 * 完全不复现。</p>
 */
@Mixin(Player.class)
public abstract class PlayerEyeHeightMixin {

    @Inject(method = "getStandingEyeHeight", at = @At("HEAD"), cancellable = true)
    private void pas$serverEyeHeight(Pose pose, EntityDimensions size,
                                     CallbackInfoReturnable<Float> cir) {
        // 客户端侧（本地玩家与其他玩家）由 PlayerEyeHeightClientMixin 接管，这里必须放行：
        // 两个注入同在 HEAD，谁先执行取决于 mixin 应用顺序，不能靠顺序压制。
        Player self = (Player) (Object) this;
        Level level = self.level();
        if (level != null && level.isClientSide) {
            return;
        }
        // 构造期 Entity.<init> 以 STANDING 调用本方法，此时 SynchedData 尚未定义我们的键，
        // 所以必须先确认姿态再去读标志位。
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
