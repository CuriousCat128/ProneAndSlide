package com.proneandslide.client;

import com.proneandslide.ProneAndSlideMod;
import com.proneandslide.movement.ClientSideActions;
import dev.kosmx.playerAnim.api.layered.IAnimation;
import dev.kosmx.playerAnim.api.layered.ModifierLayer;
import dev.kosmx.playerAnim.api.layered.modifier.SpeedModifier;
import dev.kosmx.playerAnim.minecraftApi.PlayerAnimationFactory;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

/**
 * 客户端初始化：按键注册、动画层工厂、事件总线、Cloth Config 桥接。
 */
public final class ClientSetup {

    /** 爬行/起身动画层 ID（优先级 90，低于 TaCZ 的 93-96） */
    public static final ResourceLocation LAYER_ID = ResourceLocation.fromNamespaceAndPath(ProneAndSlideMod.MODID, "movement");

    /** 滑铲动画层 ID（优先级 100，高于 TaCZ 的 93-96，保证滑铲姿态不被枪械动画覆盖） */
    public static final ResourceLocation SLIDE_LAYER_ID = ResourceLocation.fromNamespaceAndPath(ProneAndSlideMod.MODID, "slide");

    private ClientSetup() {
    }

    public static void init(FMLClientSetupEvent event, FMLJavaModLoadingContext context) {
        // 客户端专用动作实现：公共逻辑经 ClientSideActions 桥接调用（服务端不加载实现类）
        ClientSideActions.install(ClientSideActionsImpl.INSTANCE);

        // 游戏总线事件
        MinecraftForge.EVENT_BUS.register(ClientInputHandler.class);
        MinecraftForge.EVENT_BUS.register(AnimationController.class);
        MinecraftForge.EVENT_BUS.register(UiKeyHandler.class);
        MinecraftForge.EVENT_BUS.register(DebugHudHandler.class);
        // 视角晃动封顶：tick 首兜底还原、tick 尾结算、帧尾兜底还原
        MinecraftForge.EVENT_BUS.register(ViewBobController.class);
        // TODO 临时排查命令 /pas_state，定位完 TaCZ 爬行眼高与"起不来身"的归属后删除
        MinecraftForge.EVENT_BUS.register(StateDebugCommand.class);
        // PASPROBE TEMP：自测探针（诊断完成后随探针一并删除）
        MinecraftForge.EVENT_BUS.register(SelfTestProbe.class);

        // playerAnimator 动画层工厂（对所有客户端玩家生效）
        PlayerAnimationFactory.ANIMATION_DATA_FACTORY.registerFactory(LAYER_ID, 90, ClientSetup::createLayer);
        PlayerAnimationFactory.ANIMATION_DATA_FACTORY.registerFactory(SLIDE_LAYER_ID, 100, ClientSetup::createSlideLayer);

        // Cloth Config 可选集成
        if (ModList.get().isLoaded("cloth_config")) {
            try {
                Class.forName("com.proneandslide.client.cloth.ClothConfigBridge", true,
                        ClientSetup.class.getClassLoader());
                com.proneandslide.client.cloth.ClothConfigBridge.register(context);
            } catch (Throwable t) {
                ProneAndSlideMod.LOGGER.warn("Cloth Config integration failed, fallback to file-only config", t);
            }
        }
    }

    private static IAnimation createLayer(AbstractClientPlayer player) {
        ModifierLayer<IAnimation> layer = new ModifierLayer<>();
        SpeedModifier speedModifier = new SpeedModifier(1.0F);
        layer.addModifierBefore(speedModifier);
        AnimationController.SPEED_MODIFIERS.put(player, speedModifier);
        return layer;
    }

    /** 滑铲专用高优先级层，无需速度修饰器 */
    private static IAnimation createSlideLayer(AbstractClientPlayer player) {
        return new ModifierLayer<>();
    }

    /**
     * 按键注册（mod 总线，自动静态注册）。
     */
    @net.minecraftforge.fml.common.Mod.EventBusSubscriber(
            modid = ProneAndSlideMod.MODID, value = Dist.CLIENT,
            bus = net.minecraftforge.fml.common.Mod.EventBusSubscriber.Bus.MOD)
    public static final class KeyRegistration {
        @SubscribeEvent
        public static void onRegisterKeys(RegisterKeyMappingsEvent event) {
            event.register(KeyBindings.PRONE);
            event.register(KeyBindings.SETTINGS);
            event.register(KeyBindings.DEBUG_HUD);
        }
    }

    /**
     * 运动示数器注册（mod 总线）：Forge 1.20.1 已无 RenderGameOverlayEvent，
     * 自定义 HUD 只能作为 IGuiOverlay 插进原版 HUD 队列，这里排在准星之上。
     */
    @net.minecraftforge.fml.common.Mod.EventBusSubscriber(
            modid = ProneAndSlideMod.MODID, value = Dist.CLIENT,
            bus = net.minecraftforge.fml.common.Mod.EventBusSubscriber.Bus.MOD)
    public static final class HudRegistration {
        @SubscribeEvent
        public static void onRegisterOverlays(net.minecraftforge.client.event.RegisterGuiOverlaysEvent event) {
            event.registerAbove(net.minecraftforge.client.gui.overlay.VanillaGuiOverlay.CROSSHAIR.id(),
                    "motion_readout", DebugHudHandler::render);
            // 注册即留痕：示数器默认是关的，出问题时这条日志能一眼区分"没注册"与"没按键"
            ProneAndSlideMod.LOGGER.info("[PAS readout] motion overlay registered, 默认键 F6（可在控制设置改绑）");
        }
    }
}
