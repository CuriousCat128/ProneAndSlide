package com.proneandslide;

import net.minecraft.world.phys.Vec3;

/**
 * 每个玩家的滑铲运行时数据。客户端用于本地预测，服务端为权威模拟。
 */
public class SlideData {

    /** 是否处于本地模拟中的滑铲 */
    public boolean sliding;

    /** 已滑铲的 tick 数 */
    public int ticks;

    /** 滑铲方向（水平单位向量） */
    public Vec3 dir = new Vec3(0, 0, 1);

    /** 当前滑铲速度（blocks/tick） */
    public double speed;

    /** 冷却剩余 tick */
    public int cooldown;

    /** 跳跃窗口剩余 tick（滑铲结束后可继承速度） */
    public int jumpWindow;

    /** 滑铲末端水平速度（供跳跃继承） */
    public Vec3 jumpVec = Vec3.ZERO;

    /** 本 tick 是否发生了镜面反射（反射 tick 不衰减） */
    public boolean reflected;

    /** 客户端渲染用：身体平滑跟随头部时的上一帧平滑角度（度） */
    public float smoothedBody;

    /**
     * 趴下/起身的眼高过渡剩余 ticks（过渡即眼高变化本身，无特殊速度/输入锁）：
     * <ul>
     *   <li>{@code > 0}：入场（趴下）剩余——prone 位已置，眼高正按 INOUTSINE 曲线
     *       收敛到趴下眼高，共 {@link com.proneandslide.movement.ProneManager#PRONE_EYE_TRANSITION_TICKS} ticks</li>
     *   <li>{@code < 0}：离场（起身）剩余——prone 位已翻转，眼高以同曲线同时长回升
     *       到站立眼高（与入场轨迹互为倒放）</li>
     *   <li>{@code = -1}：起身意图——头顶受阻，保持趴下等待让位（让位后转离场）</li>
     *   <li>{@code 0}：无过渡</li>
     * </ul>
     * 双端各自维护（与 ticks/cooldown 同类运行时数据，渲染走已同步的 prone 位）。
     */
    public int proneTransition;

    /**
     * 飞扑落地后摇剩余 ticks（#2）：&gt;0 期间禁止起身（只能趴着）。
     * 仅在着地时递减（滞空保持满值），双端各自维护，服务端为权威。
     */
    public int diveRecovery;
}
