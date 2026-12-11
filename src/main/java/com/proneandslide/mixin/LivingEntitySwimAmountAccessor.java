package com.proneandslide.mixin;

import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 访问器：写入 LivingEntity.swimAmount / swimAmountO 私有字段。
 * 滑铲/爬行起身淡出期间直接将两字段归零，确保掩码撤除帧 HumanoidModel.setupAnim
 * 读到的游泳姿态值为 0，彻底消除残留非 0 值导致的起身瞬移抽动（不依赖自然衰减）。
 */
@Mixin(LivingEntity.class)
public interface LivingEntitySwimAmountAccessor {

    @Accessor("swimAmount")
    void pas$setSwimAmount(float value);

    @Accessor("swimAmountO")
    void pas$setSwimAmountO(float value);
}