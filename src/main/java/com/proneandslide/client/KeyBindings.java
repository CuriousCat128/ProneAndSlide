package com.proneandslide.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import org.lwjgl.glfw.GLFW;

/**
 * 客户端按键绑定。
 */
public final class KeyBindings {

    public static final KeyMapping PRONE = new KeyMapping(
            "key.proneandslide.prone",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_LEFT_CONTROL,
            "key.categories.proneandslide"
    );

    /**
     * 打开本模组的设置界面。默认 P，按下时要求按住 Alt（即 Alt+P）——
     * 原版 KeyMapping 不带修饰键，修饰判断在 {@link UiKeyHandler} 里做，
     * 因此控制设置里可以改的是这个"字母键"本身。
     * <p>修饰键用 Alt 而不是 Ctrl：趴下键默认就是左 Ctrl，按住 Ctrl 去开设置会连带触发
     * 一次趴下/起身。</p>
     */
    public static final KeyMapping SETTINGS = new KeyMapping(
            "key.proneandslide.settings",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_P,
            "key.categories.proneandslide"
    );

    /** 开关运动示数器 HUD（相机实测视高 / 弹跳偏移 / 分方向速度），默认 F6 */
    public static final KeyMapping DEBUG_HUD = new KeyMapping(
            "key.proneandslide.debug_hud",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_F6,
            "key.categories.proneandslide"
    );

    private KeyBindings() {
    }
}
