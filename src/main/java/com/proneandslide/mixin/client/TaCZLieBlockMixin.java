package com.proneandslide.mixin.client;

import com.proneandslide.client.AnimationController;
import com.tacz.guns.compat.playeranimator.animation.AnimationManager;
import net.minecraft.client.player.AbstractClientPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * TaCZ 兼容：滑铲期间屏蔽 lie_*（趴下）第三人称动画。
 *
 * <p>根因：TaCZ 的 {@code AnimationManager.isPlayerLie()} 判定为
 * {@code getPose() == SWIMMING && !isFallFlying()}。本模组滑铲把玩家姿态锁定为 SWIMMING，
 * 因此持枪滑铲时 TaCZ 会叠加 {@code lie / lie_move / lie_aim / lie_reload} 等趴下动画：
 * 这些动画设计在"渲染层 -90° 躺卧旋转"基础上表现，而滑铲时该旋转已被本模组中和，
 * 叠加后身体出现侧倾（一边高一边低）、头部俯仰被限位等异常。</p>
 *
 * <p>修复：滑铲期间强制 {@code isPlayerLie} 返回 false，让 TaCZ 回到普通持枪/跑步动画
 * （本模组滑铲动画层优先级 100，高于 TaCZ 的层，姿态以本模组为准）。
 * 持枪趴下（prone）不在此列——趴下需要 TaCZ 原本的 lie_* 爬行动画。</p>
 *
 * <p><b>门控取"滑铲或其淡出尾巴"</b>（{@link AnimationController#isSlideOrTransition}）：
 * 与渲染侧保持一致。若只看瞬时标志，起身淡出期 isPlayerLie 会提前翻回 true，
 * TaCZ 的 lie 动画会在身体正在起立时再把人按回躺姿。</p>
 *
 * <p>@Pseudo：TaCZ 为可选依赖，未安装时本 Mixin 静默跳过。
 * {@code require = 0}：TaCZ 为兼容目标而 @Pseudo 只兜"类不存在"，方法一旦被改名/删除，
 * 默认的 {@code defaultRequire = 1} 会让整个 mixin 配置 APPLY 失败、客户端启动直接崩溃；
 * 降级为"这条兼容不生效"远比开不了游戏好。</p>
 */
@Pseudo
@Mixin(value = AnimationManager.class, remap = false)
public abstract class TaCZLieBlockMixin {

    @Inject(method = "isPlayerLie", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private static void pas$noLieWhileSliding(AbstractClientPlayer player, CallbackInfoReturnable<Boolean> cir) {
        // !yieldsToTaCZCrawl：本模组的屏蔽绝不作用在 TaCZ 自己的趴下上（见该方法的不变式说明）
        if (AnimationController.isSlideOrTransition(player)
                && !AnimationController.yieldsToTaCZCrawl(player)) {
            cir.setReturnValue(false);
        }
    }
}
