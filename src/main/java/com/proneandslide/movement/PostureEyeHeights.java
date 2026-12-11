package com.proneandslide.movement;

/**
 * 趴下/滑铲的固定眼睛高度（格）。
 *
 * <p><b>双端唯一来源</b>：客户端相机 mixin 与服务端逻辑共用这两个值。眼高不只是"相机在
 * 哪"，还经 {@code Entity#getEyePosition()} 参与服务端判定——TaCZ 的枪托近战以其建锥体、
 * 爆头判定用 {@code [eye-0.25, eye+0.25]} 划带。两端各写一份就会让弹道/近战原点与准星
 * 错位、趴着被击中时全身落进爆头带。</p>
 *
 * <p>放在 common 包而非任一侧的 mixin：两个 mixin 分属 common/client 注册表，谁都不能
 * 引用另一个，否则专用服务端加载不到 {@code net.minecraft.client.*}。</p>
 */
public final class PostureEyeHeights {

    /** 滑铲眼高 */
    public static final float SLIDE = 0.8F;

    /** 爬行（趴下）眼高：原版 SWIMMING 仅 0.4，视角偏低 */
    public static final float PRONE = 0.5F;

    private PostureEyeHeights() {
    }
}
