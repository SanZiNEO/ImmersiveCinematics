package com.immersivecinematics.immersive_cinematics.editor.shared;

import com.google.gson.JsonObject;
import com.immersivecinematics.immersive_cinematics.api.CameraState;
import com.immersivecinematics.immersive_cinematics.api.editor.EditorFlightControl;
import com.immersivecinematics.immersive_cinematics.api.editor.EditorPush;
import com.immersivecinematics.immersive_cinematics.camera.CameraManager;
import com.immersivecinematics.immersive_cinematics.control.FlightModeManager;
import net.minecraft.client.Minecraft;
import net.minecraft.util.math.Vec3d;

/**
 * 编辑器飞控适配器：把 {@link EditorFlightControl} 转发到与界面解耦的 {@link FlightModeManager}，
 * 并记录方向无关的 owner。
 *
 * <p>所有者模型：{@code ownerEndpointId == null} 表示「无飞控」或「本地键盘飞控」（游戏内预览屏发起）；
 * 本地飞控不发 {@code flight.state} / {@code flight.exit}，其 HUD 由屏幕自绘。WebUI 端点飞控按
 * {@code endpointId} 定向：{@code flight.state} 走 {@link EditorPush#state}，{@code flight.exit} 走
 * {@link EditorPush#send}（关键文本）。</p>
 *
 * <p>线程契约：所有方法只在主线程调用。</p>
 */
public final class EditorFlightAdapter implements EditorFlightControl {

    /** flight.state 推送节流：100ms 一次（10Hz）。 */
    private static final long STATE_PUSH_INTERVAL_MS = 100L;

    private final EditorPush push;
    private String ownerEndpointId;
    /** 上次 flight.state 推送时刻；只在主线程读写。 */
    private long lastStatePushAt;

    public EditorFlightAdapter(EditorPush push) {
        this.push = push;
    }

    @Override
    public boolean enter(String endpointId, Double x, Double y, Double z,
                         Float yaw, Float pitch, Float roll, Float fov, Float zoom, boolean absolute) {
        if (FlightModeManager.INSTANCE.isActive() || ownerEndpointId != null) return false;
        CameraState state = CameraManager.INSTANCE.getCameraState();
        Vec3d pos;
        float curYaw;
        float curPitch;
        float curRoll;
        float curFov;
        float curZoom;
        if (state != null) {
            pos = state.position();
            curYaw = state.yaw();
            curPitch = state.pitch();
            curRoll = state.roll();
            curFov = state.fov();
            curZoom = state.zoom();
        } else {
            // 相机未激活时状态为 null：用复位默认值兜底，避免 NPE
            pos = Vec3d.ZERO;
            curYaw = 0f;
            curPitch = 0f;
            curRoll = 0f;
            curFov = 70f;
            curZoom = 1f;
        }
        Vec3d startPos = new Vec3d(
                x != null ? x : pos.x,
                y != null ? y : pos.y,
                z != null ? z : pos.z);
        FlightModeManager.INSTANCE.enter(
                startPos,
                yaw != null ? yaw : curYaw,
                pitch != null ? pitch : curPitch,
                roll != null ? roll : curRoll,
                fov != null ? fov : curFov,
                zoom != null ? zoom : curZoom,
                absolute);
        ownerEndpointId = endpointId;
        lastStatePushAt = System.currentTimeMillis();
        if (endpointId != null) {
            FlightState initial = state();
            if (initial != null) {
                push.state(endpointId, stateMessage("flight.state", initial));
                push.send(endpointId, stateMessage("flight.enter", initial));
            }
        }
        return true;
    }

    @Override
    public boolean exit(String endpointId, boolean record) {
        if (!FlightModeManager.INSTANCE.isActive()) return false;
        boolean local = ownerEndpointId == null;
        if (local != (endpointId == null)) return false;
        if (!local && !ownerEndpointId.equals(endpointId)) return false;
        FlightModeManager.FlightState finalState = record ? FlightModeManager.INSTANCE.exit() : null;
        if (!record) FlightModeManager.INSTANCE.cancel();
        JsonObject data = new JsonObject();
        data.addProperty("cancelled", !record);
        if (record && finalState != null) {
            data.addProperty("x", finalState.pos.x);
            data.addProperty("y", finalState.pos.y);
            data.addProperty("z", finalState.pos.z);
            data.addProperty("yaw", finalState.yaw);
            data.addProperty("pitch", finalState.pitch);
            data.addProperty("roll", finalState.roll);
            data.addProperty("fov", finalState.fov);
            data.addProperty("zoom", finalState.zoom);
            data.addProperty("absolute", FlightModeManager.INSTANCE.isModeAbsolute());
            // RELATIVE 写回需要基准点：当前玩家位置
            Minecraft mc = Minecraft.getMinecraft();
            Vec3d base = mc.player != null ? mc.player.getPositionVector() : Vec3d.ZERO;
            data.addProperty("baseX", base.x);
            data.addProperty("baseY", base.y);
            data.addProperty("baseZ", base.z);
        }
        JsonObject msg = new JsonObject();
        msg.addProperty("type", "flight.exit");
        msg.add("data", data);
        if (ownerEndpointId != null) {
            push.send(ownerEndpointId, msg.toString());
        }
        ownerEndpointId = null;
        return true;
    }

    @Override
    public boolean isActive() {
        return FlightModeManager.INSTANCE.isActive();
    }

    @Override
    public String ownerEndpointId() {
        return ownerEndpointId;
    }

    @Override
    public FlightState state() {
        if (!FlightModeManager.INSTANCE.isActive()) return null;
        FlightModeManager.FlightState state = FlightModeManager.INSTANCE.getState();
        return new FlightState(
                state.pos.x,
                state.pos.y,
                state.pos.z,
                state.yaw,
                state.pitch,
                state.roll,
                state.fov,
                state.zoom,
                FlightModeManager.INSTANCE.isModeAbsolute());
    }

    /**
     * 每帧统一驱动入口：推进飞控，并按 10Hz 向 owner 推送 {@code flight.state}。
     *
     * <p>本地键盘飞控只推进不推送；未激活为空操作。WebUI 预览屏与宿主 AUI 都只调用本方法，
     * 避免两边各自 tick。</p>
     */
    @Override
    public void tickFrame() {
        if (!FlightModeManager.INSTANCE.isActive()) return;
        FlightModeManager.INSTANCE.tick();
        String owner = ownerEndpointId;
        if (owner == null) return;
        long now = System.currentTimeMillis();
        if (now - lastStatePushAt < STATE_PUSH_INTERVAL_MS) return;
        lastStatePushAt = now;
        FlightState current = state();
        if (current != null) push.state(owner, stateMessage("flight.state", current));
    }

    /** 状态消息统一序列化：{@code {"type":type,"data":{x,y,z,yaw,pitch,roll,fov,zoom,absolute}}}。 */
    private static String stateMessage(String type, FlightState state) {
        JsonObject data = new JsonObject();
        data.addProperty("x", state.x());
        data.addProperty("y", state.y());
        data.addProperty("z", state.z());
        data.addProperty("yaw", state.yaw());
        data.addProperty("pitch", state.pitch());
        data.addProperty("roll", state.roll());
        data.addProperty("fov", state.fov());
        data.addProperty("zoom", state.zoom());
        data.addProperty("absolute", state.absolute());
        JsonObject msg = new JsonObject();
        msg.addProperty("type", type);
        msg.add("data", data);
        return msg.toString();
    }

    /**
     * 端点 detach 时撤销其飞控所有权：仅当该端点就是当前 owner 时取消飞控并清空 owner。
     *
     * <p>非 owner 端点 detach 不影响飞控；本地飞控（{@code ownerEndpointId == null}）只能用
     * {@code endpointId == null} 撤销。</p>
     */
    public void revokeOwner(String endpointId) {
        if (!java.util.Objects.equals(endpointId, ownerEndpointId)) return;
        if (FlightModeManager.INSTANCE.isActive()) {
            FlightModeManager.INSTANCE.cancel();
        }
        ownerEndpointId = null;
    }
}
