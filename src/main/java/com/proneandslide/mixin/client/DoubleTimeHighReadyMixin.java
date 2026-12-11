package com.proneandslide.mixin.client;

import com.proneandslide.IPronePlayer;
import com.proneandslide.ProneAndSlideMod;
import com.proneandslide.client.AnimationController;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.client.event.RenderHandEvent;
import net.minecraftforge.event.TickEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.reflect.Field;

/**
 * DoubleTime 兼容：本模组滑铲/爬行姿态期间让它的 High Ready 持枪表现平滑退场。
 *
 * <p>DoubleTime 的 {@code HighReady} 在 {@code RenderHandEvent} 里直接给第一人称
 * 枪/手叠 PoseStack 变换（高姿位移 + 俯仰/偏航/滚转 + 冲刺弹簧），并在
 * {@code PlayerModel.setupAnim} TAIL 改写主手/副手臂旋转。滑铲期间它的
 * {@code blend} 仍为 1（只跟随 {@code TacSprint.running()}），所以整段滑铲都带着高姿。</p>
 *
 * <p><b>必须在渲染帧粒度淡化</b>：{@code blend/blendWas} 由 DoubleTime 在 tick 末尾更新，
 * 渲染时再用 partialTick 插值。如果只在 tick 里缩放这两个字段，淡化会被量化到 20Hz，
 * 看起来像掉帧。这里每帧在 {@code onRenderHand}/{@code pose} 入口按
 * {@code lerp(partialTick, fadeWas, fade)} 临时缩放字段，方法返回时恢复，
 * 因此淡化是逐帧的，且不会污染 DoubleTime 自己的弹簧状态。</p>
 *
 * <p>本地玩家按渲染帧缩放；远程玩家没有与本地同步的淡化时钟，姿态期间直接跳过
 * {@code pose}（第三人称观感为瞬时切换，不影响第一人称手感）。副手则
 * 留在原地等枪落下来：{@code freeingOffHand} 在淡化完成前保持 true（DoubleTime 的
 * 自由左臂），等高姿基本落完再交回 TaCZ 的持枪左手，避免左手提前伸出去够还在高处的枪。</p>
 *
 * <p>DoubleTime 是可选依赖，字段用反射读写；失败时退回"姿态期间直接取消"，
 * 绝不让客户端启动崩掉。</p>
 */
@Pseudo
@Mixin(targets = "com.efec9.doubletime.client.HighReady", remap = false)
public abstract class DoubleTimeHighReadyMixin {

    /** 0.2s @ 20tps = 4 tick */
    private static final float FADE_STEP = 1.0F / 4.0F;

    /** 副手留到高姿只剩约 15% 时再回枪 */
    private static final float OFFHAND_AT = 0.75F;

    private static float pas$fade;
    private static float pas$fadeWas;
    private static boolean pas$tickHooked;

    private static boolean pas$handScaled;
    private static float pas$handBlend;
    private static float pas$handBlendWas;

    private static boolean pas$poseScaled;
    private static float pas$poseBlend;
    private static float pas$poseBlendWas;

    private static Field pas$blendField;
    private static Field pas$blendWasField;
    private static int pas$fieldsState;
    private static boolean pas$warned;

    @Inject(method = "onClientTick", at = @At("HEAD"), remap = false, require = 0)
    private static void pas$safetyRestore(TickEvent.ClientTickEvent event, CallbackInfo ci) {
        pas$restoreHand();
        pas$restorePose();
    }

    @Inject(method = "onClientTick", at = @At("RETURN"), remap = false, require = 0)
    private static void pas$tickFade(TickEvent.ClientTickEvent event, CallbackInfo ci) {
        pas$tickHooked = true;
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        pas$fadeWas = pas$fade;
        boolean ownsPose = pas$postureOwnsPose(Minecraft.getInstance().player);
        pas$fade = Mth.clamp(pas$fade + (ownsPose ? FADE_STEP : -FADE_STEP), 0.0F, 1.0F);
    }

    @Inject(method = "onRenderHand", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private static void pas$scaleHand(RenderHandEvent event, CallbackInfo ci) {
        pas$restoreHand();
        if (!(pas$tickHooked && pas$resolveFields())) {
            if (pas$postureOwnsPose(Minecraft.getInstance().player)) {
                ci.cancel();
            }
            return;
        }
        float fadeNow = pas$fadeAt(event.getPartialTick());
        float scale = pas$scale(fadeNow);
        if (scale >= 1.0F) {
            return;
        }
        pas$handBlend = pas$readBlend();
        pas$handBlendWas = pas$readBlendWas();
        if (Float.isNaN(pas$handBlend) || Float.isNaN(pas$handBlendWas)) {
            return;
        }
        pas$handScaled = true;
        pas$writeBlend(pas$handBlend * scale, pas$handBlendWas * scale);
    }

    @Inject(method = "onRenderHand", at = @At("RETURN"), remap = false, require = 0)
    private static void pas$unscaleHand(RenderHandEvent event, CallbackInfo ci) {
        pas$restoreHand();
    }

    @Inject(method = "pose", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private static void pas$scalePose(HumanoidModel<?> model, Player player,
                                      float limbSwing, float limbSwingAmount,
                                      float ageInTicks, CallbackInfo ci) {
        pas$restorePose();
        boolean local = player == Minecraft.getInstance().player;
        if (!local) {
            if (pas$postureOwnsPose(player)) {
                ci.cancel();
            }
            return;
        }
        // 第一人称手模型的 pose 已在 onRenderHand 的缩放窗口内，不重复缩放
        if (pas$handScaled || !(pas$tickHooked && pas$resolveFields())) {
            if (pas$postureOwnsPose(player) && !pas$handScaled) {
                ci.cancel();
            }
            return;
        }
        float partial = ageInTicks - Mth.floor(ageInTicks);
        float scale = pas$scale(pas$fadeAt(partial));
        if (scale >= 1.0F) {
            return;
        }
        pas$poseBlend = pas$readBlend();
        pas$poseBlendWas = pas$readBlendWas();
        if (Float.isNaN(pas$poseBlend) || Float.isNaN(pas$poseBlendWas)) {
            return;
        }
        pas$poseScaled = true;
        pas$writeBlend(pas$poseBlend * scale, pas$poseBlendWas * scale);
    }

    @Inject(method = "pose", at = @At("RETURN"), remap = false, require = 0)
    private static void pas$unscalePose(HumanoidModel<?> model, Player player,
                                        float limbSwing, float limbSwingAmount,
                                        float ageInTicks, CallbackInfo ci) {
        pas$restorePose();
    }

    /**
     * 副手在淡化完成前保持"自由"（DoubleTime 的自由左臂，留在原地），
     * 等高姿基本落完再交回 TaCZ 的持枪左手。
     *
     * <p>在 RETURN 改值而非 HEAD 直接返回，是为了保留 DoubleTime 自己的启用条件
     * （重武器、配置开关、TaCZ 集成等）：原值为 false 时说明本来就没有"自由左手"，
     * 我们不该凭空造一个。</p>
     *
     * <p><b>只认瞬时姿态标志</b>（{@code pas$isSliding()/pas$isProne()}），不含
     * {@code isPostureOrTransition} 的起身尾巴/过渡态：战术冲刺期间 DoubleTime 自己
     * 会松开支撑手，本模组绝不能在那时把它按回枪上。旧写法用了含过渡的谓词，滑铲刚结束、
     * 人已在战术冲刺的第一 tick 仍会被按回枪上。</p>
     */
    @Inject(method = "freeingOffHand", at = @At("RETURN"), cancellable = true, remap = false, require = 0)
    private static void pas$letTheGunComeToTheHand(CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValueZ() || !pas$tickHooked || !pas$resolveFields()
                || !pas$instantPosture(Minecraft.getInstance().player)) {
            return;
        }
        cir.setReturnValue(pas$fade < OFFHAND_AT);
    }

    private static boolean pas$instantPosture(Player player) {
        return player instanceof IPronePlayer prone && (prone.pas$isProne() || prone.pas$isSliding());
    }

    private static float pas$fadeAt(float partial) {
        return Mth.lerp(partial, pas$fadeWas, pas$fade);
    }

    private static float pas$scale(float fadeNow) {
        float eased = fadeNow * fadeNow * (3.0F - 2.0F * fadeNow);
        return 1.0F - eased;
    }

    private static void pas$restoreHand() {
        if (!pas$handScaled) {
            return;
        }
        pas$handScaled = false;
        pas$writeBlend(pas$handBlend, pas$handBlendWas);
    }

    private static void pas$restorePose() {
        if (!pas$poseScaled) {
            return;
        }
        pas$poseScaled = false;
        pas$writeBlend(pas$poseBlend, pas$poseBlendWas);
    }

    private static boolean pas$postureOwnsPose(Player player) {
        return player instanceof AbstractClientPlayer acp
                && AnimationController.isPostureOrTransition(acp);
    }

    private static boolean pas$resolveFields() {
        if (pas$fieldsState != 0) {
            return pas$fieldsState > 0;
        }
        try {
            Class<?> target = Class.forName("com.efec9.doubletime.client.HighReady");
            Field blend = target.getDeclaredField("blend");
            Field blendWas = target.getDeclaredField("blendWas");
            blend.setAccessible(true);
            blendWas.setAccessible(true);
            pas$blendField = blend;
            pas$blendWasField = blendWas;
            pas$fieldsState = 1;
        } catch (Throwable t) {
            pas$fieldsState = -1;
            pas$warnOnce(t);
        }
        return pas$fieldsState == 1;
    }

    private static float pas$readBlend() {
        try {
            return pas$blendField.getFloat(null);
        } catch (Throwable t) {
            pas$fieldsFailed(t);
            return Float.NaN;
        }
    }

    private static float pas$readBlendWas() {
        try {
            return pas$blendWasField.getFloat(null);
        } catch (Throwable t) {
            pas$fieldsFailed(t);
            return Float.NaN;
        }
    }

    private static boolean pas$writeBlend(float blend, float blendWas) {
        try {
            pas$blendField.setFloat(null, blend);
            pas$blendWasField.setFloat(null, blendWas);
            return true;
        } catch (Throwable t) {
            pas$fieldsFailed(t);
            return false;
        }
    }

    private static void pas$fieldsFailed(Throwable t) {
        pas$fieldsState = -1;
        pas$warnOnce(t);
    }

    private static void pas$warnOnce(Throwable t) {
        if (pas$warned) {
            return;
        }
        pas$warned = true;
        ProneAndSlideMod.LOGGER.warn(
                "[PAS] DoubleTime HighReady 的 blend 字段不可用，退回瞬时压制（滑铲时高姿会硬切）", t);
    }
}
