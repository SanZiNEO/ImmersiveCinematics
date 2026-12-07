package com.immersivecinematics.immersive_cinematics.util;

/**
 * 编辑器播放头时钟：编辑器播放实例的独立时钟，秒数 double 累加，与游戏共享虚拟时钟互不影响。
 *
 * seek 直接写读数（拖播放头 / 停止归零）；推进 = 按真实时间累加；冻结 = 暂停或退出编辑器播放通道时
 * 停住并清基准（下次推进不补算冻结期间的真实时间）。
 */
public final class PreviewClock implements Clock {

    private double seconds = 0;

    /** 上一推进帧的真实纳秒；0 = 无基准（本帧只起算基准，不累加） */
    private long lastNanos = 0;

    /**
     * 帧内推进一次。
     *
     * @param frozen {@code true} = 冻结（不累加并清基准）
     * @param nowNanos 本帧真实纳秒
     */
    public void advance(boolean frozen, long nowNanos) {
        if (frozen) {
            freeze();
            return;
        }
        if (lastNanos != 0) {
            seconds += (double) (nowNanos - lastNanos) / 1_000_000_000.0;
        }
        lastNanos = nowNanos;
    }

    /**
     * 按缩放速率单调推进一次（WebUI v2 有界速率校准用）。
     *
     * <p>只累加正的真实帧间隔；速率负值按 0 处理，读数因此不会回退。速率由调用方按权威样本
     * 有界修正（&gt; 1 追赶、&lt; 1 放慢），本方法自身不做跳转或倒带。</p>
     *
     * @param nowNanos 本帧真实纳秒
     * @param rate 本帧播放速率（1 = 正常；必须有限，负值按 0）
     */
    public void advanceScaled(long nowNanos, double rate) {
        if (lastNanos != 0) {
            double deltaSeconds = (double) (nowNanos - lastNanos) / 1_000_000_000.0;
            if (deltaSeconds > 0.0) {
                double scale = Double.isFinite(rate) ? Math.max(0.0, rate) : 0.0;
                seconds += deltaSeconds * scale;
            }
        }
        lastNanos = nowNanos;
    }

    /** 冻结并清基准：读数不变，下次推进从当前时刻起算。 */
    public void freeze() {
        lastNanos = 0;
    }

    /** 定位播放头（秒）：直接写读数。 */
    public void seek(double seconds) {
        this.seconds = seconds;
    }

    @Override
    public double seconds() {
        return seconds;
    }
}
