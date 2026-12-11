package com.proneandslide.mixin.client;

import com.proneandslide.IPronePlayer;
import com.proneandslide.client.AnimationController;
import com.proneandslide.client.CameraOffsetHandler;
import net.minecraft.client.Camera;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 爬行相机前移（带平滑过渡）。相机高度由 getStandingEyeHeight 覆写决定。
 * 仅第一人称生效，避免第三人称相机穿墙。
 */
@Mixin(Camera.class)
public abstract class CameraMixin {

    @Shadow
    protected abstract void setPosition(Vec3 pos);

    @Shadow
    private float eyeHeight;

    @Shadow
    private float eyeHeightOld;

    @Shadow
    private Entity entity;

    /**
     * 趴下/起身/滑铲期间，跳过原版相机对眼高的额外指数平滑层
     * {@code eyeHeight += (getEyeHeight()-eyeHeight)*0.5F}。
     *
     * <p>这一层每 tick 再对眼高做 0.5 平滑并帧内插值，独独作用在垂直分量上，
     * 水平前移（按各自 tick 目标 + partialTick 插值）没有等效滞后——两者 clock/曲线
     * 不对称，导致"趴下弧"与"起身弧"在空间上错开成两条不同的弧（数学对称被打破）。
     * 本模组眼高已由 AnimationController 精确控制（过渡结束恰好到位），故此处直接
     * 令相机眼高 = 实体眼高，垂直/水平统一为"离散 tick 目标 + 同 partialTick 双端插值"，
     * 趴下与起身严格沿同一条轨迹互为倒放。</p>
     */
    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void pas$syncTransitionEyeHeight(CallbackInfo ci) {
        if (!(entity instanceof LocalPlayer player)) {
            return;
        }
        IPronePlayer pronePlayer = (IPronePlayer) player;
        // 只要姿态量 u 还大于 0（飞扑入场/异常强制退出这类无倒数计数器的稳态衰减也在内），
        // 垂直就由我们负责：原版再叠一层 0.5 平滑就只有垂直被滞后、水平没有，
        // 两条轴又会长成不同的弧。
        boolean controlled = pronePlayer.pas$isProne()
                || pronePlayer.pas$isSliding()
                || pronePlayer.pas$slideData().proneTransition != 0
                || AnimationController.proneAmount(player) > 0.0F;
        if (controlled) {
            this.eyeHeightOld = this.eyeHeight;
            this.eyeHeight = entity.getEyeHeight();
            ci.cancel();
        }
    }

    @Inject(method = "setup", at = @At("RETURN"))
    private void pas$proneCameraOffset(BlockGetter level, Entity entity, boolean detached,
                                        boolean thirdPersonReverse, float partialTick, CallbackInfo ci) {
        if (detached) {
            return; // 自由视角不偏移
        }
        Camera self = (Camera) (Object) this;
        Vec3 offset = CameraOffsetHandler.computeOffset(self, entity, partialTick);
        if (offset != null && offset.lengthSqr() > 1.0E-7) {
            this.setPosition(self.getPosition().add(offset));
        }
    }
}
