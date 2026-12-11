package com.proneandslide.network;

import com.proneandslide.movement.ProneManager;
import com.proneandslide.movement.SlideManager;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/**
 * 客户端 -> 服务端的动作请求。服务端为权威，所有条件在服务端重新验证。
 */
public class ServerboundActionPacket {

    public static final byte START_SLIDE = 0;
    public static final byte STOP_SLIDE = 1;
    public static final byte SET_PRONE = 2;
    public static final byte DIVE = 3;

    private final byte action;
    private final boolean flag;

    public ServerboundActionPacket(byte action, boolean flag) {
        this.action = action;
        this.flag = flag;
    }

    public ServerboundActionPacket(byte action) {
        this(action, false);
    }

    public static void encode(ServerboundActionPacket msg, FriendlyByteBuf buf) {
        buf.writeByte(msg.action);
        buf.writeBoolean(msg.flag);
    }

    public static ServerboundActionPacket decode(FriendlyByteBuf buf) {
        return new ServerboundActionPacket(buf.readByte(), buf.readBoolean());
    }

    public static void handle(ServerboundActionPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            // PASPROBE TEMP：服务端动作与结果日志（诊断完成后删除）
            com.proneandslide.IPronePlayer pp = (com.proneandslide.IPronePlayer) player;
            com.proneandslide.SlideData d = pp.pas$slideData();
            com.proneandslide.ProneAndSlideMod.LOGGER.info("[PASPROBE-S] recv action={} flag={} player={} pre[slidingBit={} proneBit={} dataSliding={} ticks={} trans={} sprint={} ground={} water={} cd={}]",
                    msg.action, msg.flag, player.getScoreboardName(),
                    pp.pas$isSliding(), pp.pas$isProne(), d.sliding, d.ticks, d.proneTransition,
                    player.isSprinting(), player.onGround(), player.isInWater(), d.cooldown);
            switch (msg.action) {
                case START_SLIDE -> SlideManager.tryStart(player, true);
                case STOP_SLIDE -> {
                    if (player.level().isClientSide) return;
                    if (((com.proneandslide.IPronePlayer) player).pas$isSliding()) {
                        SlideManager.end(player, false);
                    }
                }
                case SET_PRONE -> ProneManager.setProne(player, msg.flag);
                case DIVE -> ProneManager.startDive(player);
            }
            com.proneandslide.ProneAndSlideMod.LOGGER.info("[PASPROBE-S] done action={} player={} post[slidingBit={} proneBit={} dataSliding={} ticks={} trans={} sprint={} pose={}]",
                    msg.action, player.getScoreboardName(),
                    pp.pas$isSliding(), pp.pas$isProne(), d.sliding, d.ticks, d.proneTransition,
                    player.isSprinting(), player.getPose());
        });
        ctx.get().setPacketHandled(true);
    }
}
