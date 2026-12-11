package com.proneandslide.client;

import com.proneandslide.IPronePlayer;
import com.proneandslide.ProneAndSlideMod;
import com.proneandslide.SlideData;
import com.proneandslide.mixin.client.KeyMappingAccessor;
import dev.kosmx.playerAnim.api.layered.IAnimation;
import dev.kosmx.playerAnim.api.layered.ModifierLayer;
import dev.kosmx.playerAnim.api.layered.modifier.SpeedModifier;
import dev.kosmx.playerAnim.minecraftApi.PlayerAnimationAccess;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * PASPROBE TEMP —— 临时自测探针（诊断 Bug C/D），诊断完成后整体删除。
 *
 * <p>启用条件：游戏目录下存在 {@code pas_selftest.txt}（可含 {@code players=N} 行，
 * 默认 2）。存在该文件时客户端按固定时间线自动驱动一次
 * 疾跑→滑铲→趴下打断→爬行→起身 全流程（按键状态经 KeyMapping 字段写入，
 * 逻辑全部走真实输入路径），并逐 tick 输出状态行与周期性模型骨骼行。
 * 日志前缀 {@code [PASPROBE]}（服务端动作日志为 {@code [PASPROBE-S]}）。</p>
 */
public final class SelfTestProbe {

    private static int enabled = -1;
    private static int requiredPlayers = 2;

    private static boolean running;
    private static boolean started;
    private static boolean prepSent;
    private static long startAt;
    private static int t;
    private static int phase = -1;
    private static int phaseTicks;
    private static int waitTimeout;
    private static String user = "?";

    private static boolean forceWalk;
    private static boolean forceSprint;

    /**
     * 合成潜行键目标状态（null=不干预）。必须每 tick 持续写入而非一次性写入：
     * 窗口获得焦点时 {@code MouseHandler.grabMouse()} 会调用 {@code KeyMapping.setAll()}
     * 用物理键盘状态重置所有键字段，一次性写入会被静默清空（两台客户端曾因此出现一台
     * 能触发滑铲、另一台 30t 超时的假象）。持续写入下即使被清，下一 tick 即恢复。
     */
    private static Boolean forceShift;
    private static boolean slide2Logged;

    private static final Map<java.util.UUID, Long> LAST_MODEL_LOG = new HashMap<>();

    private SelfTestProbe() {
    }

    public static boolean isEnabled() {
        if (enabled == -1) {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.gameDirectory == null) {
                return false;
            }
            Path file = mc.gameDirectory.toPath().resolve("pas_selftest.txt");
            enabled = Files.exists(file) ? 1 : 0;
            if (enabled == 1) {
                try {
                    List<String> lines = Files.readAllLines(file);
                    for (String line : lines) {
                        String s = line.trim();
                        if (s.startsWith("players=")) {
                            requiredPlayers = Integer.parseInt(s.substring("players=".length()).trim());
                        }
                    }
                } catch (Exception ignored) {
                }
            }
        }
        return enabled == 1;
    }

    /** 供 KeyboardInputMixin 读取：强制前进。 */
    public static boolean forceWalk() {
        return forceWalk && isEnabled();
    }

    // =====================================================================
    // 主循环
    // =====================================================================

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !isEnabled()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) {
            running = false;
            started = false;
            forceWalk = false;
            forceSprint = false;
            forceShift = null;
            return;
        }
        if (!started) {
            if (mc.level.players().size() < requiredPlayers) {
                return;
            }
            if (!prepSent) {
                prepSent = true;
                prepareTestSite(mc, mc.player);
                // 两个客户端读到同一台机器的时钟：对齐到下一个 20s 边界起步，
                // 保证两条时间线逐 tick 对齐（跨客户端 SELF/REMOTE 行可直接对照）。
                long now = System.currentTimeMillis();
                long next = (now / 20000L + 1L) * 20000L;
                if (next - now < 5000L) {
                    next += 20000L;
                }
                startAt = next;
                log("PROBE_ARMED players=" + mc.level.players().size() + " required=" + requiredPlayers
                        + " startInMs=" + (startAt - now));
                return;
            }
            if (System.currentTimeMillis() < startAt) {
                return;
            }
            started = true;
            t = 0;
            phase = -1;
            user = mc.getUser().getName();
            log("PROBE_START players=" + mc.level.players().size() + " required=" + requiredPlayers);
            return;
        }

        maintainLookAt(mc);
        maintainForcedInput(mc, mc.player);
        stepTimeline(mc, mc.player);
        logLocal(mc, mc.player);
        if (t % 10 == 0) {
            logAll(mc);
        }
        t++;
    }

    private static void maintainForcedInput(Minecraft mc, LocalPlayer player) {
        if (forceSprint) {
            setDown(mc.options.keySprint, true);
            player.setSprinting(true);
        } else {
            setDown(mc.options.keySprint, false);
        }
        if (forceShift != null) {
            setDown(mc.options.keyShift, forceShift);
        }
    }

    /**
     * 传送双方到空中石台并摆好相位：玩家1 站西侧、玩家2 站南侧，互相注视。
     * 全程第三人称背后视角——本地模型渲染才会触发 MODEL SELF 行（第一人称不渲染自身模型）。
     */
    private static void prepareTestSite(Minecraft mc, LocalPlayer player) {
        mc.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        var conn = player.connection;
        conn.sendCommand("fill 90 100 90 130 100 130 minecraft:stone");
        conn.sendCommand("fill 90 101 90 130 109 130 minecraft:air");
        conn.sendCommand("gamerule doMobSpawning false");
        String name = mc.getUser().getName();
        if (name.endsWith("1")) {
            conn.sendCommand("tp " + name + " 106.5 101.0 110.5");
        } else {
            conn.sendCommand("tp " + name + " 110.5 101.0 114.5");
        }
        log("PREP commands sent");
    }

    /** 每 tick 锁定视线朝向另一名玩家（水平），保证双端模型始终互在画面内。 */
    private static void maintainLookAt(Minecraft mc) {
        LocalPlayer self = mc.player;
        AbstractClientPlayer other = null;
        for (AbstractClientPlayer p : mc.level.players()) {
            if (p != self) {
                other = p;
                break;
            }
        }
        if (other == null) {
            return;
        }
        double dx = other.getX() - self.getX();
        double dz = other.getZ() - self.getZ();
        float yaw = (float) (Mth.atan2(-dx, dz) * (180.0D / Math.PI));
        self.setYRot(yaw);
        self.yRotO = yaw;
        self.setXRot(0.0F);
        self.xRotO = 0.0F;
        self.setYHeadRot(yaw);
        self.yHeadRotO = yaw;
    }

    private static void stepTimeline(Minecraft mc, LocalPlayer player) {
        IPronePlayer pp = (IPronePlayer) player;
        SlideData data = pp.pas$slideData();
        boolean sliding = pp.pas$isSliding();
        boolean prone = pp.pas$isProne();
        phaseTicks++;
        if (waitTimeout > 0) {
            waitTimeout--;
        }

        if (phase < 0) {
            // 缓冲：等玩家落地再开始
            if (player.onGround() && phaseTicks > 40) {
                enter(0);
            }
            return;
        }
        switch (phase) {
            case 0 -> {
                forceWalk = true;
                forceSprint = true;
                if (phaseTicks == 1) {
                    log("PHASE0 walk+sprint");
                }
                if (phaseTicks >= 20) {
                    enter(1);
                }
            }
            case 1 -> {
                if (phaseTicks == 1) {
                    log("PHASE1 shift-tap");
                    forceShift = Boolean.TRUE;
                    // TOGGLE 潜行下按键状态是粘滞的（真实玩家轻按后不会产生字段下降沿），
                    // 因此维持 true——释放由后续阶段按需模拟（phase7 的"二次按下"）。
                }
                if (sliding) {
                    log("SLIDE_DETECTED t=" + t);
                    enter(2);
                } else if (phaseTicks > 30) {
                    log("SLIDE_NOT_DETECTED give up");
                    enter(3);
                }
            }
            case 2 -> {
                // 滑铲进行中，等 10t 后按趴下键打断；未进入趴姿则每 8t 重按（真实玩家会反复按）
                if (phaseTicks == 10) {
                    log("CLICK1 pre dataSliding=" + data.sliding + " bit=" + pp.pas$isSliding()
                            + " prone=" + prone + " sprint=" + player.isSprinting()
                            + " ground=" + player.onGround() + " water=" + player.isInWater()
                            + " cd=" + data.cooldown + " ticks=" + data.ticks);
                }
                if (phaseTicks == 10 || (phaseTicks > 10 && phaseTicks % 8 == 2 && !prone)) {
                    log("PHASE2 prone-press (interrupt) sliding=" + sliding + " dataSliding=" + data.sliding);
                    clickKey(KeyBindings.PRONE);
                }
                if (prone) {
                    log("CRAWL_ENTERED t=" + t);
                    enter(3);
                } else if (phaseTicks > 45) {
                    log("PRONE_INTERRUPT_FAILED bit=" + pp.pas$isSliding() + " dataSliding=" + data.sliding);
                    enter(3);
                }
            }
            case 3 -> {
                // 移动爬行 30t（前进持续）
                forceWalk = true;
                if (phaseTicks == 1) {
                    log("PHASE3 crawl-moving");
                }
                if (phaseTicks >= 30) {
                    enter(4);
                }
            }
            case 4 -> {
                // 静止爬行 30t（松开前进）
                forceWalk = false;
                forceSprint = false;
                if (phaseTicks == 1) {
                    log("PHASE4 crawl-idle");
                }
                if (phaseTicks >= 30) {
                    enter(5);
                }
            }
            case 5 -> {
                if (phaseTicks == 1) {
                    log("CLICK2 pre dataSliding=" + data.sliding + " bit=" + pp.pas$isSliding()
                            + " prone=" + prone + " sprint=" + player.isSprinting()
                            + " ground=" + player.onGround() + " water=" + player.isInWater()
                            + " cd=" + data.cooldown + " ticks=" + data.ticks);
                }
                if (phaseTicks == 1 || (phaseTicks > 1 && phaseTicks % 8 == 5 && prone)) {
                    log("PHASE5 prone-press (stand) prone=" + prone);
                    clickKey(KeyBindings.PRONE);
                }
                if (!prone) {
                    log("STANDUP_DONE t=" + t);
                    enter(6);
                } else if (phaseTicks > 40) {
                    log("STANDUP_FAILED still prone");
                    enter(6);
                }
            }
            case 6 -> {
                // 起身后静置观察 60t（无输入），捕捉"保持滑铲状态"类残留
                if (phaseTicks == 1) {
                    log("PHASE6 observe-after-standup");
                }
                if (phaseTicks >= 60) {
                    enter(7);
                }
            }
            case 7 -> {
                // 二次滑铲验证：起身后应能正常再滑。
                // 模拟 TOGGLE 潜行的两次物理按下：第一次按下把粘滞态翻回 false（下降沿），
                // 第二次按下重新开启切换态并触发滑铲（上升沿 + 疾跑 → attemptSlide）。
                forceWalk = true;
                forceSprint = true;
                if (phaseTicks == 1) {
                    log("PHASE7 second-slide sprint");
                }
                if (phaseTicks == 10) {
                    forceShift = Boolean.FALSE;
                }
                if (phaseTicks == 12) {
                    forceShift = Boolean.TRUE;
                }
                if (sliding && !slide2Logged) {
                    slide2Logged = true;
                    log("SLIDE2_DETECTED t=" + t);
                }
                if (phaseTicks >= 40) {
                    enter(8);
                }
            }
            case 8 -> {
                forceWalk = false;
                forceSprint = false;
                forceShift = Boolean.FALSE;
                if (phaseTicks == 1) {
                    log("PHASE8 release-all observe");
                }
                if (phaseTicks >= 40) {
                    log("PROBE_END t=" + t);
                    enter(9);
                }
            }
            case 9 -> {
                forceWalk = false;
                forceSprint = false;
            }
            default -> {
            }
        }
    }

    private static void enter(int next) {
        phase = next;
        phaseTicks = 0;
        log("ENTER_PHASE " + next + " state[" + localStateSummary() + "]");
    }

    // =====================================================================
    // 日志
    // =====================================================================

    private static String localStateSummary() {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null) {
            return "no-player";
        }
        IPronePlayer pp = (IPronePlayer) player;
        SlideData d = pp.pas$slideData();
        return "slidingBit=" + pp.pas$isSliding() + " proneBit=" + pp.pas$isProne()
                + " dataSliding=" + d.sliding + " ticks=" + d.ticks + " trans=" + d.proneTransition
                + " pose=" + player.getPose() + " sprint=" + player.isSprinting();
    }

    private static void logLocal(Minecraft mc, LocalPlayer player) {
        if (t % 2 != 0) {
            return; // 每 2 tick 一行，降低噪音
        }
        IPronePlayer pp = (IPronePlayer) player;
        SlideData d = pp.pas$slideData();
        log("TICK slidingBit=" + pp.pas$isSliding() + " proneBit=" + pp.pas$isProne()
                + " dataSliding=" + d.sliding + " ticks=" + d.ticks + " speed=" + String.format("%.4f", d.speed)
                + " cd=" + d.cooldown + " trans=" + d.proneTransition + " dive=" + d.diveRecovery
                + " pose=" + player.getPose() + " state=" + AnimationController.postureStateName(player)
                + " sprint=" + player.isSprinting() + " shiftKey=" + mc.options.keyShift.isDown()
                + " inputShift=" + player.input.shiftKeyDown + " ground=" + player.onGround()
                + " water=" + player.isInWater() + " crouch=" + player.isCrouching()
                + " scr=" + (mc.screen != null) + " focus=" + mc.isWindowActive()
                + " y=" + String.format("%.3f", player.getY())
                + " dxy=" + String.format("%.4f", Math.hypot(player.getX() - player.xo, player.getZ() - player.zo)));
    }

    private static void logAll(Minecraft mc) {
        for (AbstractClientPlayer p : mc.level.players()) {
            IPronePlayer pp = (IPronePlayer) p;
            SlideData d = pp.pas$slideData();
            String who = (p == mc.player ? "SELF" : "REMOTE") + ":" + p.getGameProfile().getName();
            ModifierLayer<IAnimation> main = layer(p, ClientSetup.LAYER_ID);
            ModifierLayer<IAnimation> slide = layer(p, ClientSetup.SLIDE_LAYER_ID);
            SpeedModifier sm = AnimationController.SPEED_MODIFIERS.get(p);
            log("STATE " + who
                    + " slidingBit=" + pp.pas$isSliding() + " proneBit=" + pp.pas$isProne()
                    + " dataSliding=" + d.sliding + " trans=" + d.proneTransition
                    + " pose=" + p.getPose() + " state=" + AnimationController.postureStateName(p)
                    + " mainLayer=" + (main == null ? "NULL" : animDesc(main))
                    + " slideLayer=" + (slide == null ? "NULL" : animDesc(slide))
                    + " speedMod=" + (sm == null ? "-" : String.format("%.2f", sm.speed))
                    + " swimRaw=" + String.format("%.2f", p.getSwimAmount(1.0F))
                    + " crouch=" + p.isCrouching() + " sprint=" + p.isSprinting()
                    + " y=" + String.format("%.3f", p.getY()));
        }
    }

    private static String animDesc(ModifierLayer<IAnimation> layer) {
        IAnimation anim = layer.getAnimation();
        return (anim == null ? "null" : anim.getClass().getSimpleName()) + (layer.isActive() ? "/on" : "/off");
    }

    private static ModifierLayer<IAnimation> layer(AbstractClientPlayer player, net.minecraft.resources.ResourceLocation id) {
        IAnimation animation = PlayerAnimationAccess.getPlayerAssociatedData(player).get(id);
        if (animation instanceof ModifierLayer) {
            @SuppressWarnings("unchecked")
            ModifierLayer<IAnimation> layer = (ModifierLayer<IAnimation>) animation;
            return layer;
        }
        return null;
    }

    /** 供模型 mixin 调用：节流输出最终骨骼值。 */
    public static void logModel(AbstractClientPlayer player, PlayerModel<?> model) {
        if (!isEnabled() || !started) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        IPronePlayer pp = (IPronePlayer) player;
        boolean posture = pp.pas$isProne() || pp.pas$isSliding()
                || AnimationController.isMovementPoseActive(player)
                || AnimationController.isPostureOrTransition(player);
        long gt = mc.level.getGameTime();
        Long last = LAST_MODEL_LOG.get(player.getUUID());
        long interval = posture ? 10 : 20;
        if (last != null && gt - last < interval) {
            return;
        }
        LAST_MODEL_LOG.put(player.getUUID(), gt);
        String who = (player == mc.player ? "SELF" : "REMOTE") + ":" + player.getGameProfile().getName();
        log("MODEL " + who
                + " pose=" + player.getPose() + " proneBit=" + pp.pas$isProne() + " slidingBit=" + pp.pas$isSliding()
                + " crouchField=" + model.crouching + " swimField=" + String.format("%.2f", model.swimAmount)
                + " body[rx=" + fmt(model.body.xRot) + " ry=" + fmt(model.body.yRot) + " rz=" + fmt(model.body.zRot)
                + " y=" + fmt3(model.body.y) + " z=" + fmt3(model.body.z) + "]"
                + " head[rx=" + fmt(model.head.xRot) + " ry=" + fmt(model.head.yRot) + " rz=" + fmt(model.head.zRot)
                + " y=" + fmt3(model.head.y) + "]"
                + " rArm[rx=" + fmt(model.rightArm.xRot) + " y=" + fmt3(model.rightArm.y) + "]"
                + " lArm[rx=" + fmt(model.leftArm.xRot) + " y=" + fmt3(model.leftArm.y) + "]"
                + " rLeg[rx=" + fmt(model.rightLeg.xRot) + "]"
                + " lLeg[rx=" + fmt(model.leftLeg.xRot) + "]");
    }

    /** 供渲染 mixin 调用：节流输出游泳分支决策。 */
    public static void logRenderDecision(AbstractClientPlayer player, String tag, String decision) {
        if (!isEnabled() || !started) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        long gt = mc.level.getGameTime();
        if (gt % 20 != 0) {
            return;
        }
        String who = (player == mc.player ? "SELF" : "REMOTE") + ":" + player.getGameProfile().getName();
        log("RENDER " + tag + " " + who + " " + decision);
    }

    // =====================================================================
    // 工具
    // =====================================================================

    private static void setDown(KeyMapping km, boolean down) {
        ((KeyMappingAccessor) (Object) km).pas$setDownField(down);
    }

    private static void clickKey(KeyMapping km) {
        KeyMappingAccessor acc = (KeyMappingAccessor) (Object) km;
        acc.pas$setClickCount(acc.pas$getClickCount() + 1);
    }

    /** 供输入处理路径调用：记录按键分支决策（诊断用，随时可删）。 */
    public static void logInput(String msg) {
        if (isEnabled() && started) {
            log("INPUT " + msg);
        }
    }

    private static String fmt(float v) {
        return String.format("%.2f", v);
    }

    private static String fmt3(float v) {
        return String.format("%.3f", v);
    }

    private static void log(String msg) {
        ProneAndSlideMod.LOGGER.info("[PASPROBE] " + user + " t=" + t + " phase=" + phase + " " + msg);
    }
}
