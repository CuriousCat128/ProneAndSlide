package com.proneandslide.movement;

import net.minecraft.world.entity.player.Player;

/**
 * 客户端专用动作的桥接点。
 *
 * <p>专用服务端不得加载任何 {@code net.minecraft.client.*} 类：Forge 的 RuntimeDistCleaner
 * 会在类加载/校验阶段直接抛错（运行时 isClientSide 守卫拦不住——校验器为检查方法描述符与
 * 栈帧中的类型会主动加载相关类）。故公共逻辑（SlideManager/ProneManager/游戏总线事件）里
 * 一切需要客户端类（按键、Minecraft 单例、LocalPlayer 判断）的分支都收敛到本接口之后，
 * 由客户端启动时 {@link #install(Impl) 安装实现}；服务端未安装，调用退化为 false / 空操作。</p>
 */
public final class ClientSideActions {

    /** 客户端实现（只在客户端类中被引用与加载） */
    public interface Impl {

        /** 是否为本地玩家（客户端侧过滤远程玩家用） */
        boolean isLocalPlayer(Player player);

        /** 本地玩家的疾跑键是否按下（爬行疾跑起身判定；非本地玩家恒为 false） */
        boolean isLocalSprintKeyDown(Player player);

        /** 滑铲中按下跳跃键：执行滑铲跳。返回 true 表示已起跳（滑铲已结束） */
        boolean handleSlideJump(Player player);

        /** 清除潜行切换态，让玩家回到站立（仅对本地玩家生效） */
        void clearCrouchState(Player player);
    }

    private static volatile Impl impl;

    /** 客户端启动时安装（见 ClientSetup）；服务端不调用。 */
    public static void install(Impl implementation) {
        impl = implementation;
    }

    public static boolean isLocalPlayer(Player player) {
        Impl i = impl;
        return i != null && i.isLocalPlayer(player);
    }

    public static boolean isLocalSprintKeyDown(Player player) {
        Impl i = impl;
        return i != null && i.isLocalSprintKeyDown(player);
    }

    public static boolean handleSlideJump(Player player) {
        Impl i = impl;
        return i != null && i.handleSlideJump(player);
    }

    public static void clearCrouchState(Player player) {
        Impl i = impl;
        if (i != null) {
            i.clearCrouchState(player);
        }
    }

    private ClientSideActions() {
    }
}
