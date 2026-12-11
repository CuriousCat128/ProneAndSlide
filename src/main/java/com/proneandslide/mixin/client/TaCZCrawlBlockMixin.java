package com.proneandslide.mixin.client;

import com.proneandslide.IPronePlayer;
import com.tacz.guns.client.gameplay.LocalPlayerCrawl;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * TaCZ 兼容：本模组趴下/滑铲激活期间阻断 TaCZ 原生趴下的进入。
 *
 * <p>TaCZ 的趴下（{@code LocalPlayerCrawl}，默认 C 键）与本模组趴下都通过
 * SWIMMING 姿态表现，两套状态互相独立，同时激活会导致双重姿态/动画叠加冲突。
 * 与本模组侧的互斥构成双向：趴下键见 {@code ClientInputHandler.handleProneKey}
 * （TaCZ 趴下时忽略本模组趴下键），滑铲见 {@code ClientInputHandler.attemptSlide}
 * （TaCZ 趴下时不起滑铲）。缺后一条时滑铲会经由"疾跑+潜行"绕开互斥，落到
 * {@code PlayerPoseMixin} 取消 {@code updatePlayerPose} 的分支上——TaCZ 每 tick 无条件
 * 写入的 {@code setForcedPose(SWIMMING)} 被连带屏蔽，形成"TaCZ 自认在趴、身体实际
 * 由本模组锁"的叠加态。</p>
 *
 * <p>仅拦截进入（crawl=true）；退出（crawl=false）必须放行，否则 TaCZ 的
 * {@code isCrawling} 会永久卡在 true。取消进入的同时 {@code ClientMessagePlayerCrawl}
 * 网络包也不会发出（发包在 crawl 内部），服务端不会进入 TaCZ 趴下状态。</p>
 *
 * <p>@Pseudo：TaCZ 为可选依赖，未安装时本 Mixin 静默跳过。
 * {@code require = 0}：目标方法被 TaCZ 改名时不再让整个 mixin 配置 APPLY 失败
 * （那会直接崩在启动），降级为本条兼容不生效。玩家取自 {@code Minecraft.getInstance()}
 * 而非 {@code @Shadow} 字段：{@code LocalPlayerCrawl} 只挂在本地玩家上（同一实例），
 * 但少一条字段级硬绑定——Forge 内置 Mixin 0.8.5 的 {@code @Shadow} 无法声明为可选。</p>
 */
@Pseudo
@Mixin(value = LocalPlayerCrawl.class, remap = false)
public abstract class TaCZCrawlBlockMixin {

    @Inject(method = "crawl(Z)V", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void pas$noTaczCrawlDuringModPosture(boolean crawl, CallbackInfo ci) {
        if (crawl && Minecraft.getInstance().player instanceof IPronePlayer prone
                && (prone.pas$isProne() || prone.pas$isSliding())) {
            ci.cancel();
        }
    }
}
