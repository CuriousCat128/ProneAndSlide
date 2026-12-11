package com.proneandslide.client;

import com.proneandslide.IPronePlayer;
import com.proneandslide.SlideData;
import com.proneandslide.config.ModConfigs;
import com.proneandslide.movement.SlideManager;
import com.proneandslide.network.ModNetwork;
import com.proneandslide.network.ServerboundActionPacket;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * 客户端输入处理：
 * - 滑铲触发（疾跑 + 潜行，含空中预输入与落地自动触发）
 * - 爬行 Z 键（按住/切换两种模式）
 * - 滑铲音效（按客户端配置）
 * - HOLD 模式松开潜行提前结束滑铲
 */
public final class ClientInputHandler {

    /** 空中预输入排队时长（ticks） */
    private static final int PRE_INPUT_TIMEOUT = 20;
    /** 预输入距地阈值 */
    private static final double PRE_INPUT_HEIGHT = 1.0D;

    private static boolean lastShiftDown;
    private static boolean slidePending;
    private static int pendingTimeout;

    /** 上一 tick 爬行键是否按下（用于上升沿检测） */
    private static boolean lastProneDown;

    /**
     * TOGGLE 模式下后摇中被挂起的起身请求：后摇结束自动执行。
     * （HOLD 为电平判定，松键请求在每次 tick 天然重试，无需挂起。）
     */
    private static boolean pendingStandUp;

    private ClientInputHandler() {
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null) {
            lastShiftDown = false;
            slidePending = false;
            pendingStandUp = false;
            return;
        }

        handleProneKey(player, mc);
        handleSlideInput(player, mc);
    }

    // =====================================================================
    // 爬行按键
    // =====================================================================

    private static void handleProneKey(LocalPlayer player, Minecraft mc) {
        IPronePlayer pronePlayer = (IPronePlayer) player;
        SlideData data = pronePlayer.pas$slideData();
        ModConfigs.ProneMode mode = ModConfigs.CLIENT.proneMode.get();

        // TaCZ 原生趴下互斥：TaCZ 持枪趴下（crawl）激活时忽略本模组趴下键，
        // 避免两套趴下状态/动画叠加冲突。仍消费点击与按键状态，防止退出 TaCZ
        // 趴下后残留的边沿/粘滞点击立即触发本模组趴下。
        if (com.proneandslide.compat.TaCZCompat.isTaCZCrawling(player)) {
            while (KeyBindings.PRONE.consumeClick()) {
            }
            lastProneDown = KeyBindings.PRONE.isDown();
            return;
        }

        // TOGGLE 模式：用 consumeClick 可靠捕获快速连按
        if (mode == ModConfigs.ProneMode.TOGGLE) {
            while (KeyBindings.PRONE.consumeClick()) {
                // PASPROBE TEMP（诊断完成后删除）
                SelfTestProbe.logInput("proneKey consumeClick pendingStandUp=" + pendingStandUp
                        + " prone=" + pronePlayer.pas$isProne() + " dive=" + data.diveRecovery);
                if (pendingStandUp) {
                    // 后摇中再次按下 = 取消挂起的起身（保持趴下）
                    pendingStandUp = false;
                } else if (pronePlayer.pas$isProne() && data.diveRecovery > 0) {
                    // 飞扑后摇中请求起身：挂起，后摇结束自动执行
                    pendingStandUp = true;
                } else {
                    pronePress(player, pronePlayer, data);
                }
            }
            lastProneDown = KeyBindings.PRONE.isDown();
            settlePendingStandUp(player);
            return;
        }

        // HOLD 模式：按住保持 / 抬起退出，用上升沿做一次性的打断/飞扑
        boolean proneDown = KeyBindings.PRONE.isDown();
        boolean pressed = proneDown && !lastProneDown;
        lastProneDown = proneDown;

        if (pressed) {
            if (data.sliding) {
                interruptSlideIntoCrawl(player, pronePlayer, data);
                return;
            }
            if (!pronePlayer.pas$isProne() && player.isSprinting() && player.onGround()) {
                dive(player);
                return;
            }
        }

        // 起身意图等待中又按住趴下键：取消意图，保持趴下
        if (proneDown && data.proneTransition == -1) {
            com.proneandslide.movement.ProneManager.setProne(player, true);
            ModNetwork.CHANNEL.sendToServer(
                    new ServerboundActionPacket(ServerboundActionPacket.SET_PRONE, true));
        }

        // 飞扑后摇中松键的起身请求被服务端拒绝；电平判定会在后摇结束后自然重试，
        // 此处先不发包，避免后摇期间每 tick 重复发送无效 SET_PRONE(false)。
        // 起身意图（-1，头顶受阻等待让位）同理：本地已登记、服务端已收到首次请求，
        // 让位后由 tick 自动离场，无需重复发包。
        boolean blockedByDiveRecovery = !proneDown && data.diveRecovery > 0;
        boolean standUpIntentPending = !proneDown && data.proneTransition == -1;
        if (proneDown != pronePlayer.pas$isProne() && !blockedByDiveRecovery && !standUpIntentPending) {
            com.proneandslide.movement.ProneManager.setProne(player, proneDown);
            ModNetwork.CHANNEL.sendToServer(
                    new ServerboundActionPacket(ServerboundActionPacket.SET_PRONE, proneDown));
        }
    }

    /**
     * 结算挂起的起身请求（TOGGLE）：后摇结束且未在起身过渡时自动执行。
     * 已不趴下或已通过其他途径起身则丢弃。
     */
    private static void settlePendingStandUp(LocalPlayer player) {
        if (!pendingStandUp) {
            return;
        }
        IPronePlayer pronePlayer = (IPronePlayer) player;
        SlideData data = pronePlayer.pas$slideData();
        if (!pronePlayer.pas$isProne() || data.proneTransition < 0) {
            pendingStandUp = false;
            return;
        }
        if (data.diveRecovery > 0) {
            return;
        }
        pendingStandUp = false;
        com.proneandslide.movement.ProneManager.setProne(player, false);
        ModNetwork.CHANNEL.sendToServer(
                new ServerboundActionPacket(ServerboundActionPacket.SET_PRONE, false));
    }

    /**
     * 单次爬行键动作（TOGGLE/HOLD 共用）：
     * 滑铲中 → 打断滑铲并切趴；疾跑在地面 → 飞扑；否则 → 切换爬行。
     */
    private static void pronePress(LocalPlayer player, IPronePlayer pronePlayer, SlideData data) {
        // PASPROBE TEMP（诊断完成后删除）
        SelfTestProbe.logInput("pronePress data.sliding=" + data.sliding + " bit=" + pronePlayer.pas$isSliding()
                + " prone=" + pronePlayer.pas$isProne() + " sprint=" + player.isSprinting()
                + " ground=" + player.onGround() + " water=" + player.isInWater() + " cd=" + data.cooldown);
        if (data.sliding) {
            interruptSlideIntoCrawl(player, pronePlayer, data);
            return;
        }
        // 起身意图等待中再按 = 取消意图（保持趴下）
        if (pronePlayer.pas$isProne() && data.proneTransition == -1) {
            com.proneandslide.movement.ProneManager.setProne(player, true);
            ModNetwork.CHANNEL.sendToServer(
                    new ServerboundActionPacket(ServerboundActionPacket.SET_PRONE, true));
            return;
        }
        if (!pronePlayer.pas$isProne() && player.isSprinting() && player.onGround()) {
            dive(player);
            return;
        }
        boolean target = !pronePlayer.pas$isProne();
        com.proneandslide.movement.ProneManager.setProne(player, target);
        ModNetwork.CHANNEL.sendToServer(
                new ServerboundActionPacket(ServerboundActionPacket.SET_PRONE, target));
    }

    /**
     * 滑铲中按爬行键：先结束本地滑铲（requestStop 会回发 STOP_SLIDE），随即切入趴姿。
     */
    private static void interruptSlideIntoCrawl(LocalPlayer player, IPronePlayer pronePlayer, SlideData data) {
        // PASPROBE TEMP（诊断完成后删除）
        SelfTestProbe.logInput("interrupt pre bit=" + pronePlayer.pas$isSliding() + " data.sliding=" + data.sliding);
        SlideManager.requestStop(player); // 结束滑铲并发送 STOP_SLIDE
        // PASPROBE TEMP（诊断完成后删除）
        SelfTestProbe.logInput("interrupt postStop bit=" + pronePlayer.pas$isSliding() + " data.sliding=" + data.sliding);
        com.proneandslide.movement.ProneManager.setProne(player, true);
        ModNetwork.CHANNEL.sendToServer(
                new ServerboundActionPacket(ServerboundActionPacket.SET_PRONE, true));
    }

    /**
     * 疾跑飞扑：本地预测 + 服务端权威执行（DIVE 包）。
     */
    private static void dive(LocalPlayer player) {
        // PASPROBE TEMP（诊断完成后删除）
        SelfTestProbe.logInput("dive() sprint=" + player.isSprinting() + " ground=" + player.onGround()
                + " water=" + player.isInWater());
        com.proneandslide.movement.ProneManager.startDive(player);
        ModNetwork.CHANNEL.sendToServer(new ServerboundActionPacket(ServerboundActionPacket.DIVE));
    }

    /**
     * 滑铲中轻按潜行键起身：结束滑铲、解除潜行切换态并自动疾跑。
     * 与打断到蹲姿不同，起身后玩家是站立奔跑而非停留在潜行位。
     */
    private static void standUpFromSlide(LocalPlayer player) {
        SlideManager.requestStop(player);
        ClientSideActionsImpl.INSTANCE.clearCrouchState(player);
        player.setSprinting(true);
    }

    // =====================================================================
    // 滑铲输入
    // =====================================================================

    private static void handleSlideInput(LocalPlayer player, Minecraft mc) {
        IPronePlayer pronePlayer = (IPronePlayer) player;
        SlideData data = pronePlayer.pas$slideData();
        boolean shiftDown = mc.options.keyShift.isDown();
        ModConfigs.SlideTriggerMode mode = ModConfigs.CLIENT.slideMode.get();
        // 玩家在游戏选项里设置的潜行模式（TOGGLE=切换潜行 / HOLD=按住潜行）。
        // keyShift 是 ToggleKeyMapping：TOGGLE 下 isDown 粘滞，HOLD 下 isDown 即物理按键。
        // 滑铲的 HOLD/TOGGLE 由 slideMode 独立控制，不得被潜行模式拖累。
        boolean isSneakToggle = mc.options.toggleCrouch().get();

        // HOLD 模式：松开潜行键提前结束并起身奔跑
        if (data.sliding && !shiftDown && mode == ModConfigs.SlideTriggerMode.HOLD) {
            standUpFromSlide(player);
        }

        // 按下沿（HOLD 轻按／TOGGLE 第一次按下开启切换态）
        boolean pressed = shiftDown && !lastShiftDown;
        // 滑铲中"按潜行起身"：HOLD 用上升沿；仅当潜行开启"切换"时，isDown 是粘滞的，
        // 第二次按下会翻回 false 表现为下降沿，该下降沿才是主动按蹲起身，需额外捕捉。
        // 若潜行为 HOLD，isDown=物理键，下降沿只是松开按键，不应结束滑铲，
        // 否则滑铲会被潜行的 HOLD 模式带成 HOLD（松开就提前结束）。
        boolean sneakTap = pressed;
        if (mode == ModConfigs.SlideTriggerMode.TOGGLE && isSneakToggle) {
            sneakTap = sneakTap || (!shiftDown && lastShiftDown);
        }
        lastShiftDown = shiftDown;

        if (sneakTap && data.sliding) {
            standUpFromSlide(player);
        }

        if (pressed && player.isSprinting()) {
            if (player.onGround()) {
                attemptSlide(player);
            } else if (nearGround(player, PRE_INPUT_HEIGHT)) {
                // 空中预输入：距地面 <= 1 格时排队，落地自动触发
                slidePending = true;
                pendingTimeout = PRE_INPUT_TIMEOUT;
            }
        }

        if (slidePending) {
            if (--pendingTimeout <= 0 || !player.isSprinting()) {
                slidePending = false;
                return;
            }
            if (player.onGround()) {
                slidePending = false;
                if (player.isSprinting()) {
                    attemptSlide(player);
                }
            }
        }
    }

    /**
     * 空中预输入是否激活（供 KeyboardInputMixin 屏蔽潜行，保持疾跑）。
     */
    public static boolean isPreInputActive(LocalPlayer player) {
        return slidePending && !player.onGround() && player.isSprinting()
                && Minecraft.getInstance().options.keyShift.isDown();
    }

    private static void attemptSlide(LocalPlayer player) {
        // TaCZ 原生趴下激活时不起滑铲：本模组的姿态锁在 updatePlayerPose 的 HEAD 取消，
        // 会连带屏蔽 TaCZ 每 tick 无条件写入的 setForcedPose(SWIMMING)，形成
        // "TaCZ 自认在趴、身体实际由本模组锁"的叠加态（两套动画/尺寸判定互相撕扯）。
        // 趴下键路径已在 handleProneKey 做过同样的互斥，滑铲是唯一的另一个入口。
        if (com.proneandslide.compat.TaCZCompat.isTaCZCrawling(player)) {
            return;
        }
        IPronePlayer pronePlayer = (IPronePlayer) player;
        if (SlideManager.canStart(player, pronePlayer.pas$slideData())) {
            SlideManager.tryStart(player, false); // 本地预测
            ModNetwork.CHANNEL.sendToServer(new ServerboundActionPacket(ServerboundActionPacket.START_SLIDE));
            playSlideSound(player);
        }
    }

    private static void playSlideSound(LocalPlayer player) {
        if (!ModConfigs.CLIENT.slideSoundEnabled.get()) {
            return;
        }
        float volume = ModConfigs.CLIENT.slideSoundVolume.get().floatValue();
        float pitch = ModConfigs.CLIENT.slideSoundPitch.get().floatValue();
        player.playSound(SoundEvents.GENERIC_SMALL_FALL, volume, pitch);
    }

    /**
     * 玩家碰撞箱下移指定距离后是否与方块碰撞（判断距地高度）。
     */
    private static boolean nearGround(LocalPlayer player, double distance) {
        AABB moved = player.getBoundingBox().move(0.0D, -distance, 0.0D);
        return !player.level().noCollision(player, moved);
    }
}
