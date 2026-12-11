package com.proneandslide;

/**
 * 由 Mixin 注入到 Player 的状态接口。
 * 状态位通过 SynchedData 同步（服务端权威），运行时数据双端各自维护。
 */
public interface IPronePlayer {

    /** 玩家正在滑铲（同步到所有端） */
    boolean pas$isSliding();

    /** 玩家正在爬行（同步到所有端） */
    boolean pas$isProne();

    void pas$setSliding(boolean sliding);

    void pas$setProne(boolean prone);

    /** 滑铲运行时数据（速度、方向、窗口等，不同步） */
    SlideData pas$slideData();
}
