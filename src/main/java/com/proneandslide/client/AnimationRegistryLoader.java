package com.proneandslide.client;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 动画清单加载：读取任意命名空间下的
 * assets/&lt;namespace&gt;/proneandslide/animation_registry.json
 * 并合并，供配置界面下拉选择。资源包可通过该清单注册可选择的动画。
 *
 * 清单格式：
 * <pre>
 * { "slide": ["mymod:cool_slide"], "prone": ["mymod:crawl_variant"] }
 * </pre>
 */
public final class AnimationRegistryLoader {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new Gson();

    private AnimationRegistryLoader() {
    }

    public static List<ResourceLocation> loadSlideAnimations() {
        return load("slide");
    }

    public static List<ResourceLocation> loadProneAnimations() {
        return load("prone");
    }

    private static List<ResourceLocation> load(String key) {
        Set<ResourceLocation> result = new LinkedHashSet<>();
        ResourceManager manager = Minecraft.getInstance().getResourceManager();
        Map<ResourceLocation, Resource> resources = manager.listResources(
                "proneandslide",
                location -> location.getPath().endsWith("animation_registry.json")
        );
        for (Map.Entry<ResourceLocation, Resource> entry : resources.entrySet()) {
            try (var reader = entry.getValue().openAsReader()) {
                JsonElement element = JsonParser.parseReader(reader);
                if (!element.isJsonObject()) {
                    continue;
                }
                JsonObject object = element.getAsJsonObject();
                if (object.has(key) && object.get(key).isJsonArray()) {
                    JsonArray array = object.getAsJsonArray(key);
                    for (JsonElement item : array) {
                        String id = GSON.fromJson(item, String.class);
                        ResourceLocation location = ResourceLocation.tryParse(id);
                        if (location != null) {
                            result.add(location);
                        }
                    }
                }
            } catch (Exception e) {
                LOGGER.warn("[ProneAndSlide] 无法解析动画清单 {}: {}", entry.getKey(), e.getMessage());
            }
        }
        return new ArrayList<>(result);
    }
}