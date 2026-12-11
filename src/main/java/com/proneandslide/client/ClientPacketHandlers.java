package com.proneandslide.client;

import com.proneandslide.movement.SlideManager;
import com.proneandslide.network.ClientboundSlideResultPacket;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

/**
 * 客户端数据包处理。独立成类避免网络包类在专用服务器上加载客户端类。
 */
public final class ClientPacketHandlers {

    private ClientPacketHandlers() {
    }

    public static void handleSlideResult(ClientboundSlideResultPacket msg) {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) {
            return;
        }
        if (!msg.accepted()) {
            SlideManager.cancelLocal(player);
        }
    }
}
