package com.proneandslide.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * 界面类按键：设置界面（默认 Alt+P）与运动示数器（默认 F6）。
 * 与 {@link ClientInputHandler} 分开，那边只管移动输入，这里只管开界面与开关。
 */
public final class UiKeyHandler {

    private UiKeyHandler() {
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) {
            return;
        }

        while (KeyBindings.DEBUG_HUD.consumeClick()) {
            DebugHudHandler.toggle();
        }

        // 点击一律先消费掉：原版在界面开着时也会累加 KeyMapping 的 clickCount，
        // 不排空的话聊天框里打的一个 p 会在关闭界面后把设置弹窗顶出来。
        boolean settingsClicked = false;
        while (KeyBindings.SETTINGS.consumeClick()) {
            settingsClicked = true;
        }
        if (settingsClicked && mc.screen == null) {
            if (Screen.hasAltDown()) {
                // 原版 KeyMapping 不带修饰键，所以 Alt 在这里判：改绑的始终是那个字母键，
                // 组合方式始终是"Alt + 所绑键"。不用 Ctrl 是因为趴下键默认就是左 Ctrl，
                // 同一次 Ctrl+P 会先被趴下键消费掉，开设置必带一次误趴下；Alt 没绑任何动作。
                ConfigScreenGate.open(mc);
            } else {
                // 只按了字母键不给 Alt 时给一句提示，否则这个键看起来像"没反应"
                mc.player.displayClientMessage(
                        Component.translatable("proneandslide.readout.needs_alt"), true);
            }
        }
    }
}
