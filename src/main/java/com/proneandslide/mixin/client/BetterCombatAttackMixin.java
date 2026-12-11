package com.proneandslide.mixin.client;

import com.proneandslide.compat.BetterCombatCompat;
import net.minecraft.client.player.AbstractClientPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Better Combat 兼容：把趴下/滑铲时触发的攻击动画换成我们合成的变体。
 *
 * <p>{@code playAttackAnimation} 并不是原版方法，而是 BC 自己的 mixin
 * （{@code net.bettercombat.mixin.client.AbstractClientPlayerEntityMixin}）合并进
 * {@code AbstractClientPlayer} 的。因此本 mixin 必须排在 BC 之后应用——Mixin 按优先级
 * 从高到低依次应用，BC 用默认 1000，这里取 900。</p>
 *
 * <p>只改第一个 String 形参（武器配置里的攻击动画 id），不走 {@code @Redirect}、
 * 不复制 BC 的播放逻辑；档位仍是 BC 自己的层（优先级 2000），速度/镜像/第一人称配置不变。
 * {@code require = 0} + {@code remap = false}：BC 未安装或它后续改名时静默失效，
 * 攻击动画维持 BC 原生。</p>
 */
@Mixin(value = AbstractClientPlayer.class, priority = 900)
public abstract class BetterCombatAttackMixin {

    @ModifyVariable(
            method = "playAttackAnimation",
            at = @At("HEAD"),
            ordinal = 0,
            argsOnly = true,
            require = 0,
            remap = false
    )
    private String pas$proneAttackVariant(String name) {
        return BetterCombatCompat.attackName((AbstractClientPlayer) (Object) this, name);
    }
}
