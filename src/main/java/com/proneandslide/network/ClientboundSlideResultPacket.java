package com.proneandslide.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/**
 * 服务端 -> 客户端：滑铲请求验证结果。
 * 验证失败时客户端取消本地预测。
 * 客户端逻辑隔离在 {@link com.proneandslide.client.ClientPacketHandlers}，
 * 避免本类在专用服务器上加载客户端类。
 */
public class ClientboundSlideResultPacket {

    private final boolean accepted;

    public ClientboundSlideResultPacket(boolean accepted) {
        this.accepted = accepted;
    }

    public boolean accepted() {
        return accepted;
    }

    public static void encode(ClientboundSlideResultPacket msg, FriendlyByteBuf buf) {
        buf.writeBoolean(msg.accepted);
    }

    public static ClientboundSlideResultPacket decode(FriendlyByteBuf buf) {
        return new ClientboundSlideResultPacket(buf.readBoolean());
    }

    public static void handle(ClientboundSlideResultPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> com.proneandslide.client.ClientPacketHandlers.handleSlideResult(msg));
        ctx.get().setPacketHandled(true);
    }
}
