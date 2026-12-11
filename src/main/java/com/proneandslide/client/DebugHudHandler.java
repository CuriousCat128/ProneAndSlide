package com.proneandslide.client;

import com.proneandslide.IPronePlayer;
import com.proneandslide.ProneAndSlideMod;
import com.proneandslide.SlideData;
import com.proneandslide.config.ModConfigs;
import com.proneandslide.movement.PostureEyeHeights;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraftforge.client.gui.overlay.ForgeGui;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * 运动示数器 HUD：把"相机到底动了多少"和"人物到底跑多快"变成屏幕上的读数。
 *
 * <p><b>为什么要有"实测"这一列</b>：滑铲弹跳的偏移是我们按 tick 算出来再叠加到相机上的，
 * 中间隔着帧内插值、姿态眼高轨迹与防穿墙夹取。只看配置值无法判断某一段有没有被吃掉，
 * 所以这里同时给三样东西：
 * <ul>
 *   <li>{@code cam eye} —— 本帧相机 Y 减去<b>插值后</b>脚底 Y，即眼睛真正感受到的视高；</li>
 *   <li>{@code bob} —— {@link CameraOffsetHandler} 本帧实际施加的偏移目标；</li>
 *   <li>{@code Δ vs slide} —— 相对滑铲标准视高（{@link PostureEyeHeights#SLIDE}）的偏差。</li>
 * </ul>
 * bob 与 cam eye 的差解释"偏移去哪了"，Δ 与配置下潜深度的差解释"有没有到位"。
 * 弹跳整发只有约 0.4 秒，靠 live 读数抓不住峰值，所以每段滑铲另锁存<b>最低相机视高</b>与
 * <b>最大 |偏移|</b>，段末再打一行日志（{@code [PAS bounce]}），可以对着日志文件复核。</p>
 *
 * <p><b>速度读数</b>：位移按<b>自维护</b>的上 tick 采样点相减，不用 {@code Entity.xo/zo}——
 * 那两个字段由原版在别处写入，时序不受我们控制。再沿朝向分解成 {@code fwd}/{@code strafe}，
 * 于是"四向奔跑速度不统一"这类问题可以直接读出来：向前疾跑的 fwd、侧向疾跑的 strafe 与总速
 * 三者一比就知道。{@code sprint peak} 是本段疾跑期间的峰值总速（松开疾跑清零）。</p>
 */
public final class DebugHudHandler {

    private static final float PI_OVER_180 = (float) Math.PI / 180.0F;

    private static boolean visible;

    /** 上一 tick 的采样位置与 tick 号（自己维护，见类注释） */
    private static double lastX;
    private static double lastZ;
    private static int lastSampleTick = -1;

    private static double speedBt;
    private static double forwardBt;
    private static double strafeBt;
    private static double sprintPeakBt;

    /** 本段滑铲锁存的极值 */
    private static double camEyeMin = Double.NaN;
    private static double bobAbsMax;
    private static boolean wasSliding;

    private DebugHudHandler() {
    }

    public static void toggle() {
        visible = !visible;
        resetLatches();
        lastSampleTick = -1;
        ProneAndSlideMod.LOGGER.info("[PAS readout] 示数器 {}", visible ? "开启" : "关闭");
        LocalPlayer player = Minecraft.getInstance().player;
        if (player != null) {
            // 条提示：按下去立刻在动作条看到反馈，不用再猜"按键有没有被系统/笔记本 Fn 吃掉"
            player.displayClientMessage(Component.translatable(
                    visible ? "proneandslide.readout.on" : "proneandslide.readout.off"), true);
        }
    }

    private static void resetLatches() {
        camEyeMin = Double.NaN;
        bobAbsMax = 0.0D;
        wasSliding = false;
        speedBt = 0.0D;
        forwardBt = 0.0D;
        strafeBt = 0.0D;
        sprintPeakBt = 0.0D;
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (!visible || event.phase != TickEvent.Phase.END) {
            return;
        }
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) {
            return;
        }
        int tick = player.tickCount;
        if (lastSampleTick >= 0 && tick > lastSampleTick) {
            double dx = player.getX() - lastX;
            double dz = player.getZ() - lastZ;
            // 掉帧时一个采样区间可能跨多个 tick，除以实际间隔才是"每 tick"速度
            double span = (double) (tick - lastSampleTick);
            float yawRad = player.getYRot() * PI_OVER_180;
            float sin = Mth.sin(yawRad);
            float cos = Mth.cos(yawRad);
            speedBt = Math.sqrt(dx * dx + dz * dz) / span;
            forwardBt = (dx * (double) -sin + dz * (double) cos) / span;
            strafeBt = (dx * (double) cos + dz * (double) sin) / span;
            sprintPeakBt = player.isSprinting() ? Math.max(sprintPeakBt, speedBt) : 0.0D;
        }
        lastX = player.getX();
        lastZ = player.getZ();
        lastSampleTick = tick;
    }

    /**
     * GUI overlay 回调（由 {@link ClientSetup} 在 mod 总线注册到准星之上）。
     * Forge 1.20.1 已没有 {@code RenderGameOverlayEvent}，自定义 HUD 走 {@code IGuiOverlay}。
     */
    public static void render(ForgeGui gui, GuiGraphics graphics, float partialTick, int width, int height) {
        if (!visible) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null) {
            return;
        }

        Camera camera = mc.gameRenderer.getMainCamera();
        double feetY = Mth.lerp(partialTick, player.yo, player.getY());
        double camEye = camera.getPosition().y - feetY;
        double bob = CameraOffsetHandler.lastBobOffset();
        SlideData data = ((IPronePlayer) player).pas$slideData();
        double standard = (double) PostureEyeHeights.SLIDE;

        if (data.sliding) {
            if (!wasSliding) {
                camEyeMin = Double.NaN;
                bobAbsMax = 0.0D;
            }
            camEyeMin = Double.isNaN(camEyeMin) ? camEye : Math.min(camEyeMin, camEye);
            bobAbsMax = Math.max(bobAbsMax, Math.abs(bob));
        } else if (wasSliding) {
            ProneAndSlideMod.LOGGER.info("[PAS bounce] 本段滑铲 age={} 最低相机视高={} Δvs标准={} 最大|偏移|={} 配置下潜={}",
                    data.ticks,
                    fmt(camEyeMin),
                    fmt(Double.isNaN(camEyeMin) ? Double.NaN : camEyeMin - standard),
                    fmt(bobAbsMax),
                    fmt(ModConfigs.CLIENT.slideViewBobAmplitude.get()));
        }
        wasSliding = data.sliding;

        int y = 4;
        draw(graphics, mc, y, "cam eye " + fmt(camEye)
                + "  bob " + signed(bob)
                + "  D vs slide " + signed(camEye - standard));
        y += 12;
        draw(graphics, mc, y, "eye path " + fmt((double) player.getEyeHeight())
                + "  sliding " + (data.sliding ? 1 : 0)
                + "  age " + data.ticks
                + "  dip cfg " + fmt(ModConfigs.CLIENT.slideViewBobAmplitude.get()));
        y += 12;
        draw(graphics, mc, y, "slide min cam eye " + fmt(camEyeMin)
                + "  max |bob| " + fmt(bobAbsMax));
        y += 12;
        draw(graphics, mc, y, "speed " + fmt(speedBt) + " b/t = " + fmt(speedBt * 20.0D) + " b/s"
                + "  sprint peak " + fmt(sprintPeakBt)
                + (player.onGround() ? "  ground" : "  air"));
        y += 12;
        draw(graphics, mc, y, "fwd " + signed(forwardBt)
                + "  strafe " + signed(strafeBt)
                + "  yaw " + fmt(player.getYRot()));
        y += 12;
        // raw/capped 只在原版 View Bobbing 开着时推进（bobView 不被调用就没有采样点）
        draw(graphics, mc, y, "bob raw " + fmt(ViewBobController.rawIncrement())
                + "  capped " + fmt(ViewBobController.appliedIncrement())
                + "  cap " + fmt(ViewBobController.capPerTick())
                + "  lag " + fmt(ViewBobController.phaseLag())
                + "  " + fmt(ViewBobController.verticalHz()) + " hz"
                + "  amp " + fmt(ViewBobController.appliedAmplitude()));
        y += 12;
        // taczhook 只在 TaCZ 的 getWalkDist 真被改写后才亮：require=0 会静默失效，
        // 没有这一位就分不清"枪械封顶没生效"和"根本没封顶"
        draw(graphics, mc, y, "bob flags rate=" + (ModConfigs.CLIENT.viewBobRateCap.get() ? 1 : 0)
                + "  guns=" + (ModConfigs.CLIENT.viewBobCapGuns.get() ? 1 : 0)
                + "  taczhook=" + (ViewBobController.gunHookSeen() ? 1 : 0));
        y += 12;
        // 锯齿与"真·tick 量化"肉眼分不出，靠这两个计数：back≈每秒20次是回跳，still 大是根本没插值。
        // 开关关掉后注入不再采样，计数会冻在最后一次值上，所以这里直接不显示旧数，避免看着像还在抖
        draw(graphics, mc, y, ModConfigs.CLIENT.viewBobCapGuns.get()
                ? "gun D " + signed(ViewBobController.gunDelta())
                + "  back " + ViewBobController.gunBackSteps() + "/20t"
                + "  still " + ViewBobController.gunStillSamples() + "/20t"
                : "gun probe off");
    }

    private static void draw(GuiGraphics graphics, Minecraft mc, int y, String text) {
        // backgroundColor=true 走原版那套扁平静态底，不加渐变也不加透明叠层
        graphics.drawString(mc.font, text, 4, y, 0xFFFFFF, true);
    }

    private static String fmt(double v) {
        return String.format(java.util.Locale.ROOT, "%.4f", v);
    }

    private static String signed(double v) {
        return String.format(java.util.Locale.ROOT, "%+.4f", v);
    }
}
