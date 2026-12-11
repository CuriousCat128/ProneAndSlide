package com.proneandslide.client;

import com.proneandslide.ProneAndSlideMod;
import com.proneandslide.client.cloth.ClothConfigBridge;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraftforge.fml.ModList;

/**
 * 设置界面入口：装了 Cloth Config 就开图形界面，没装就弹说明框。
 *
 * <p>本模组对 {@code cloth_config} 是 {@code mandatory=false} 的可选依赖，所以 Cloth 不在场时
 * 任何引用 cloth 类型的类都不应被加载。这里对 {@link ClothConfigBridge} 的调用只发生在判定通过
 * 之后（常量池符号在首次执行该调用点时才解析），并且整段套 {@code catch (Throwable)}：
 * Cloth 版本不匹配也只会退回说明框，不会因为一个按键炸掉客户端。</p>
 */
public final class ConfigScreenGate {

    private ConfigScreenGate() {
    }

    public static void open(Minecraft mc) {
        if (!ModList.get().isLoaded("cloth_config")) {
            mc.setScreen(new SettingsUnavailableScreen());
            return;
        }
        try {
            mc.setScreen(ClothConfigBridge.createScreen(mc.screen));
        } catch (Throwable t) {
            ProneAndSlideMod.LOGGER.error("打开配置界面失败", t);
            mc.setScreen(new SettingsUnavailableScreen());
        }
    }

    /**
     * 缺依赖时的说明框：只讲清要装什么、以及没有它还能怎么改（TOML 文件照常生效）。
     * 不做下载、不跳转外链。
     */
    private static final class SettingsUnavailableScreen extends Screen {

        private SettingsUnavailableScreen() {
            super(Component.translatable("proneandslide.screen.settings_unavailable"));
        }

        @Override
        protected void init() {
            this.addRenderableWidget(Button.builder(Component.translatable("gui.done"),
                            button -> this.onClose())
                    .bounds(this.width / 2 - 100, this.height / 2 + 50, 200, 20)
                    .build());
        }

        @Override
        public void render(net.minecraft.client.gui.GuiGraphics graphics, int mouseX, int mouseY,
                           float partialTick) {
            super.render(graphics, mouseX, mouseY, partialTick);
            int cx = this.width / 2;
            graphics.drawCenteredString(this.font, this.title, cx, this.height / 2 - 40, 0xFFFFFF);
            graphics.drawCenteredString(this.font,
                    Component.translatable("proneandslide.screen.settings_unavailable.body").getString(),
                    cx, this.height / 2 - 18, 0xE0E0E0);
            graphics.drawCenteredString(this.font,
                    Component.translatable("proneandslide.screen.settings_unavailable.file").getString(),
                    cx, this.height / 2 + 6, 0xA0A0A0);
        }
    }
}
