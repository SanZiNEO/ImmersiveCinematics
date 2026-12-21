package com.immersivecinematics.immersive_cinematics.script;

import com.immersivecinematics.immersive_cinematics.script.execution.ClipTimeSource;
import com.immersivecinematics.immersive_cinematics.script.object.ClipValueView;
import com.immersivecinematics.immersive_cinematics.script.object.SampledProperty;
import com.immersivecinematics.immersive_cinematics.spi.TrackTypeId;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.List;

/** EVENT 的本地玩家控制：片段内独立采样，移动只修改原版 SELF 位移。 */
public final class PlayerMoveController {
    // 防止很远的目标让一次碰撞检测扫描大范围区块；步内沿目标方向等比缩短。
    private static final double MAX_STEP = 4.0;
    // 即使目标 Y 不变，也让原版碰撞探测脚下方块，保留 onGround 和脚步声。
    private static final double GROUND_PROBE = 1.0e-6;

    private final List<ControlClip> clips = new ArrayList<>();
    private EntityPlayerSP actor;
    private World activationLevel;
    private Vec3d origin = Vec3d.ZERO;
    private double targetX = Double.NaN;
    private double targetY = Double.NaN;
    private double targetZ = Double.NaN;

    void onScriptStart(CinematicScript script, Vec3d origin, EntityPlayerSP actor) {
        this.actor = actor;
        this.activationLevel = actor.world;
        this.origin = origin;
        replaceScript(script);
    }

    void replaceScript(CinematicScript script) {
        release();
        clips.clear();
        if (actor == null) return;
        for (TimelineTrack track : script.getTimeline().getTracks()) {
            if (!TrackTypeId.EVENT.equals(track.getType())) continue;
            for (Clip clip : track.getClips()) addClip(clip);
        }
        for (Clip clip : script.getStandaloneClips()) {
            if (TrackTypeId.EVENT.equals(clip.getTrackType())) addClip(clip);
        }
    }

    private void addClip(Clip clip) {
        ControlClip control = ControlClip.compile(clip);
        if (control != null) clips.add(control);
    }

    /** 播放器已推进执行账本；只读活跃窗，不复用上一片段的轴目标。 */
    void onRenderFrame(ClipTimeSource time, double elapsed, double deltaSeconds) {
        if (clips.isEmpty()) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.player != actor || mc.world != activationLevel) return;

        // 同一实例有重叠片段时，位置和朝向分别取最后一个提供目标的活跃片段。
        ControlClip movement = null;
        ControlClip rotation = null;
        for (int i = clips.size() - 1; i >= 0; i--) {
            ControlClip control = clips.get(i);
            if (!time.isClipActive(control.clip, elapsed)) continue;
            if (movement == null && control.hasPosition()) movement = control;
            if (rotation == null && control.hasRotation()) rotation = control;
            if (movement != null && rotation != null) break;
        }
        if (movement != null && !actor.isRiding()) {
            double local = time.executionLocalTime(movement.clip, elapsed);
            boolean relative = movement.relative;
            targetX = coordinate(movement.x, local, relative ? origin.x : 0.0);
            targetY = coordinate(movement.y, local, relative ? origin.y : 0.0);
            targetZ = coordinate(movement.z, local, relative ? origin.z : 0.0);
        }
        if (rotation != null) {
            double local = time.executionLocalTime(rotation.clip, elapsed);
            if (rotation.lookAt) {
                PlayerRotationController.aimAtPoint(actor, sample(rotation.lookX, local),
                        sample(rotation.lookY, local), sample(rotation.lookZ, local), rotation.smooth, deltaSeconds);
            } else {
                PlayerRotationController.aim(actor, sample(rotation.yaw, local), sample(rotation.pitch, local),
                        rotation.smooth, deltaSeconds);
            }
        }
    }

    /** 在 EntityPlayerSP.move 中替换受控轴；其它轴继续使用原版位移。无需改键盘状态或绕过碰撞。 */
    public Vec3d constrainMovement(EntityPlayerSP player, Vec3d vanilla) {
        if (player != actor || player.isRiding()) return vanilla;
        boolean x = Double.isFinite(targetX);
        boolean y = Double.isFinite(targetY);
        boolean z = Double.isFinite(targetZ);
        if (!x && !y && !z) return vanilla;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.player != actor || mc.world != activationLevel) return vanilla;

        double dx = x ? targetX - player.posX : 0.0;
        double dy = y ? targetY - player.posY : 0.0;
        double dz = z ? targetZ - player.posZ : 0.0;
        double largest = Math.max(Math.max(Math.abs(dx), Math.abs(dy)), Math.abs(dz));
        if (largest > MAX_STEP) {
            double scale = MAX_STEP / largest;
            dx *= scale;
            dy *= scale;
            dz *= scale;
        }
        if (y && dy == 0.0 && !player.noClip) dy = -GROUND_PROBE;

        // 受控轴由目标差驱动，不把被替换的原版速度积累到松手后的第一 tick。
        double vx = player.motionX;
        double vy = player.motionY;
        double vz = player.motionZ;
        if ((x && vx != 0.0) || (y && vy != 0.0) || (z && vz != 0.0)) {
            player.motionX = x ? 0.0 : vx;
            player.motionY = y ? 0.0 : vy;
            player.motionZ = z ? 0.0 : vz;
        }
        if (!x) dx = vanilla.x;
        if (!y) dy = vanilla.y;
        if (!z) dz = vanilla.z;
        return dx == vanilla.x && dy == vanilla.y && dz == vanilla.z ? vanilla : new Vec3d(dx, dy, dz);
    }

    public void release() {
        targetX = Double.NaN;
        targetY = Double.NaN;
        targetZ = Double.NaN;
    }

    void onStop() {
        release();
        clips.clear();
        actor = null;
        activationLevel = null;
        origin = Vec3d.ZERO;
    }

    private static float sample(SampledProperty.Compiled channel, double local) {
        return channel == null ? Float.NaN : channel.sampleFloat(local, Float.NaN);
    }

    private static double coordinate(SampledProperty.Compiled channel, double local, double offset) {
        return offset + sample(channel, local);
    }

    private static final class ControlClip {
        private final Clip clip;
        private final boolean relative;
        private final boolean lookAt;
        private final boolean smooth;
        private final SampledProperty.Compiled x;
        private final SampledProperty.Compiled y;
        private final SampledProperty.Compiled z;
        private final SampledProperty.Compiled yaw;
        private final SampledProperty.Compiled pitch;
        private final SampledProperty.Compiled lookX;
        private final SampledProperty.Compiled lookY;
        private final SampledProperty.Compiled lookZ;

        private ControlClip(Clip clip, boolean relative, boolean lookAt, boolean smooth,
                            SampledProperty.Compiled x, SampledProperty.Compiled y, SampledProperty.Compiled z,
                            SampledProperty.Compiled yaw, SampledProperty.Compiled pitch,
                            SampledProperty.Compiled lookX, SampledProperty.Compiled lookY,
                            SampledProperty.Compiled lookZ) {
            this.clip = clip;
            this.relative = relative;
            this.lookAt = lookAt;
            this.smooth = smooth;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.lookX = lookX;
            this.lookY = lookY;
            this.lookZ = lookZ;
        }

        static ControlClip compile(Clip clip) {
            ClipValueView values = new ClipValueView(clip);
            boolean lookAt = values.b("look_at", false);
            SampledProperty.Compiled x = channel(clip, "position.x");
            SampledProperty.Compiled y = channel(clip, "position.y");
            SampledProperty.Compiled z = channel(clip, "position.z");
            SampledProperty.Compiled yaw = lookAt ? null : channel(clip, "yaw");
            SampledProperty.Compiled pitch = lookAt ? null : channel(clip, "pitch");
            SampledProperty.Compiled lookX = lookAt ? channel(clip, "look_at_target_x") : null;
            SampledProperty.Compiled lookY = lookAt ? channel(clip, "look_at_target_y") : null;
            SampledProperty.Compiled lookZ = lookAt ? channel(clip, "look_at_target_z") : null;
            if (x == null && y == null && z == null && yaw == null && pitch == null
                    && (lookX == null || lookY == null || lookZ == null)) return null;
            return new ControlClip(clip, "relative".equals(values.s("position_mode", "relative")), lookAt,
                    "smooth".equals(values.s("rotation_mode", "direct")), x, y, z, yaw, pitch, lookX, lookY, lookZ);
        }

        private static SampledProperty.Compiled channel(Clip clip, String path) {
            SampledProperty property = clip.getObjects().get(path);
            if (property == null) return null;
            SampledProperty.Compiled compiled = property.compile(clip.getDuration(), clip.isInfinite());
            return compiled.frameCount() == 0 && property.value() == null ? null : compiled;
        }

        boolean hasPosition() {
            return x != null || y != null || z != null;
        }

        boolean hasRotation() {
            return lookAt ? lookX != null && lookY != null && lookZ != null : yaw != null || pitch != null;
        }
    }
}
