package com.immersivecinematics.immersive_cinematics.editor.shared;

import com.immersivecinematics.immersive_cinematics.api.editor.EditorPlaybackControl;
import com.immersivecinematics.immersive_cinematics.api.editor.EditorPushResult;
import com.immersivecinematics.immersive_cinematics.camera.CameraManager;

/**
 * 编辑器播放控制适配器：把 {@link EditorPlaybackControl} 转发到 {@link CameraManager}
 * 的编辑器播放通道（{@code PreviewChannel}）。
 *
 * <p>行为边界：{@code pushScript} 与 {@code seek}/{@code setCamera} 之后主动请求一帧预览，
 * 保证暂停状态下也立即看到新脚本或新机位；{@code play}/{@code pause}/{@code stop} 只改播放状态，
 * 帧由预览屏的每帧 tick 持续驱动。</p>
 *
 * <p>线程契约：所有方法只在主线程调用。</p>
 */
public final class EditorPlaybackAdapter implements EditorPlaybackControl {

    @Override
    public EditorPushResult pushScript(String json) {
        EditorPushResult result = CameraManager.INSTANCE.pushScript(json);
        EditorRuntime.requestPreviewFrame();
        return result;
    }

    @Override
    public void seek(double seconds) {
        CameraManager.INSTANCE.pause();
        CameraManager.INSTANCE.setTime(seconds);
        EditorRuntime.requestPreviewFrame();
    }

    @Override
    public void play() {
        CameraManager.INSTANCE.resume();
    }

    @Override
    public void pause() {
        CameraManager.INSTANCE.pause();
    }

    @Override
    public void stop() {
        CameraManager.INSTANCE.stop();
    }

    @Override
    public void setCamera(float yaw, float pitch, float roll, float fov, float zoom) {
        CameraManager.INSTANCE.setCameraDirect(yaw, pitch, roll, fov, zoom);
        EditorRuntime.requestPreviewFrame();
    }

    @Override
    public double timeSeconds() {
        return CameraManager.INSTANCE.getPreviewTimeSeconds();
    }

    @Override
    public boolean isPlaying() {
        return CameraManager.INSTANCE.isEditorPlayback() && !CameraManager.INSTANCE.isEditorPaused();
    }
}
