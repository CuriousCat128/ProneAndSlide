package com.proneandslide.client.cloth;

import com.proneandslide.config.ModConfigs;
import com.proneandslide.config.ModConfigs.ProneMode;
import com.proneandslide.config.ModConfigs.SlideTriggerMode;
import me.shedaniel.clothconfig2.api.AbstractConfigListEntry;
import me.shedaniel.clothconfig2.api.ConfigBuilder;
import me.shedaniel.clothconfig2.api.ConfigCategory;
import me.shedaniel.clothconfig2.api.ConfigEntryBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

/**
 * Cloth Config 游戏内配置界面（可选依赖）。
 * 直接写入 ForgeConfigSpec 底层的 CommentedFileConfig 并保存。
 *
 * 安全策略：涉及玩法定平衡的服务端配置项（滑铲/匍匐速度/飞扑全向移动等）仅允许
 * 服务器管理员编辑；普通联网玩家无权修改，从而避免破坏多人服务器平衡。
 */
public final class ClothConfigBridge {

    private ClothConfigBridge() {
    }

    public static void register(FMLJavaModLoadingContext context) {
        context.registerExtensionPoint(ConfigScreenHandler.ConfigScreenFactory.class,
                () -> new ConfigScreenHandler.ConfigScreenFactory((minecraft, parent) -> build(parent)));
    }

    /** 供游戏内按键直接打开（mod 列表的"配置"按钮走 register 注册的工厂） */
    public static Screen createScreen(Screen parent) {
        return build(parent);
    }

    private static Screen build(Screen parent) {
        ConfigBuilder builder = ConfigBuilder.create()
                .setParentScreen(parent)
                .setTitle(Component.translatable("proneandslide.config.title"));
        ConfigEntryBuilder entry = builder.entryBuilder();

        // Forge 的 SERVER 类型配置只在服务端（单人整合服/专用服）加载：
        // 主菜单与多人客户端下 SERVER_SPEC 未加载，此时读取 .get() 在开发环境会抛
        // IllegalStateException、编辑后保存会因 childConfig==null 抛 NPE 导致崩溃。
        // 故仅在配置真正加载时才构建服务端分类（多人客户端本就不该改服务器平衡配置）。
        if (ModConfigs.SERVER_SPEC.isLoaded()) {
            buildServerEntries(builder, entry, canEditBalance());
        }
        buildClientEntries(builder, entry);

        builder.setSavingRunnable(() -> {
            if (ModConfigs.serverData != null) {
                ModConfigs.serverData.save();
            }
            if (ModConfigs.clientData != null) {
                ModConfigs.clientData.save();
            }
        });
        return builder.build();
    }

    // =====================================================================
    // 服务端（平衡）配置项 —— 仅管理员可编辑
    // =====================================================================

    private static void buildServerEntries(ConfigBuilder builder, ConfigEntryBuilder entry, boolean admin) {
        ConfigCategory slide = builder.getOrCreateCategory(trans("slide"));

        slide.addEntry(gate(entry.startBooleanToggle(trans("slide.enabled"),
                        ModConfigs.SERVER.slideEnabled.get())
                .setDefaultValue(true)
                .setSaveConsumer(v -> save(ModConfigs.SERVER_SPEC, ModConfigs.SERVER.slideEnabled, v))
                .build(), admin));

        slide.addEntry(gate(entry.startIntSlider(trans("slide.duration"),
                        ModConfigs.SERVER.slideDuration.get(), 5, 200)
                .setDefaultValue(22)
                .setTooltip(Component.translatable("proneandslide.config.slide.duration.tooltip"))
                .setSaveConsumer(v -> save(ModConfigs.SERVER_SPEC, ModConfigs.SERVER.slideDuration, v))
                .build(), admin));

        slide.addEntry(gate(entry.startDoubleField(trans("slide.initial_boost"),
                        ModConfigs.SERVER.slideInitialBoost.get())
                .setMin(0.0).setMax(32.0)
                .setDefaultValue(8.0)
                .setSaveConsumer(v -> save(ModConfigs.SERVER_SPEC, ModConfigs.SERVER.slideInitialBoost, v))
                .build(), admin));

        slide.addEntry(gate(entry.startDoubleField(trans("slide.min_speed"),
                        ModConfigs.SERVER.slideMinSpeed.get())
                .setMin(0.1).setMax(10.0)
                .setDefaultValue(1.4)
                .setSaveConsumer(v -> save(ModConfigs.SERVER_SPEC, ModConfigs.SERVER.slideMinSpeed, v))
                .build(), admin));

        slide.addEntry(gate(entry.startDoubleField(trans("slide.decay"),
                        ModConfigs.SERVER.slideDecay.get())
                .setMin(0.5).setMax(1.0)
                .setDefaultValue(0.94)
                .setSaveConsumer(v -> save(ModConfigs.SERVER_SPEC, ModConfigs.SERVER.slideDecay, v))
                .build(), admin));

        slide.addEntry(gate(entry.startDoubleField(trans("slide.jump_boost"),
                        ModConfigs.SERVER.slideJumpBoost.get())
                .setMin(0.0).setMax(2.0)
                .setDefaultValue(1.0)
                .setSaveConsumer(v -> save(ModConfigs.SERVER_SPEC, ModConfigs.SERVER.slideJumpBoost, v))
                .build(), admin));

        ConfigCategory prone = builder.getOrCreateCategory(trans("prone"));

        prone.addEntry(gate(entry.startBooleanToggle(trans("prone.enabled"),
                        ModConfigs.SERVER.proneEnabled.get())
                .setDefaultValue(true)
                .setSaveConsumer(v -> save(ModConfigs.SERVER_SPEC, ModConfigs.SERVER.proneEnabled, v))
                .build(), admin));

        prone.addEntry(gate(entry.startBooleanToggle(trans("prone.sprint_stand_up"),
                        ModConfigs.SERVER.proneSprintStandUp.get())
                .setDefaultValue(false)
                .setSaveConsumer(v -> save(ModConfigs.SERVER_SPEC, ModConfigs.SERVER.proneSprintStandUp, v))
                .build(), admin));

        ConfigCategory dive = builder.getOrCreateCategory(trans("dive"));

        dive.addEntry(gate(entry.startBooleanToggle(trans("dive.enabled"),
                        ModConfigs.SERVER.diveEnabled.get())
                .setDefaultValue(true)
                .setSaveConsumer(v -> save(ModConfigs.SERVER_SPEC, ModConfigs.SERVER.diveEnabled, v))
                .build(), admin));

        dive.addEntry(gate(entry.startDoubleField(trans("dive.boost"),
                        ModConfigs.SERVER.diveBoost.get())
                .setMin(0.0).setMax(4.0)
                .setDefaultValue(1.2)
                .setSaveConsumer(v -> save(ModConfigs.SERVER_SPEC, ModConfigs.SERVER.diveBoost, v))
                .build(), admin));

        dive.addEntry(gate(entry.startDoubleField(trans("dive.vertical"),
                        ModConfigs.SERVER.diveVertical.get())
                .setMin(0.0).setMax(2.0)
                .setDefaultValue(0.5)
                .setSaveConsumer(v -> save(ModConfigs.SERVER_SPEC, ModConfigs.SERVER.diveVertical, v))
                .build(), admin));

        dive.addEntry(gate(entry.startIntSlider(trans("dive.recovery_ticks"),
                        ModConfigs.SERVER.diveRecoveryTicks.get(), 0, 200)
                .setDefaultValue(10)
                .setTooltip(Component.translatable("proneandslide.config.dive.recovery_ticks.tooltip"))
                .setSaveConsumer(v -> save(ModConfigs.SERVER_SPEC, ModConfigs.SERVER.diveRecoveryTicks, v))
                .build(), admin));

        ConfigCategory omni = builder.getOrCreateCategory(trans("omni"));

        omni.addEntry(gate(entry.startBooleanToggle(trans("omni.enabled"),
                        ModConfigs.SERVER.omniEnabled.get())
                .setDefaultValue(true)
                .setSaveConsumer(v -> save(ModConfigs.SERVER_SPEC, ModConfigs.SERVER.omniEnabled, v))
                .build(), admin));
    }

    // =====================================================================
    // 客户端配置项 —— 所有用户可编辑
    // =====================================================================

    private static void buildClientEntries(ConfigBuilder builder, ConfigEntryBuilder entry) {
        ConfigCategory sound = builder.getOrCreateCategory(trans("sound"));

        sound.addEntry(entry.startBooleanToggle(trans("sound.slide_enabled"),
                        ModConfigs.CLIENT.slideSoundEnabled.get())
                .setDefaultValue(true)
                .setSaveConsumer(v -> save(ModConfigs.CLIENT_SPEC, ModConfigs.CLIENT.slideSoundEnabled, v))
                .build());

        sound.addEntry(entry.startDoubleField(trans("sound.slide_volume"),
                        ModConfigs.CLIENT.slideSoundVolume.get())
                .setMin(0.0).setMax(2.0)
                .setDefaultValue(0.5)
                .setSaveConsumer(v -> save(ModConfigs.CLIENT_SPEC, ModConfigs.CLIENT.slideSoundVolume, v))
                .build());

        sound.addEntry(entry.startDoubleField(trans("sound.slide_pitch"),
                        ModConfigs.CLIENT.slideSoundPitch.get())
                .setMin(0.1).setMax(2.0)
                .setDefaultValue(0.8)
                .setSaveConsumer(v -> save(ModConfigs.CLIENT_SPEC, ModConfigs.CLIENT.slideSoundPitch, v))
                .build());

        ConfigCategory control = builder.getOrCreateCategory(trans("control"));

        control.addEntry(entry.startEnumSelector(trans("control.prone_mode"), ProneMode.class,
                        ModConfigs.CLIENT.proneMode.get())
                .setDefaultValue(ProneMode.TOGGLE)
                .setSaveConsumer(v -> save(ModConfigs.CLIENT_SPEC, ModConfigs.CLIENT.proneMode, v))
                .build());

        control.addEntry(entry.startEnumSelector(trans("control.slide_mode"), SlideTriggerMode.class,
                        ModConfigs.CLIENT.slideMode.get())
                .setDefaultValue(SlideTriggerMode.TOGGLE)
                .setSaveConsumer(v -> save(ModConfigs.CLIENT_SPEC, ModConfigs.CLIENT.slideMode, v))
                .build());

        ConfigCategory camera = builder.getOrCreateCategory(trans("camera"));

        camera.addEntry(entry.startBooleanToggle(trans("camera.slide_view_bob"),
                        ModConfigs.CLIENT.slideViewBobEnabled.get())
                .setDefaultValue(true)
                .setSaveConsumer(v -> save(ModConfigs.CLIENT_SPEC, ModConfigs.CLIENT.slideViewBobEnabled, v))
                .build());

        camera.addEntry(entry.startDoubleField(trans("camera.slide_view_bob_amplitude"),
                        ModConfigs.CLIENT.slideViewBobAmplitude.get())
                .setMin(0.0).setMax(0.8)
                .setDefaultValue(0.2)
                .setTooltip(trans("camera.slide_view_bob_amplitude.tooltip"))
                .setSaveConsumer(v -> save(ModConfigs.CLIENT_SPEC, ModConfigs.CLIENT.slideViewBobAmplitude, v))
                .build());

        camera.addEntry(entry.startDoubleField(trans("camera.prone_offset"),
                        ModConfigs.CLIENT.proneCameraOffset.get())
                .setMin(0.0).setMax(2.0)
                .setDefaultValue(0.6)
                .setSaveConsumer(v -> save(ModConfigs.CLIENT_SPEC, ModConfigs.CLIENT.proneCameraOffset, v))
                .build());

        camera.addEntry(entry.startDoubleField(trans("camera.slide_roll"),
                        ModConfigs.CLIENT.slideRoll.get())
                .setMin(-30.0).setMax(30.0)
                .setDefaultValue(-1.75)
                .setSaveConsumer(v -> save(ModConfigs.CLIENT_SPEC, ModConfigs.CLIENT.slideRoll, v))
                .build());

        camera.addEntry(entry.startDoubleField(trans("camera.slide_pitch"),
                        ModConfigs.CLIENT.slidePitch.get())
                .setMin(-30.0).setMax(30.0)
                .setDefaultValue(-1.0)
                .setSaveConsumer(v -> save(ModConfigs.CLIENT_SPEC, ModConfigs.CLIENT.slidePitch, v))
                .build());

        camera.addEntry(entry.startBooleanToggle(trans("camera.view_bob_cap"),
                        ModConfigs.CLIENT.viewBobRateCap.get())
                .setDefaultValue(true)
                .setSaveConsumer(v -> save(ModConfigs.CLIENT_SPEC, ModConfigs.CLIENT.viewBobRateCap, v))
                .build());

        camera.addEntry(entry.startDoubleField(trans("camera.view_bob_cap_speed"),
                        ModConfigs.CLIENT.viewBobCapSpeed.get())
                .setMin(1.0).setMax(20.0)
                .setDefaultValue(6.5)
                .setTooltip(trans("camera.view_bob_cap_speed.tooltip"))
                .setSaveConsumer(v -> save(ModConfigs.CLIENT_SPEC, ModConfigs.CLIENT.viewBobCapSpeed, v))
                .build());

        camera.addEntry(entry.startDoubleField(trans("camera.view_bob_amplitude"),
                        ModConfigs.CLIENT.viewBobAmplitude.get())
                .setMin(0.0).setMax(2.0)
                .setDefaultValue(1.0)
                .setTooltip(trans("camera.view_bob_amplitude.tooltip"))
                .setSaveConsumer(v -> save(ModConfigs.CLIENT_SPEC, ModConfigs.CLIENT.viewBobAmplitude, v))
                .build());

        camera.addEntry(entry.startBooleanToggle(trans("camera.view_bob_cap_guns"),
                        ModConfigs.CLIENT.viewBobCapGuns.get())
                .setDefaultValue(true)
                .setTooltip(trans("camera.view_bob_cap_guns.tooltip"))
                .setSaveConsumer(v -> save(ModConfigs.CLIENT_SPEC, ModConfigs.CLIENT.viewBobCapGuns, v))
                .build());
    }

    // =====================================================================
    // 权限判断
    // =====================================================================

    /**
     * 当前玩家是否为服务器管理员，决定是否能编辑平衡相关（服务端）配置。
     * <p>单人/局域网主机：本地玩家即管理员。联网服务器：按服务器授予的权限等级（OP >= 2）判断。</p>
     */
    private static boolean canEditBalance() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            // 未进入世界（如主菜单打开配置）时默认允许；真正生效由服务器权威决定
            return true;
        }
        if (mc.getCurrentServer() == null) {
            // 单人或局域网主机
            return true;
        }
        return mc.player.hasPermissions(2);
    }

    /** 按权限禁能平衡配置项：非管理员无法修改。 */
    private static <E extends AbstractConfigListEntry<?>> E gate(E entry, boolean editable) {
        entry.setEditable(editable);
        return entry;
    }

    /**
     * 写入配置项的值并落盘。
     * <p>必须通过 ForgeConfigSpec.ConfigValue#set 写入，而非直接改底层 CommentedFileConfig：
     * set() 会同步更新 ForgeConfigSpec 内部缓存（cachedValue），避免 .get() 读到旧值，
     * 消除“界面能改、执行不生效、重启不保持”的缓存不一致问题。随后 spec.save() 写回文件。</p>
     */
    private static <T> void save(ForgeConfigSpec spec, ForgeConfigSpec.ConfigValue<T> entry, T value) {
        entry.set(value);
        spec.save();
    }

    private static Component trans(String key) {
        return Component.translatable("proneandslide.config." + key);
    }
}