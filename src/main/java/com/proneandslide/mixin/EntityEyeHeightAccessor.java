package com.proneandslide.mixin;

import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 访问器：写入 Entity.eyeHeight 私有字段。
 * 起身过渡时相机/眼睛高度逐帧平滑抬升，需在姿态释放后把平滑值写回该字段
 * （仅姿态切换会经 refreshDimensions 重算一次，之后相机读取此字段）。
 */
@Mixin(Entity.class)
public interface EntityEyeHeightAccessor {

    @Accessor("eyeHeight")
    void pas$setEyeHeight(float value);
}