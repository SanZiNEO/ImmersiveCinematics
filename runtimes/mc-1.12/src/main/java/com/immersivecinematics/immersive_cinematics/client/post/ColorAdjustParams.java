package com.immersivecinematics.immersive_cinematics.client.post;

import com.immersivecinematics.immersive_cinematics.script.CubeLut;

/**
 * master / lane 画面颜色调整的参数快照（标量组 + 通道系数 / 混合器 + 曲线 + LUT + 六色带 + 层级混合）。
 * 分量顺序 = 着色器操作栈顺序（{@code assets/minecraft/shaders/core/ic_color_adjust.fsh}）；
 * 除曲线 LUT 数组与 clip 级字段（{@code lut} / {@code lutInputGamma} / {@code blendMode}）外，其余通道都是关键帧字段。
 *
 * 47 个标量通道缺省 {@code 0} = 无效果，关键帧写回 {@code 0} 即该工具淡出；{@link #IDENTITY} = 全部缺省。
 * 六色带 12 通道（{@code hue_*} / {@code sat_*}）各 {@code -1 ~ 1}、缺省 {@code 0}，先旋色相再改饱和，
 * 权重公式见 fsh 的 {@code sixBandWeight}。曲线强度缺省 {@code 1}，无对应曲线时被忽略。
 * LUT：{@link #lut} = clip 级 {@code .cube} 文件名（{@code null} = 无 LUT），
 * {@link #lutStrength} 缺省 {@code 1}，{@link #lutInputGamma} 缺省 {@code 1}（不变换）且必须 {@code > 0}；
 * 采样口径见 {@link CubeLut} 文档。
 * 层级混合：{@link #blendMode} 编码 {@code 0 ~ 4}、缺省 {@code normal}；
 * {@link #blendAmount} {@code 0 ~ 1}、缺省 {@code 1}。
 *
 * 不可变值对象：每帧由 {@code script.AdjustTrackPlayer} 重新采样一份，渲染侧只读（LUT 数组同样只读）。
 * 1.12.2 目标为 Java 8，等价于 1.21 版本的 record（构造参数顺序与访问器名称保持一致）。
 */
public final class ColorAdjustParams {

    private final float exposure;
    private final float contrast;
    private final float highlights;
    private final float shadows;
    private final float whites;
    private final float blacks;
    private final float hue;
    private final float saturation;
    private final float vibrance;
    private final float lightness;
    private final float temperature;
    private final float tint;
    private final float red;
    private final float green;
    private final float blue;
    private final float mixRR;
    private final float mixRG;
    private final float mixRB;
    private final float mixGR;
    private final float mixGG;
    private final float mixGB;
    private final float mixBR;
    private final float mixBG;
    private final float mixBB;
    private final float[] curveLut;
    private final float[] rCurveLut;
    private final float[] gCurveLut;
    private final float[] bCurveLut;
    private final float curveStrength;
    private final float rCurveStrength;
    private final float gCurveStrength;
    private final float bCurveStrength;
    private final float liftR;
    private final float liftG;
    private final float liftB;
    private final float gammaR;
    private final float gammaG;
    private final float gammaB;
    private final float gainR;
    private final float gainG;
    private final float gainB;
    private final CubeLut lut;
    private final float lutStrength;
    private final float lutInputGamma;
    private final float[] hvHLut;
    private final float[] hvSLut;
    private final float[] hvLLut;
    private final float[] lvSLut;
    private final float[] svSLut;
    private final float[] svLLut;
    private final float hvHStrength;
    private final float hvSStrength;
    private final float hvLStrength;
    private final float lvSStrength;
    private final float svSStrength;
    private final float svLStrength;
    private final float hueRed;
    private final float satRed;
    private final float hueYellow;
    private final float satYellow;
    private final float hueGreen;
    private final float satGreen;
    private final float hueCyan;
    private final float satCyan;
    private final float hueBlue;
    private final float satBlue;
    private final float hueMagenta;
    private final float satMagenta;
    private final float grayscale;
    private final float invert;
    private final float blendMode;
    private final float blendAmount;

    public ColorAdjustParams(
            float exposure,
            float contrast,
            float highlights,
            float shadows,
            float whites,
            float blacks,
            float hue,
            float saturation,
            float vibrance,
            float lightness,
            float temperature,
            float tint,
            float red,
            float green,
            float blue,
            float mixRR,
            float mixRG,
            float mixRB,
            float mixGR,
            float mixGG,
            float mixGB,
            float mixBR,
            float mixBG,
            float mixBB,
            float[] curveLut,
            float[] rCurveLut,
            float[] gCurveLut,
            float[] bCurveLut,
            float curveStrength,
            float rCurveStrength,
            float gCurveStrength,
            float bCurveStrength,
            float liftR,
            float liftG,
            float liftB,
            float gammaR,
            float gammaG,
            float gammaB,
            float gainR,
            float gainG,
            float gainB,
            CubeLut lut,
            float lutStrength,
            float lutInputGamma,
            float[] hvHLut,
            float[] hvSLut,
            float[] hvLLut,
            float[] lvSLut,
            float[] svSLut,
            float[] svLLut,
            float hvHStrength,
            float hvSStrength,
            float hvLStrength,
            float lvSStrength,
            float svSStrength,
            float svLStrength,
            float hueRed,
            float satRed,
            float hueYellow,
            float satYellow,
            float hueGreen,
            float satGreen,
            float hueCyan,
            float satCyan,
            float hueBlue,
            float satBlue,
            float hueMagenta,
            float satMagenta,
            float grayscale,
            float invert,
            float blendMode,
            float blendAmount) {
        this.exposure = exposure;
        this.contrast = contrast;
        this.highlights = highlights;
        this.shadows = shadows;
        this.whites = whites;
        this.blacks = blacks;
        this.hue = hue;
        this.saturation = saturation;
        this.vibrance = vibrance;
        this.lightness = lightness;
        this.temperature = temperature;
        this.tint = tint;
        this.red = red;
        this.green = green;
        this.blue = blue;
        this.mixRR = mixRR;
        this.mixRG = mixRG;
        this.mixRB = mixRB;
        this.mixGR = mixGR;
        this.mixGG = mixGG;
        this.mixGB = mixGB;
        this.mixBR = mixBR;
        this.mixBG = mixBG;
        this.mixBB = mixBB;
        this.curveLut = curveLut;
        this.rCurveLut = rCurveLut;
        this.gCurveLut = gCurveLut;
        this.bCurveLut = bCurveLut;
        this.curveStrength = curveStrength;
        this.rCurveStrength = rCurveStrength;
        this.gCurveStrength = gCurveStrength;
        this.bCurveStrength = bCurveStrength;
        this.liftR = liftR;
        this.liftG = liftG;
        this.liftB = liftB;
        this.gammaR = gammaR;
        this.gammaG = gammaG;
        this.gammaB = gammaB;
        this.gainR = gainR;
        this.gainG = gainG;
        this.gainB = gainB;
        this.lut = lut;
        this.lutStrength = lutStrength;
        this.lutInputGamma = lutInputGamma;
        this.hvHLut = hvHLut;
        this.hvSLut = hvSLut;
        this.hvLLut = hvLLut;
        this.lvSLut = lvSLut;
        this.svSLut = svSLut;
        this.svLLut = svLLut;
        this.hvHStrength = hvHStrength;
        this.hvSStrength = hvSStrength;
        this.hvLStrength = hvLStrength;
        this.lvSStrength = lvSStrength;
        this.svSStrength = svSStrength;
        this.svLStrength = svLStrength;
        this.hueRed = hueRed;
        this.satRed = satRed;
        this.hueYellow = hueYellow;
        this.satYellow = satYellow;
        this.hueGreen = hueGreen;
        this.satGreen = satGreen;
        this.hueCyan = hueCyan;
        this.satCyan = satCyan;
        this.hueBlue = hueBlue;
        this.satBlue = satBlue;
        this.hueMagenta = hueMagenta;
        this.satMagenta = satMagenta;
        this.grayscale = grayscale;
        this.invert = invert;
        this.blendMode = blendMode;
        this.blendAmount = blendAmount;
    }

    /**
     * 混合模式编码（= 着色器 {@code BlendMode} uniform）：0 = {@code normal}（直替换，缺省）、
     * 1 = {@code multiply}、2 = {@code screen}、3 = {@code soft_light}、4 = {@code overlay}。
     */
    public static final float BLEND_NORMAL = 0.0F;
    public static final float BLEND_MULTIPLY = 1.0F;
    public static final float BLEND_SCREEN = 2.0F;
    public static final float BLEND_SOFT_LIGHT = 3.0F;
    public static final float BLEND_OVERLAY = 4.0F;

    /**
     * {@code blend_mode} 枚举名 → 编码（{@link #BLEND_NORMAL} ~ {@link #BLEND_OVERLAY}）；
     * 未知 / {@code null} 归 {@code normal}。
     */
    public static float blendModeCode(String mode) {
        if (mode == null) {
            return BLEND_NORMAL;
        }
        if ("multiply".equals(mode)) {
            return BLEND_MULTIPLY;
        }
        if ("screen".equals(mode)) {
            return BLEND_SCREEN;
        }
        if ("soft_light".equals(mode)) {
            return BLEND_SOFT_LIGHT;
        }
        if ("overlay".equals(mode)) {
            return BLEND_OVERLAY;
        }
        return BLEND_NORMAL;
    }

    public float exposure() {
        return this.exposure;
    }

    public float contrast() {
        return this.contrast;
    }

    public float highlights() {
        return this.highlights;
    }

    public float shadows() {
        return this.shadows;
    }

    public float whites() {
        return this.whites;
    }

    public float blacks() {
        return this.blacks;
    }

    public float hue() {
        return this.hue;
    }

    public float saturation() {
        return this.saturation;
    }

    public float vibrance() {
        return this.vibrance;
    }

    public float lightness() {
        return this.lightness;
    }

    public float temperature() {
        return this.temperature;
    }

    public float tint() {
        return this.tint;
    }

    public float red() {
        return this.red;
    }

    public float green() {
        return this.green;
    }

    public float blue() {
        return this.blue;
    }

    public float mixRR() {
        return this.mixRR;
    }

    public float mixRG() {
        return this.mixRG;
    }

    public float mixRB() {
        return this.mixRB;
    }

    public float mixGR() {
        return this.mixGR;
    }

    public float mixGG() {
        return this.mixGG;
    }

    public float mixGB() {
        return this.mixGB;
    }

    public float mixBR() {
        return this.mixBR;
    }

    public float mixBG() {
        return this.mixBG;
    }

    public float mixBB() {
        return this.mixBB;
    }

    public float[] curveLut() {
        return this.curveLut;
    }

    public float[] rCurveLut() {
        return this.rCurveLut;
    }

    public float[] gCurveLut() {
        return this.gCurveLut;
    }

    public float[] bCurveLut() {
        return this.bCurveLut;
    }

    public float curveStrength() {
        return this.curveStrength;
    }

    public float rCurveStrength() {
        return this.rCurveStrength;
    }

    public float gCurveStrength() {
        return this.gCurveStrength;
    }

    public float bCurveStrength() {
        return this.bCurveStrength;
    }

    public float liftR() {
        return this.liftR;
    }

    public float liftG() {
        return this.liftG;
    }

    public float liftB() {
        return this.liftB;
    }

    public float gammaR() {
        return this.gammaR;
    }

    public float gammaG() {
        return this.gammaG;
    }

    public float gammaB() {
        return this.gammaB;
    }

    public float gainR() {
        return this.gainR;
    }

    public float gainG() {
        return this.gainG;
    }

    public float gainB() {
        return this.gainB;
    }

    public CubeLut lut() {
        return this.lut;
    }

    public float lutStrength() {
        return this.lutStrength;
    }

    public float lutInputGamma() {
        return this.lutInputGamma;
    }

    public float[] hvHLut() {
        return this.hvHLut;
    }

    public float[] hvSLut() {
        return this.hvSLut;
    }

    public float[] hvLLut() {
        return this.hvLLut;
    }

    public float[] lvSLut() {
        return this.lvSLut;
    }

    public float[] svSLut() {
        return this.svSLut;
    }

    public float[] svLLut() {
        return this.svLLut;
    }

    public float hvHStrength() {
        return this.hvHStrength;
    }

    public float hvSStrength() {
        return this.hvSStrength;
    }

    public float hvLStrength() {
        return this.hvLStrength;
    }

    public float lvSStrength() {
        return this.lvSStrength;
    }

    public float svSStrength() {
        return this.svSStrength;
    }

    public float svLStrength() {
        return this.svLStrength;
    }

    public float hueRed() {
        return this.hueRed;
    }

    public float satRed() {
        return this.satRed;
    }

    public float hueYellow() {
        return this.hueYellow;
    }

    public float satYellow() {
        return this.satYellow;
    }

    public float hueGreen() {
        return this.hueGreen;
    }

    public float satGreen() {
        return this.satGreen;
    }

    public float hueCyan() {
        return this.hueCyan;
    }

    public float satCyan() {
        return this.satCyan;
    }

    public float hueBlue() {
        return this.hueBlue;
    }

    public float satBlue() {
        return this.satBlue;
    }

    public float hueMagenta() {
        return this.hueMagenta;
    }

    public float satMagenta() {
        return this.satMagenta;
    }

    public float grayscale() {
        return this.grayscale;
    }

    public float invert() {
        return this.invert;
    }

    public float blendMode() {
        return this.blendMode;
    }

    public float blendAmount() {
        return this.blendAmount;
    }

    /** 恒等参数（全部缺省）：画面逐位不变。 */
    public static final ColorAdjustParams IDENTITY =
            new ColorAdjustParams(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F,
                    0.0F, 0.0F, 0.0F, 0.0F, 0.0F,
                    0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F,
                    null, null, null, null,
                    0.0F, 0.0F, 0.0F, 0.0F,
                    0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F,
                    null, 0.0F, 1.0F,
                    null, null, null, null, null, null,
                    0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F,
                    0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F,
                    0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F,
                    0.0F, 0.0F, BLEND_NORMAL, 1.0F);

    /**
     * 是否恒等：47 个标量通道全为 {@code 0}、十条曲线都不存在或强度为 {@code 0}、无 LUT 或 LUT 强度为 {@code 0}，
     * 且层级混合不改变画面（{@link #blendMode} = {@link #BLEND_NORMAL} 或 {@link #blendAmount} = {@code 0}）。
     * 恒等 = 不产生任何画面差异（渲染侧第一行返回）。
     */
    public boolean isIdentity() {
        if (blendAmount == 0.0F) {
            return true;    // 调整层整体透明：输出 = 基画面 = pass 输入（不产生任何画面差异）
        }
        if (blendMode != BLEND_NORMAL) {
            return false;   // 非 normal：混合结果 ≠ 基画面（即使操作栈恒等）→ 一定非恒等
        }
        return exposure == 0.0F && contrast == 0.0F && highlights == 0.0F && shadows == 0.0F
                && whites == 0.0F && blacks == 0.0F && hue == 0.0F && saturation == 0.0F
                && vibrance == 0.0F && lightness == 0.0F
                && temperature == 0.0F && tint == 0.0F
                && red == 0.0F && green == 0.0F && blue == 0.0F
                && mixRR == 0.0F && mixRG == 0.0F && mixRB == 0.0F
                && mixGR == 0.0F && mixGG == 0.0F && mixGB == 0.0F
                && mixBR == 0.0F && mixBG == 0.0F && mixBB == 0.0F
                && (curveLut == null || curveStrength == 0.0F)
                && (rCurveLut == null || rCurveStrength == 0.0F)
                && (gCurveLut == null || gCurveStrength == 0.0F)
                && (bCurveLut == null || bCurveStrength == 0.0F)
                && liftR == 0.0F && liftG == 0.0F && liftB == 0.0F
                && gammaR == 0.0F && gammaG == 0.0F && gammaB == 0.0F
                && gainR == 0.0F && gainG == 0.0F && gainB == 0.0F
                && (lut == null || lutStrength == 0.0F)
                && (hvHLut == null || hvHStrength == 0.0F)
                && (hvSLut == null || hvSStrength == 0.0F)
                && (hvLLut == null || hvLStrength == 0.0F)
                && (lvSLut == null || lvSStrength == 0.0F)
                && (svSLut == null || svSStrength == 0.0F)
                && (svLLut == null || svLStrength == 0.0F)
                && hueRed == 0.0F && satRed == 0.0F
                && hueYellow == 0.0F && satYellow == 0.0F
                && hueGreen == 0.0F && satGreen == 0.0F
                && hueCyan == 0.0F && satCyan == 0.0F
                && hueBlue == 0.0F && satBlue == 0.0F
                && hueMagenta == 0.0F && satMagenta == 0.0F
                && grayscale == 0.0F && invert == 0.0F;
    }
}
