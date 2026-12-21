package com.immersivecinematics.immersive_cinematics.script;

import com.immersivecinematics.immersive_cinematics.script.object.ClipValueView;
import net.minecraft.world.gen.NoiseGeneratorImproved;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

/**
 * 呼吸扰动：多类型可选手持晃动（perlin / perlin_axis / sine / trauma）。
 *
 * 所有类型确定性：同 seed + 同 globalTime → 同抖动（重放一致，编辑器预览与播放共用），
 * 不依赖帧间随机噪声。
 *
 * 字段模型（clip 级；兼容字段 enabled / intensity / seed）：
 * {@code cam_breath_type} = perlin（缺省）/ perlin_axis / sine / trauma；
 * {@code cam_breath_intensity} = 振幅 / 力度（约等于角度）；{@code cam_breath_seed} = 波形种子（形状 / 相位）；
 * {@code cam_breath_speed} = 时间推进速度（越大晃得越快）；
 * {@code cam_breath_trauma}（仅 trauma）= 初始冲击强度 0~1；{@code cam_breath_decay}（仅 trauma）= 强度每秒衰减。
 */
public final class BreathDisturbance {

    public static final String TYPE_PERLIN = "perlin";
    public static final String TYPE_PERLIN_AXIS = "perlin_axis";
    public static final String TYPE_SINE = "sine";
    public static final String TYPE_TRAUMA = "trauma";

    /** PerlinSampler 创建成本较高，按 (类型参数+seed) 缓存（渲染线程单线程访问，确定性实例） */
    private static final Map<String, PerlinSampler> NOISE_CACHE = new HashMap<>();

    public float intensity = 0.05f;
    public int seed = 0;
    public String type = TYPE_PERLIN;
    public float speed = 1.0f;
    public float trauma = 1.0f;
    public float decay = 0.5f;

    public BreathDisturbance() {}

    /** 从 clip 的 cam_breath_* 字段构造（缺省字段 → 设计默认值；类型缺省 perlin） */
    public static BreathDisturbance fromClip(Clip clip) {
        ClipValueView values = new ClipValueView(clip);
        BreathDisturbance b = new BreathDisturbance();
        b.intensity = values.f("cam_breath_intensity", b.intensity);
        b.seed = values.i("cam_breath_seed", b.seed);
        b.type = values.s("cam_breath_type", TYPE_PERLIN);
        b.speed = values.f("cam_breath_speed", b.speed);
        b.trauma = values.f("cam_breath_trauma", b.trauma);
        b.decay = values.f("cam_breath_decay", b.decay);
        return b;
    }

    /**
     * 计算 [yaw, pitch, roll] 抖动（度），按 cam_breath_type 分派。
     *
     * @param globalTime 脚本全局时间（秒）
     */
    public float[] compute(double globalTime) {
        if (TYPE_PERLIN_AXIS.equals(type)) return perlinAxis(globalTime);
        if (TYPE_SINE.equals(type)) return sine(globalTime);
        if (TYPE_TRAUMA.equals(type)) return trauma(globalTime);
        // 未知类型回落到平滑 Perlin（不抛错，作者脚本容错）
        return perlin(globalTime);
    }

    /**
     * 类型 1：perlin（推荐/默认）— 单 Perlin 实例三通道不同 x 偏移，平滑手持感。
     */
    private float[] perlin(double globalTime) {
        double t = globalTime * speed;
        PerlinSampler noise = cached(-2, seed, 1.0, 0.5);
        return new float[]{
                (float) (intensity * noise.getValue(1.0, t, 0.0)),
                (float) (intensity * noise.getValue(73.0, t, 0.0)),
                (float) (intensity * noise.getValue(146.0, t, 0.0))
        };
    }

    /**
     * 类型 2：perlin_axis — 每轴独立 Perlin 实例，轴间更独立、更“随机”。
     */
    private float[] perlinAxis(double globalTime) {
        double t = globalTime * speed;
        PerlinSampler yawNoise = cached(-7, seed, 1.0, 1.0, 1.0);
        PerlinSampler pitchNoise = cached(-7, seed + 1, 1.0, 1.0, 1.0);
        PerlinSampler rollNoise = cached(-7, seed + 2, 1.0, 1.0, 1.0);
        return new float[]{
                (float) (intensity * yawNoise.getValue(t, 0, 0)),
                (float) (intensity * pitchNoise.getValue(t, 0, 0)),
                (float) (intensity * rollNoise.getValue(t, 0, 0))
        };
    }

    /**
     * 类型 3：sine — 确定性低频正弦组合，规律“呼吸感”。
     */
    private float[] sine(double globalTime) {
        double t = globalTime * speed;
        return new float[]{
                (float) (intensity * Math.sin(t * 1.0 + seed * 0.1)),
                (float) (intensity * Math.sin(t * 0.8 + seed * 0.2 + 1.7)),
                (float) (intensity * Math.sin(t * 0.6 + seed * 0.3 + 4.2))
        };
    }

    /**
     * 类型 4：trauma（冲击衰减）— 强度随时间衰减（trauma² 模型），适合受伤/爆炸/受击。
     */
    private float[] trauma(double globalTime) {
        double traumaVal = trauma * Math.exp(-decay * globalTime);
        double t = globalTime * speed;
        PerlinSampler noise = cached(-2, seed, 1.0, 0.5);
        float scale = (float) (intensity * traumaVal * traumaVal);
        return new float[]{
                scale * (float) noise.getValue(1.0, t, 0.0),
                scale * (float) noise.getValue(73.0, t, 0.0),
                scale * (float) noise.getValue(146.0, t, 0.0)
        };
    }

    /**
     * 按参数缓存 PerlinSampler（同 seed + 同参数 → 同实例，确定性复用）。
     */
    private static PerlinSampler cached(int firstOctave, int seed, double amplitude, double... smoothness) {
        // ⚠️ 不要用 new StringBuilder(firstOctave)——负数（perlin=-2 / perlin_axis=-7）会被当成初始容量，
        // 直接抛 NegativeArraySizeException；这里必须用无参构造再 append。
        StringBuilder key = new StringBuilder().append(firstOctave).append('|').append(seed).append('|').append(amplitude);
        for (double s : smoothness) key.append('|').append(s);
        return NOISE_CACHE.computeIfAbsent(key.toString(),
                k -> new PerlinSampler(firstOctave, seed, amplitude, smoothness));
    }

    /**
     * 1.12.2 的 3D 多倍频 Perlin 采样器：用原版 {@link NoiseGeneratorImproved} 做每倍频梯度噪声，
     * 倍频权重与频率步进与 {@code PerlinNoise} 口径一致（firstOctave 起步、amplitude 为首项、
     * 后续 smoothness 逐倍频衰减）。
     */
    private static final class PerlinSampler {
        private static final double WRAP_RANGE = 33554432.0;

        private final int firstOctave;
        private final double[] amplitudes;
        private final NoiseGeneratorImproved[] levels;
        private final double lowestFreqValueFactor;
        /** populateNoiseArray 的 3D 采样缓冲（调用线程=渲染线程，复用避免每帧分配）。 */
        private final double[] buffer = new double[2];

        PerlinSampler(int firstOctave, int seed, double amplitude, double... smoothness) {
            this.firstOctave = firstOctave;
            this.amplitudes = new double[smoothness.length + 1];
            this.amplitudes[0] = amplitude;
            System.arraycopy(smoothness, 0, this.amplitudes, 1, smoothness.length);
            Random random = new Random(seed);
            this.levels = new NoiseGeneratorImproved[this.amplitudes.length];
            for (int i = 0; i < this.amplitudes.length; i++) {
                if (this.amplitudes[i] != 0.0) {
                    this.levels[i] = new NoiseGeneratorImproved(random);
                }
            }
            double count = (double) this.amplitudes.length;
            this.lowestFreqValueFactor = Math.pow(2.0, count - 1.0) / (Math.pow(2.0, count) - 1.0);
        }

        double getValue(double x, double y, double z) {
            double value = 0.0;
            double inputFactor = Math.pow(2.0, (double) firstOctave);
            double valueFactor = lowestFreqValueFactor;
            for (int i = 0; i < levels.length; i++) {
                NoiseGeneratorImproved level = levels[i];
                if (level != null) {
                    // populateNoiseArray 是累加语义（+=），复用缓冲前必须清零。
                    // ySize=2 走 3D 分支；xSize=zSize=1 时索引 0 即 (x, y, z) 单点采样。
                    buffer[0] = 0.0;
                    buffer[1] = 0.0;
                    level.populateNoiseArray(buffer, wrap(x * inputFactor), wrap(y * inputFactor),
                            wrap(z * inputFactor), 1, 2, 1, 1.0, 1.0, 1.0, 1.0);
                    value += buffer[0] * amplitudes[i] * valueFactor;
                }
                inputFactor *= 2.0;
                valueFactor /= 2.0;
            }
            return value;
        }

        private static double wrap(double value) {
            return value - Math.floor(value / WRAP_RANGE + 0.5) * WRAP_RANGE;
        }
    }
}
