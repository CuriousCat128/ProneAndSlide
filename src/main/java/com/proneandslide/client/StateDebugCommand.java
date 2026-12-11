package com.proneandslide.client;

import com.mojang.brigadier.context.CommandContext;
import com.proneandslide.IPronePlayer;
import com.proneandslide.SlideData;
import com.proneandslide.compat.TaCZCompat;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * TEMPORARY 排查用命令 {@code /pas_state}：一次性打印两套趴下系统的真实状态，
 * 用于区分"本模组趴下的同步标志"与"TaCZ 爬行的自身状态"，并看清眼高字段当前值。
 * 定位结束后整个类连同 ClientSetup 里的注册一并删除。
 */
public final class StateDebugCommand {

    private StateDebugCommand() {
    }

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(net.minecraft.commands.Commands.literal("pas_state")
                .executes(StateDebugCommand::dump));
    }

    private static int dump(CommandContext<CommandSourceStack> ctx) {
        // 命令源在单人里拿到的是集成服的 ServerPlayer，客户端字段必须显式取
        // Minecraft.player，否则 animState/taczCrawl 恒为 n/a/false（假数据）。
        dumpOne(ctx, "client", Minecraft.getInstance().player);
        dumpOne(ctx, "server", ctx.getSource().getPlayer());
        return 1;
    }

    private static void dumpOne(CommandContext<CommandSourceStack> ctx, String side, Player player) {
        if (player == null) {
            ctx.getSource().sendSuccess(() -> Component.literal("[P&S][" + side + "] null")
                    .withStyle(ChatFormatting.GRAY), false);
            return;
        }
        IPronePlayer prone = (IPronePlayer) player;
        SlideData data = prone.pas$slideData();
        boolean taczCrawl = player instanceof LocalPlayer lp && TaCZCompat.isTaCZCrawling(lp);

        // eyeField 是 Entity.eyeHeight 字段本身：相机（Camera.tick）与 TaCZ 的
        // 近战/爆头判定读的都是它，所以最能说明"眼高到底被谁写了"。
        // u/camShift 是轨迹采样点：u=姿态量，camShift=本帧真实前移量。趴下与起身
        // 若走同一条曲线，同一 u 下的 camShift 必须相同。
        String posture = "";
        if (player instanceof LocalPlayer lp) {
            posture = String.format(" u=%.3f camShift=%.3f",
                    AnimationController.proneAmount(lp),
                    CameraOffsetHandler.lastAppliedOffset());
        }
        String line = String.format(
                "pose=%s eyeField=%.3f%s flags{prone=%b sliding=%b} animState=%s "
                        + "proneTrans=%d diveRecovery=%d crouch=%b onGround=%b taczCrawl=%b",
                player.getPose(), player.getEyeHeight(), posture,
                prone.pas$isProne(), prone.pas$isSliding(),
                player instanceof AbstractClientPlayer acp
                        ? AnimationController.postureStateName(acp) : "n/a",
                data.proneTransition, data.diveRecovery,
                player.isCrouching(), player.onGround(), taczCrawl);

        ctx.getSource().sendSuccess(() -> Component.literal("[P&S][" + side + "] " + line)
                .withStyle(ChatFormatting.YELLOW), false);
    }
}
