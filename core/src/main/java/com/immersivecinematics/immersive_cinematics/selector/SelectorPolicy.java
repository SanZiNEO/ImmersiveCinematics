package com.immersivecinematics.immersive_cinematics.selector;

/**
 * 选择器策略（调用点级）：扫描与切换两个指标相互独立——扫描决定重扫候选的频率，切换决定扫到新目标后
 * 是否真的换过去。
 *
 * 时间单位一律秒。缺省：扫描 1 秒、允许存活期切换、切换间隔 = 扫描间隔、无平滑（立即切换）；扫描间隔
 * 下限 0.05 秒，切换间隔与平滑不为负。字段定义与回落链见 {@code TrackSchemas.camera()}。
 *
 * @param scanSeconds      扫描间隔：多久重新扫一遍候选（影响准确性）
 * @param switchWhileAlive 目标存活时是否允许切换
 * @param switchSeconds    切换间隔：扫到不同目标后至少等这么久才真的换过去
 * @param switchSmooth     切换过渡时长（影响稳定性）；{@code 0} = 立即切换
 */
public final class SelectorPolicy {

    private final float scanSeconds;
    private final boolean switchWhileAlive;
    private final float switchSeconds;
    private final float switchSmooth;

    public SelectorPolicy(
            float scanSeconds, boolean switchWhileAlive, float switchSeconds, float switchSmooth) {
        this.scanSeconds = scanSeconds;
        this.switchWhileAlive = switchWhileAlive;
        this.switchSeconds = switchSeconds;
        this.switchSmooth = switchSmooth;
    }

    public float scanSeconds() {
        return scanSeconds;
    }

    public boolean switchWhileAlive() {
        return switchWhileAlive;
    }

    public float switchSeconds() {
        return switchSeconds;
    }

    public float switchSmooth() {
        return switchSmooth;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof SelectorPolicy)) {
            return false;
        }
        SelectorPolicy other = (SelectorPolicy) obj;
        return Float.compare(scanSeconds, other.scanSeconds) == 0
                && switchWhileAlive == other.switchWhileAlive
                && Float.compare(switchSeconds, other.switchSeconds) == 0
                && Float.compare(switchSmooth, other.switchSmooth) == 0;
    }

    @Override
    public int hashCode() {
        int result = 0;
        result = 31 * result + Float.hashCode(scanSeconds);
        result = 31 * result + Boolean.hashCode(switchWhileAlive);
        result = 31 * result + Float.hashCode(switchSeconds);
        result = 31 * result + Float.hashCode(switchSmooth);
        return result;
    }

    @Override
    public String toString() {
        return "SelectorPolicy[scanSeconds=" + scanSeconds
                + ", switchWhileAlive=" + switchWhileAlive
                + ", switchSeconds=" + switchSeconds
                + ", switchSmooth=" + switchSmooth + "]";
    }
}
