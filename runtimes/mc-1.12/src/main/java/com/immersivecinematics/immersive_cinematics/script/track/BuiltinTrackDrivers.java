package com.immersivecinematics.immersive_cinematics.script.track;

import com.immersivecinematics.immersive_cinematics.camera.CameraManager;
import com.immersivecinematics.immersive_cinematics.overlay.OverlayManager;
import com.immersivecinematics.immersive_cinematics.script.AdjustTrackPlayer;
import com.immersivecinematics.immersive_cinematics.script.AudioTrackPlayer;
import com.immersivecinematics.immersive_cinematics.script.CameraTrackPlayer;
import com.immersivecinematics.immersive_cinematics.script.LetterboxTrackPlayer;
import com.immersivecinematics.immersive_cinematics.script.ModEventTrackPlayer;
import com.immersivecinematics.immersive_cinematics.script.OverlayTrackPlayer;
import com.immersivecinematics.immersive_cinematics.script.ScriptPlayer;
import com.immersivecinematics.immersive_cinematics.spi.TrackTypeId;
import net.minecraft.util.math.Vec3d;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 内置轨道的驱动工厂：id → 具体 {@link TrackDriver} 实现。
 *
 * <p>{@link TrackTypeId#EVENT} 没有宿主 TrackDriver：服务端推进命令，客户端由
 * {@code ScriptPlayer} 调度玩家位置与朝向。登记过片段附件时，EVENT 只返回驱动<b>内联</b>附件片段的
 * {@link ClipExtensionDriver}（脚本级独立 EVENT 片段不建隐式轨道，解析期已拒绝其附件）。</p>
 *
 * <p>没有附件登记时本类返回与改动前完全相同的具体驱动。有附件登记时：CAMERA / AUDIO 用匿名子类
 * 保留具体类型（相机交接、逐 lane 调色与音频编排依赖 {@code instanceof}），其余内置轨用
 * {@link ClipExtensionDriver#attach} 并行包装——宿主驱动行为不变，附件回调共享同一播放头。</p>
 */
public final class BuiltinTrackDrivers {

    private static final Map<TrackTypeId, TrackRegistry.TrackDriverFactory> FACTORIES = new LinkedHashMap<>();

    static {
        FACTORIES.put(TrackTypeId.CAMERA,
                (player, originPos, cameraManager, overlayManager, trackIndex) ->
                        new CameraTrackPlayer(player, originPos, cameraManager, trackIndex));
        FACTORIES.put(TrackTypeId.LETTERBOX,
                (player, originPos, cameraManager, overlayManager, trackIndex) ->
                        new LetterboxTrackPlayer(player, overlayManager, trackIndex));
        FACTORIES.put(TrackTypeId.AUDIO,
                (player, originPos, cameraManager, overlayManager, trackIndex) ->
                        new AudioTrackPlayer(player, originPos, trackIndex));
        FACTORIES.put(TrackTypeId.MOD_EVENT,
                (player, originPos, cameraManager, overlayManager, trackIndex) ->
                        new ModEventTrackPlayer(player, trackIndex));
        FACTORIES.put(TrackTypeId.OVERLAY,
                (player, originPos, cameraManager, overlayManager, trackIndex) ->
                        new OverlayTrackPlayer(player, overlayManager, trackIndex));
        FACTORIES.put(TrackTypeId.ADJUST,
                (player, originPos, cameraManager, overlayManager, trackIndex) ->
                        new AdjustTrackPlayer(player, trackIndex));
    }

    private BuiltinTrackDrivers() {}

    /**
     * 取内置轨道的驱动工厂。
     *
     * @param id 轨道类型 id
     * @return 工厂；{@code EVENT} 或非内置 id 返回 {@code null}
     */
    public static TrackRegistry.TrackDriverFactory factoryFor(TrackTypeId id) {
        return id == null ? null : FACTORIES.get(id);
    }

    /**
     * 创建内置驱动；{@code extensions == null} 时与改动前同一路径。
     *
     * @return 宿主驱动 / 附件驱动 / 两者包装；{@code EVENT} 无宿主且无附件时 {@code null}
     */
    static TrackDriver create(TrackTypeId id, ScriptPlayer player, Vec3d origin, CameraManager camera,
                              OverlayManager overlay, int index, ClipExtensionDriver extensions) {
        TrackRegistry.TrackDriverFactory factory = factoryFor(id);
        if (extensions == null) return factory == null ? null : factory.create(player, origin, camera, overlay, index);
        // The existing camera lane/handoff and audio orchestration depend on these concrete driver types.
        if (TrackTypeId.CAMERA.equals(id)) {
            return new CameraTrackPlayer(player, origin, camera, index) {
                @Override public boolean isActiveAt(double time) {
                    return super.isActiveAt(time) || extensions.isActiveAt(time);
                }
                @Override public void onRenderFrame(double time) {
                    try { super.onRenderFrame(time); } finally { extensions.onRenderFrame(time); }
                }
                @Override public void onStop() {
                    try { super.onStop(); } finally { extensions.onStop(); }
                }
                @Override public void onSeek() {
                    try { super.onSeek(); } finally { extensions.onSeek(); }
                }
                @Override public void onLoopRestart() {
                    try { super.onLoopRestart(); } finally { extensions.onLoopRestart(); }
                }
                @Override public void onScriptReplaced() {
                    try { super.onScriptReplaced(); } finally { extensions.onScriptReplaced(); }
                }
            };
        }
        if (TrackTypeId.AUDIO.equals(id)) {
            return new AudioTrackPlayer(player, origin, index) {
                @Override public boolean isActiveAt(double time) {
                    return super.isActiveAt(time) || extensions.isActiveAt(time);
                }
                @Override public void onRenderFrame(double time) {
                    try { super.onRenderFrame(time); } finally { extensions.onRenderFrame(time); }
                }
                @Override public void onStop() {
                    try { super.onStop(); } finally { extensions.onStop(); }
                }
                @Override public void onSeek() {
                    try { super.onSeek(); } finally { extensions.onSeek(); }
                }
                @Override public void onLoopRestart() {
                    try { super.onLoopRestart(); } finally { extensions.onLoopRestart(); }
                }
                @Override public void onScriptReplaced() {
                    try { super.onScriptReplaced(); } finally { extensions.onScriptReplaced(); }
                }
            };
        }
        return ClipExtensionDriver.attach(factory == null ? null : factory.create(player, origin, camera, overlay, index),
                extensions);
    }
}
