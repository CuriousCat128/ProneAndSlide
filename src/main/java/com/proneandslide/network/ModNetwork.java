package com.proneandslide.network;

import com.proneandslide.ProneAndSlideMod;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

/**
 * 网络通道。客户端仅发送动作请求，服务端验证后回发结果，
 * 权威状态一律通过 SynchedData 广播。
 */
public final class ModNetwork {

    private static final String PROTOCOL = "1";

    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            ResourceLocation.fromNamespaceAndPath(ProneAndSlideMod.MODID, "main"),
            () -> PROTOCOL,
            PROTOCOL::equals,
            PROTOCOL::equals
    );

    public static void register() {
        int id = 0;
        CHANNEL.registerMessage(id++, ServerboundActionPacket.class,
                ServerboundActionPacket::encode, ServerboundActionPacket::decode,
                ServerboundActionPacket::handle);
        CHANNEL.registerMessage(id++, ClientboundSlideResultPacket.class,
                ClientboundSlideResultPacket::encode, ClientboundSlideResultPacket::decode,
                ClientboundSlideResultPacket::handle);
    }

    private ModNetwork() {
    }
}
