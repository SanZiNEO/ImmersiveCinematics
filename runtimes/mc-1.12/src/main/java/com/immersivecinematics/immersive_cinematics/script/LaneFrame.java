package com.immersivecinematics.immersive_cinematics.script;

import com.immersivecinematics.immersive_cinematics.client.post.ColorAdjustParams;

/**
 * 一条画面 lane 的渲染侧完整快照：相机快照 + 产出它的 CAMERA 轨序号 + 片段在轨内的下标 + 该 lane 的调色参数
 * + 渲染维度。{@code cameraTrackIndex} / {@code clipIndex} 按时间轴出现顺序 0 起（其它轨不占号）；
 * {@code laneAdjust} 只承载 RGB（透明度在合成之后调控），{@code null} = 不跑调色 pass。
 * 每条 lane 各带自己的相机片段与该片段本帧的采样结果（重叠窗口下同一轨可产出多条 lane），
 * 由 {@link ScriptPlayer#collectCameraLanes()} 每帧按绘制顺序产出。
 *
 * @param lane             相机快照（六参数 + 片段 + 采样结果 + 合成参数）
 * @param cameraTrackIndex 产出该 lane 的 CAMERA 轨序号（0 起）
 * @param clipIndex        该 lane 的片段在所属 CAMERA 轨内的下标（0 起；调试标签 / 租约身份用，不参与合成排序）
 * @param laneAdjust       该 lane 的调色参数；{@code null} = 无调色
 * @param dimension        该 lane 的渲染维度（来自片段 {@code dimension}）；空串 = 玩家当前维度。
 *                         非空 = 客户端从该维度渲染这一条 lane（世界 / 实体数据由服务端流式提供），
 *                         玩家本身不跨维度——这里没有任何服务端传送语义。
 */
public final class LaneFrame {

    private final CameraLane lane;
    private final int cameraTrackIndex;
    private final int clipIndex;
    private final ColorAdjustParams laneAdjust;
    private final String dimension;

    public LaneFrame(CameraLane lane, int cameraTrackIndex, int clipIndex, ColorAdjustParams laneAdjust,
                     String dimension) {
        this.lane = lane;
        this.cameraTrackIndex = cameraTrackIndex;
        this.clipIndex = clipIndex;
        this.laneAdjust = laneAdjust;
        this.dimension = dimension;
    }

    public CameraLane lane() {
        return lane;
    }

    public int cameraTrackIndex() {
        return cameraTrackIndex;
    }

    public int clipIndex() {
        return clipIndex;
    }

    public ColorAdjustParams laneAdjust() {
        return laneAdjust;
    }

    public String dimension() {
        return dimension;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof LaneFrame)) {
            return false;
        }
        LaneFrame that = (LaneFrame) other;
        return cameraTrackIndex == that.cameraTrackIndex
                && clipIndex == that.clipIndex
                && java.util.Objects.equals(lane, that.lane)
                && java.util.Objects.equals(laneAdjust, that.laneAdjust)
                && java.util.Objects.equals(dimension, that.dimension);
    }

    @Override
    public int hashCode() {
        int result = java.util.Objects.hashCode(lane);
        result = 31 * result + cameraTrackIndex;
        result = 31 * result + clipIndex;
        result = 31 * result + java.util.Objects.hashCode(laneAdjust);
        result = 31 * result + java.util.Objects.hashCode(dimension);
        return result;
    }

    @Override
    public String toString() {
        return "LaneFrame[lane=" + lane + ", cameraTrackIndex=" + cameraTrackIndex
                + ", clipIndex=" + clipIndex + ", laneAdjust=" + laneAdjust
                + ", dimension=" + dimension + "]";
    }
}
