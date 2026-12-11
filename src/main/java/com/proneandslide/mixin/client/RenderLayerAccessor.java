package com.proneandslide.mixin.client;

import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * 通过 @Invoker 访问父类 RenderLayer 的 getParentModel()。
 *
 * getParentModel() 声明在 RenderLayer（鞘翅层、披风层的父类）中，@Shadow 无法绑定
 * 继承自父类的方法，必须用 @Invoker 接口来访问。
 */
@Mixin(RenderLayer.class)
public interface RenderLayerAccessor<T extends Entity, M extends EntityModel<T>> {

    @Invoker("getParentModel")
    M pas$getParentModel();
}