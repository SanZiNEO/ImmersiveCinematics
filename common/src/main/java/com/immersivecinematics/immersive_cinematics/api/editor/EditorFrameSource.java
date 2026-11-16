package com.immersivecinematics.immersive_cinematics.api.editor;

/**
 * 编辑器预览帧源：把渲染侧的纹理租借给编辑器消费方。属于编辑器稳定合同
 * （{@code api/editor}），纯 Java 接口，无传输层与游戏依赖。
 *
 * <p>本轮只建接口与 {@link Lease} 类型，不提供实现；{@link EditorHostApi#frames()} 恒返回
 * {@code null}。GPU 帧源在后续轮次实现，签名保持不变。</p>
 *
 * <p>稳定性：{@code Lease} 的字段只增不删；新增纹理属性必须走新方法，不得改变既有方法的
 * 语义或单位。</p>
 */
public interface EditorFrameSource {

    /**
     * 获取一份帧租约；不可用时返回 {@code null}（本轮不实现，恒为 {@code null}）。
     *
     * <p>线程契约：只允许在渲染线程调用；调用方必须在用完后 {@link Lease#release()}，
     * 且不得跨线程转交租约。</p>
     */
    Lease acquire();

    /**
     * 帧租约：一份纹理 + 其几何/时序元数据。
     *
     * <p>{@link #release()} 必须幂等；重复调用不得重复归还资源。</p>
     */
    interface Lease {

        /** 纹理 id（OpenGL 名称），在其生命周期内稳定。 */
        int textureId();

        /** 像素宽。 */
        int width();

        /** 像素高。 */
        int height();

        /** 内容代数：像素内容变化即递增，供消费方判断是否需要重读。 */
        long generation();

        /** 该帧的采集时间（{@code System.nanoTime()} 基准）。 */
        long frameNanos();

        /** 上传纹理时是否做了 Y 轴翻转（消费方据此决定采样方向）。 */
        boolean flipY();

        /** 纹理是否已预乘 alpha（消费方据此决定混合公式）。 */
        boolean alphaPremultiplied();

        /** 归还租约；幂等，重复调用无副作用。 */
        void release();
    }
}
