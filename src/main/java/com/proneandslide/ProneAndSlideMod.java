package com.proneandslide;

import com.proneandslide.config.ModConfigs;
import com.proneandslide.movement.ClientSideActions;
import com.proneandslide.movement.ProneManager;
import com.proneandslide.movement.SlideManager;
import com.proneandslide.network.ModNetwork;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.loading.FMLEnvironment;

@Mod(ProneAndSlideMod.MODID)
public class ProneAndSlideMod {

    public static final String MODID = "proneandslide";
    public static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();

    private final FMLJavaModLoadingContext loadingContext;

    public ProneAndSlideMod(FMLJavaModLoadingContext context) {
        this.loadingContext = context;
        ModConfigs.register(context);
        IEventBus modEventBus = context.getModEventBus();
        modEventBus.addListener(this::commonSetup);
        if (FMLEnvironment.dist == Dist.CLIENT) {
            modEventBus.addListener(this::clientSetup);
        }
        MinecraftForge.EVENT_BUS.register(this);
    }

    private void commonSetup(FMLCommonSetupEvent event) {
        event.enqueueWork(ModNetwork::register);
    }

    private void clientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> com.proneandslide.client.ClientSetup.init(event, loadingContext));
    }

    /**
     * 双端玩家 tick：服务端为权威模拟，客户端对本地玩家做预测。
     */
    @SubscribeEvent
    public void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Player player = event.player;
        if (player.level().isClientSide && !ClientSideActions.isLocalPlayer(player)) {
            return;
        }
        SlideManager.tick(player);
        ProneManager.tick(player);
    }
}
