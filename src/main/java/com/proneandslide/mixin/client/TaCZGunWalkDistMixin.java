package com.proneandslide.mixin.client;

import com.proneandslide.ProneAndSlideMod;
import com.proneandslide.client.ViewBobController;
import com.proneandslide.compat.TaCZCompat;
import com.tacz.guns.client.animation.statemachine.GunAnimationStateContext;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * TaCZ 兼容：把枪械的走/跑动画节拍纳入同一套视角晃动封顶。
 *
 * <p>TaCZ 在主手持枪时由 {@code FirstPersonRenderGunEvent} 取消掉手部 pass 的
 * {@code bobView}，改用自己的位移读数推进动画轨道进度——枪械包 Lua 里就是
 * {@code setAnimationProgress(track, (context:getWalkDist() % 2.0) / 2.0, true)}。
 * {@code getWalkDist()} 取的是 {@code Minecraft.cameraEntity} 的
 * {@code walkDist + (walkDist - walkDistO) * partialTicks} 再减去一个锚点，
 * 与原版摇晃同一个"按位移累加"的病根，所以加速时枪械也跟着越晃越快。</p>
 *
 * <p>两条注入合起来把 TaCZ 的算式整体搬到封顶口径上：锚点存成 {@code A' = A - L}，
 * 返回值减 {@code L + (d_raw - d_capped)·partialTicks}。后一项不能省——只减一个常数滞后
 * 会让相位在一个 tick 内照未封顶的增量多走、再在 tick 边界被涨上来的滞后退回来，
 * 净速率对但叠了一个 20 Hz 锯齿，手部晃动看着发涩。</p>
 *
 * <p>两个注入必须成对生效：{@code walkDistAnchor} 写不进去（TaCZ 改名）时只改返回值会让
 * 相位永久漂掉一个 {@code L(a)}，所以探测到写失败就整体放行，交回 TaCZ 原生动画。
 * 用反射而非 {@code @Shadow} 是项目既有约定——0.8.5 无 {@code @Optional}，字段缺失会让
 * 整个 mixin 在 APPLY 阶段炸掉客户端启动。</p>
 *
 * <p>{@code @Pseudo} + {@code require = 0}：TaCZ 是可选依赖，未安装或方法改名时
 * 只让这条兼容静默失效（示数器的 {@code taczhook} 位用于区分"没生效"与"没封顶"）。</p>
 */
@Pseudo
@Mixin(value = GunAnimationStateContext.class, remap = false)
public abstract class TaCZGunWalkDistMixin {

    /** walkDistAnchor 写不进去（TaCZ 改名/换类型）时整体放行，避免只做一半导致相位永久漂移 */
    private static boolean pas$anchorBroken;

    @Inject(method = "anchorWalkDist", at = @At("RETURN"), remap = false, require = 0)
    private void pas$anchorIntoCappedSpace(CallbackInfo ci) {
        if (pas$anchorBroken) {
            return;
        }
        float shift = ViewBobController.gunAnchorCorrection();
        if (shift == 0.0F) {
            return;
        }
        if (TaCZCompat.readField(this, "walkDistAnchor") instanceof Float anchor
                && TaCZCompat.writeFloatField(this, "walkDistAnchor", anchor - shift)) {
            return;
        }
        pas$anchorBroken = true;
        ProneAndSlideMod.LOGGER.warn("[PAS bob] 写不到 TaCZ 的 walkDistAnchor 字段，枪械走跑封顶整体放行（TaCZ 版本可能已改结构）");
    }

    @Inject(method = "getWalkDist", at = @At("RETURN"), cancellable = true, remap = false, require = 0)
    private void pas$capGunWalkDistRate(CallbackInfoReturnable<Float> cir) {
        if (pas$anchorBroken) {
            return;
        }
        // 只要被调到就证明这条 require=0 的注入真的挂上了
        ViewBobController.markGunHookSeen();
        // 门控与 TaCZ 的取数口径一致：cameraEntity 不是玩家时它读到的是别的实体或 0f
        Player player = ViewBobController.gunCameraPlayer();
        if (player == null) {
            return;
        }
        // 修正量为 0 时这里就是原值（浮点减 0 精确），逐位不变，但仪表照常采样
        float corrected = cir.getReturnValue() - ViewBobController.gunPhaseCorrection(player, pas$partialTicks());
        ViewBobController.recordGunSample(corrected, player);
        cir.setReturnValue(corrected);
    }

    /**
     * 取 TaCZ 这一帧自己用的 partialTicks（字段声明在父类 {@code ItemAnimationStateContext}，
     * {@code resolveField} 会沿类层级向上找），读不到才退回客户端帧时间。修正项里的插值口径
     * 必须与 TaCZ 原式同一个数，否则补回去的量和它减掉的量对不上。
     */
    @Unique
    private float pas$partialTicks() {
        if (TaCZCompat.readField(this, "partialTicks") instanceof Float partialTicks) {
            return partialTicks;
        }
        return Minecraft.getInstance().getFrameTime();
    }
}
