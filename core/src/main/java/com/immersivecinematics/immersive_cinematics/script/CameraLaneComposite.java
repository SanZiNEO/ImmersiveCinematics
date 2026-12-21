package com.immersivecinematics.immersive_cinematics.script;

/**
 * 一条 CAMERA lane 的合成参数快照：不透明度 / 目标矩形 / 素材矩形 / 遮罩几何与形状。
 *
 * <p>由 {@code ObjectCameraEvaluator} 从同一 {@code SampledClip} 一次算出（与相机六参数同一
 * {@code executionLocalTime}），随 {@link CameraLane#composite()} 交给渲染侧；{@code null} = 本帧无求值结果，
 * 渲染侧回落 {@link #DEFAULT}（全屏、不透明、full mask）。</p>
 *
 * <p>字段口径：矩形为窗口 / 素材归一化比例（{@code x}/{@code y} 左上角，{@code w}/{@code h}
 * 宽高），{@code maskShape} 取 {@code full} / {@code rect} / {@code circle}（与 {@code LaneMask.SHAPE_*}
 * 一一对应），遮罩中心 / 宽高为窗口比例、半径为窗口短边比例。{@link #DEFAULT} = 全屏、不透明、full mask。</p>
 *
 * <p>不可变；构造后只读，可跨帧复用（同一片段同一 {@code t} 的取值确定）。</p>
 */
public final class CameraLaneComposite {

    /** 缺省：全屏 dest / source、不透明、full mask（几何取 {@code LaneMask} 缺省）。 */
    public static final CameraLaneComposite DEFAULT = new CameraLaneComposite(
            1.0F,
            0.0F, 0.0F, 1.0F, 1.0F,
            0.0F, 0.0F, 1.0F, 1.0F,
            "full",
            0.5F, 0.5F, 1.0F, 1.0F, 0.5F);

    private final float opacity;
    private final float destX;
    private final float destY;
    private final float destW;
    private final float destH;
    private final float sourceX;
    private final float sourceY;
    private final float sourceW;
    private final float sourceH;
    private final String maskShape;
    private final float maskX;
    private final float maskY;
    private final float maskWidth;
    private final float maskHeight;
    private final float maskRadius;

    public CameraLaneComposite(
            float opacity,
            float destX, float destY, float destW, float destH,
            float sourceX, float sourceY, float sourceW, float sourceH,
            String maskShape,
            float maskX, float maskY, float maskWidth, float maskHeight, float maskRadius) {
        this.opacity = opacity;
        this.destX = destX;
        this.destY = destY;
        this.destW = destW;
        this.destH = destH;
        this.sourceX = sourceX;
        this.sourceY = sourceY;
        this.sourceW = sourceW;
        this.sourceH = sourceH;
        this.maskShape = maskShape;
        this.maskX = maskX;
        this.maskY = maskY;
        this.maskWidth = maskWidth;
        this.maskHeight = maskHeight;
        this.maskRadius = maskRadius;
    }

    public float opacity() {
        return opacity;
    }

    public float destX() {
        return destX;
    }

    public float destY() {
        return destY;
    }

    public float destW() {
        return destW;
    }

    public float destH() {
        return destH;
    }

    public float sourceX() {
        return sourceX;
    }

    public float sourceY() {
        return sourceY;
    }

    public float sourceW() {
        return sourceW;
    }

    public float sourceH() {
        return sourceH;
    }

    public String maskShape() {
        return maskShape;
    }

    public float maskX() {
        return maskX;
    }

    public float maskY() {
        return maskY;
    }

    public float maskWidth() {
        return maskWidth;
    }

    public float maskHeight() {
        return maskHeight;
    }

    public float maskRadius() {
        return maskRadius;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof CameraLaneComposite)) {
            return false;
        }
        CameraLaneComposite other = (CameraLaneComposite) obj;
        return Float.compare(opacity, other.opacity) == 0
                && Float.compare(destX, other.destX) == 0
                && Float.compare(destY, other.destY) == 0
                && Float.compare(destW, other.destW) == 0
                && Float.compare(destH, other.destH) == 0
                && Float.compare(sourceX, other.sourceX) == 0
                && Float.compare(sourceY, other.sourceY) == 0
                && Float.compare(sourceW, other.sourceW) == 0
                && Float.compare(sourceH, other.sourceH) == 0
                && java.util.Objects.equals(maskShape, other.maskShape)
                && Float.compare(maskX, other.maskX) == 0
                && Float.compare(maskY, other.maskY) == 0
                && Float.compare(maskWidth, other.maskWidth) == 0
                && Float.compare(maskHeight, other.maskHeight) == 0
                && Float.compare(maskRadius, other.maskRadius) == 0;
    }

    @Override
    public int hashCode() {
        int result = 0;
        result = 31 * result + Float.hashCode(opacity);
        result = 31 * result + Float.hashCode(destX);
        result = 31 * result + Float.hashCode(destY);
        result = 31 * result + Float.hashCode(destW);
        result = 31 * result + Float.hashCode(destH);
        result = 31 * result + Float.hashCode(sourceX);
        result = 31 * result + Float.hashCode(sourceY);
        result = 31 * result + Float.hashCode(sourceW);
        result = 31 * result + Float.hashCode(sourceH);
        result = 31 * result + java.util.Objects.hashCode(maskShape);
        result = 31 * result + Float.hashCode(maskX);
        result = 31 * result + Float.hashCode(maskY);
        result = 31 * result + Float.hashCode(maskWidth);
        result = 31 * result + Float.hashCode(maskHeight);
        result = 31 * result + Float.hashCode(maskRadius);
        return result;
    }

    @Override
    public String toString() {
        return "CameraLaneComposite[opacity=" + opacity
                + ", destX=" + destX + ", destY=" + destY + ", destW=" + destW + ", destH=" + destH
                + ", sourceX=" + sourceX + ", sourceY=" + sourceY
                + ", sourceW=" + sourceW + ", sourceH=" + sourceH
                + ", maskShape=" + maskShape
                + ", maskX=" + maskX + ", maskY=" + maskY
                + ", maskWidth=" + maskWidth + ", maskHeight=" + maskHeight
                + ", maskRadius=" + maskRadius + "]";
    }
}
