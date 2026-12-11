package com.proneandslide.mixin.client;

import com.proneandslide.client.AnimationController;
import com.proneandslide.compat.TaCZCompat;
import com.tacz.guns.compat.playeranimator.animation.AdjustmentYRotModifier;
import dev.kosmx.playerAnim.api.layered.modifier.AdjustmentModifier;
import net.minecraft.client.player.AbstractClientPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;

/**
 * TaCZ 兼容：滑铲/本模组爬行期间阻断 {@code AdjustmentYRotModifier} 的姿态修正。
 *
 * <p>TaCZ 持枪时通过该修正器把"身体跟随视角偏航"翻译到骨骼上：站立时给 body 施加
 * yRot（正常转身跟随）；但当玩家姿态为 SWIMMING 且不在水中时，它给 body 施加
 * <b>z 轴旋转（侧倾）</b>（-yawDiff），同时给 leftArm/rightArm 施加跟随视角俯仰的
 * xRot——这是为 TaCZ 自身趴下设计的（其趴下依赖渲染层 -90° 旋转，偏航跟随须换算成
 * 侧倾才能保持水平前进）。</p>
 *
 * <p>本模组滑铲与持枪爬行同样处于 SWIMMING 姿态，但身体朝向已由本模组的
 * yBodyRot 平滑跟随（AnimationController.tickPlayer）逐 tick 对齐 yHeadRot 控制，
 * TaCZ 的侧倾/手臂跟随再叠加一层会表现为：快速转动视角时身体一边高一边低、
 * 手臂朝向随视角俯仰偏转。此处对本模组姿态期间的所有部位返回
 * {@code Optional.empty()}（不做任何修正），趴下时仅头部（PlayerModelMixin TAIL
 * 重设）与身体朝向（yBodyRot 跟随）受视角影响。</p>
 *
 * <p><b>不干预 TaCZ 原生趴下</b>：TaCZ 自己的趴下（isCrawl）期间本模组姿态标志
 * 均为 false，修正器保持 TaCZ 原生表现不动。</p>
 *
 * <p><b>门控含淡出尾巴</b>（{@link AnimationController#isPostureOrTransition}）：必须与渲染侧
 * 用同一判定。只看瞬时 SynchedData 标志会在起身淡出的那几 tick 让修正器提前恢复——
 * 我们的躺卧动画还在播，手臂却已按"站立举枪"跟随视角俯仰，表现为起身瞬间手臂乱摆。</p>
 *
 * <p>@Pseudo：TaCZ 为可选依赖，未安装时本 Mixin 静默跳过。
 * {@code require = 0} + 反射读字段：@Pseudo 只兜"类不存在"，方法/字段被 TaCZ 改名时
 * 默认 {@code defaultRequire = 1} 与 {@code @Shadow} 都会让 mixin 配置 APPLY 失败、
 * 客户端启动直接崩溃（Forge 内置 Mixin 0.8.5 无 {@code @Optional} 可降级，该类是
 * 0.8.6 才引入的）。宁可降级成"该条兼容不生效"。</p>
 */
@Pseudo
@Mixin(value = AdjustmentYRotModifier.class, remap = false)
public abstract class TaCZAdjustmentBlockMixin {

    @Inject(method = "apply(Ljava/lang/String;)Ljava/util/Optional;", at = @At("HEAD"),
            cancellable = true, remap = false, require = 0)
    private void pas$noAdjustmentDuringModPosture(String partName,
                                                   CallbackInfoReturnable<Optional<AdjustmentModifier.PartModifier>> cir) {
        // 字段读不到（TaCZ 改名/换类型）时放行 TaCZ 原生修正。
        // 该修正器只挂在客户端 playerAnimator 动画栈上，故门控谓词用客户端玩家。
        // !yieldsToTaCZCrawl：本模组姿态刚释放、TaCZ 爬行已接手的窗口里完全不伸手。
        if (TaCZCompat.readField(this, "player") instanceof AbstractClientPlayer acp
                && AnimationController.isPostureOrTransition(acp)
                && !AnimationController.yieldsToTaCZCrawl(acp)) {
            cir.setReturnValue(Optional.empty());
        }
    }
}
