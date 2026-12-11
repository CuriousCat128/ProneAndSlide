package com.proneandslide.mixin.client;

import com.proneandslide.IPronePlayer;
import com.proneandslide.client.ClientInputHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.Input;
import net.minecraft.client.player.KeyboardInput;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 输入屏蔽：
 * <ul>
 *   <li><b>趴下（=爬行）期间</b>：屏蔽潜行与跳跃输入——趴下与爬行一致，
 *       不能跳跃、滑铲（疾跑被拦截）、潜行；屏蔽潜行同时切断 isShiftKeyDown
 *       的一切下游表现（潜行减速/姿态/渲染下移），杜绝"趴着还能蹲"的视觉错位。</li>
 *   <li><b>滑铲期间与空中预输入期间</b>：屏蔽潜行输入，防止原版潜行减速和疾跑被打断。</li>
 * </ul>
 */
@Mixin(KeyboardInput.class)
public abstract class KeyboardInputMixin extends Input {

    @Inject(method = "tick", at = @At("RETURN"))
    private void pas$maskShift(CallbackInfo ci) {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) {
            return;
        }
        IPronePlayer pronePlayer = (IPronePlayer) player;
        if (pronePlayer.pas$isProne()) {
            // 趴下与爬行一致：不能跳跃、不能潜行（含飞扑后摇期间——后摇时必然趴着）
            this.jumping = false;
            this.shiftKeyDown = false;
            return;
        }
        if (pronePlayer.pas$isSliding() || ClientInputHandler.isPreInputActive(player)) {
            this.shiftKeyDown = false;
        }
        // PASPROBE TEMP：自测探针强制前进（诊断完成后随探针一并删除）
        if (com.proneandslide.client.SelfTestProbe.forceWalk()) {
            this.forwardImpulse = 1.0F;
            this.jumping = false;
        }
    }
}
