package com.proneandslide.mixin.client;

import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * 暴露 GameRenderer#getFov 的 private 方法，以便读取实际渲染 FOV
 * （含疾跑等动态倍率），让相机四角防穿墙采样与真实投影一致。
 */
@Mixin(GameRenderer.class)
public interface GameRendererAccessor {

    @Invoker("getFov")
    double pas$getFov(Camera camera, float partialTick, boolean usedForHand);
}