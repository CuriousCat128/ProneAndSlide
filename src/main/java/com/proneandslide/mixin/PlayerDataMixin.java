package com.proneandslide.mixin;

import com.proneandslide.IPronePlayer;
import com.proneandslide.SlideData;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 向 Player 注入同步状态（位标志）与滑铲运行时数据。
 * 状态由服务端写入，通过 SynchedEntityData 自动广播给所有跟踪者。
 */
@Mixin(Player.class)
public abstract class PlayerDataMixin implements IPronePlayer {

    @Unique
    private static final EntityDataAccessor<Byte> pas$ACTIONS =
            SynchedEntityData.defineId(Player.class, EntityDataSerializers.BYTE);

    @Unique
    private static final byte pas$SLIDING_BIT = 1;
    @Unique
    private static final byte pas$PRONE_BIT = 2;

    @Unique
    private final SlideData pas$slideData = new SlideData();

    /**
     * 必须在 {@code defineSynchedData} 里定义，而不是 {@code <init>} 的 RETURN。
     *
     * <p>{@code Entity.<init>} 在构造函数远未返回时就经 Forge 的尺寸事件调用
     * {@code getEyeHeight(Pose, EntityDimensions)} → {@code Player.getStandingEyeHeight}
     * （Entity.java:257-261），而我们的眼高注入会读这个键。挂在 {@code <init>} RETURN 上
     * 就等于"先被读、后定义"：{@code SynchedEntityData.getItem} 返回 null → 进服/重生时
     * 构造 LocalPlayer 直接刷 NPE（客户端任务异常级联到渲染，最终崩在 GameRenderer）。</p>
     */
    @Inject(method = "defineSynchedData", at = @At("RETURN"))
    private void pas$defineData(CallbackInfo ci) {
        ((Player) (Object) this).getEntityData().define(pas$ACTIONS, (byte) 0);
    }

    @Override
    public boolean pas$isSliding() {
        return (((Player) (Object) this).getEntityData().get(pas$ACTIONS) & pas$SLIDING_BIT) != 0;
    }

    @Override
    public boolean pas$isProne() {
        return (((Player) (Object) this).getEntityData().get(pas$ACTIONS) & pas$PRONE_BIT) != 0;
    }

    @Override
    public void pas$setSliding(boolean sliding) {
        byte value = ((Player) (Object) this).getEntityData().get(pas$ACTIONS);
        byte updated = sliding ? (byte) (value | pas$SLIDING_BIT) : (byte) (value & ~pas$SLIDING_BIT);
        ((Player) (Object) this).getEntityData().set(pas$ACTIONS, updated);
    }

    @Override
    public void pas$setProne(boolean prone) {
        byte value = ((Player) (Object) this).getEntityData().get(pas$ACTIONS);
        byte updated = prone ? (byte) (value | pas$PRONE_BIT) : (byte) (value & ~pas$PRONE_BIT);
        ((Player) (Object) this).getEntityData().set(pas$ACTIONS, updated);
    }

    @Override
    public SlideData pas$slideData() {
        return pas$slideData;
    }
}
