package com.proneandslide.mixin;

import com.proneandslide.IPronePlayer;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 爬行时强制关闭疾跑状态、拦截疾跑速度加成的施加。
 *
 * <p>根因：交互机 {@code LocalPlayer.aiStep} 的疾跑启动判定（{@code canStartSprinting}）
 * 不校验姿态是否为 {code pose.net.minecraft.world.entity.Pose.SWIMMING}，因此爬行
 * （姿态被本模组锁定为 SWIMMING）时按住疾跑键会每 tick 尝试 {@code setSprinting(true)}，
 * 与姿态锁定互相撕扯：+30% 移动速度属性修饰符在 true/false 间反复增删，导致 ——
 * <ul>
 *   <li>爬行实际位移速率帧级抖动，{@code limbSwingAmount} 在 0.05 阈值附近反复横跳；</li>
 *   <li>爬行动画速度（按瞬时位移缩放）高频抖动；</li>
 *   <li>TaCZ 依据 {@code isSprinting()}/{@code limbSwingAmount} 的枪械上/下半身动画随之
 *       帧级切换 → 枪械频繁抖动。</li>
 * </ul>
 * 松开疾跑键瞬间加成消失，位移与动画速率突跳 → 匍匐速度"突然变快"、枪械大幅抖动。</p>
 *
 * <p>修复：爬行期间拦截任何 {@code setSprinting(true)}，连同 +30% 速度修饰符一并杜绝，
 * 并确保共享标志不残留 true。爬行速率于是稳定为基准值（配置的 speed_factor），
 * 从根因上消除上述所有抖动与"松开键变快"。</p>
 *
 * <p>注：仅拦截爬行（prone）；滑铲起停仍自行管理 setSprinting(true) 用于结束后恢复疾跑，
 * 不受影响。进入爬行瞬间残留的疾跑叠加由 {@code ProneManager} 在 setProne/startDive 中清空。</p>
 */
@Mixin(LivingEntity.class)
public abstract class PlayerSprintBlockMixin {

    /**
     * 爬行时拦截疾跑开启：不加 +30% 速度修饰符，也不让疾跑共享标志残留 true。
     * {@code setSprinting(false)}（清空）放行，交由原版移除修饰符。
     */
    @Inject(method = "setSprinting", at = @At("HEAD"), cancellable = true)
    private void pas$blockSprintWhileProne(boolean sprinting, CallbackInfo ci) {
        if (!sprinting || !(this instanceof IPronePlayer p) || !p.pas$isProne()) {
            return;
        }
        // setSprinting(true) 会在 LivingEntity 中附加 +30% 移动速度修饰符；爬行时直接取消即可。
        // 共享标志在进入爬行时已被 ProneManager 清为 false，无需在此改写。
        ci.cancel();
    }
}