package com.proneandslide.mixin.client;

import net.minecraft.client.KeyMapping;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 写访问 KeyMapping#isDown 私有字段。
 *
 * 滑动结束后需让玩家回到站立（而非停留在潜行切换态）。潜行键是 ToggleKeyMapping，
 * 其 setDown 在开启"切换潜行"时会翻转状态，直接调用 setDown(false) 反而可能把潜行再次打开；
 * 因此这里直接改写 isDown 字段，强行解除 ToggleKeyMapping 的切换态。
 */
@Mixin(KeyMapping.class)
public interface KeyMappingAccessor {

    @Accessor("isDown")
    void pas$setDownField(boolean value);

    // PASPROBE TEMP：探针模拟按键点击（诊断完成后随探针一并删除）
    @Accessor("clickCount")
    int pas$getClickCount();

    @Accessor("clickCount")
    void pas$setClickCount(int value);
}