package com.immersivecinematics.immersive_cinematics.client.lane;

import com.mojang.blaze3d.platform.GlStateManager;
import org.joml.Vector4f;
import org.lwjgl.opengl.ARBClearTexture;
import org.lwjgl.opengl.ARBCopyImage;
import org.lwjgl.opengl.ARBShaderImageLoadStore;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;

/** GPU history owned by one pipeline. Slots >= 0 are colortex, slots < 0 are shadowcolor or center depth. */
final class ColorHistoryCapture {

    private static final int CENTER_DEPTH = Integer.MIN_VALUE;
    private static int readFbo;
    private static int drawFbo;
    private static final Transfer GPU = new Transfer();

    private final Map<String, Map<Integer, Snapshot>> views = new HashMap<>();

    void save(ShaderCompat.PipelineState state, String view) {
        Map<Integer, Snapshot> snapshots = views.computeIfAbsent(view, key -> new HashMap<>());
        try (Transfer gpu = GPU.open()) {
            gpu.beforeSnapshot();
            for (int i = 0; i < state.colors.size(); i++) {
                ShaderCompat.Buffer buffer = state.colors.get(i);
                if (buffer != null && (!buffer.clears() || state.earlyShadowCompute)) {
                    save(gpu, snapshots, i, buffer);
                }
            }
            for (int i = 0; i < state.shadows.size(); i++) {
                save(gpu, snapshots, shadowSlot(i), state.shadows.get(i));
            }
            save(gpu, snapshots, CENTER_DEPTH, state.centerDepth);
        }
    }

    /** These textures can be sampled by shadow compute or frame listeners, both inside beginLevelRendering. */
    void restoreBeforeClears(ShaderCompat.PipelineState state, String view, boolean fullShadowClear) {
        Map<Integer, Snapshot> snapshots = views.get(view);
        try (Transfer gpu = GPU.open()) {
            gpu.beforeSnapshot();
            restore(gpu, snapshots, CENTER_DEPTH, state.centerDepth, true);
            for (int i = 0; i < state.shadows.size(); i++) {
                ShaderCompat.Buffer buffer = state.shadows.get(i);
                if (buffer != null && (state.earlyShadowCompute
                        || (!fullShadowClear && !(state.shadowClearsEachPass && buffer.clears())))) {
                    restore(gpu, snapshots, shadowSlot(i), buffer, true);
                }
            }
            if (state.earlyShadowCompute) {
                restoreColors(gpu, snapshots, state.colors, true, true);
            }
        }
    }

    void restoreAfterFullShadowClear(ShaderCompat.PipelineState state, String view) {
        Map<Integer, Snapshot> snapshots = views.get(view);
        if (snapshots == null) {
            return;
        }
        try (Transfer gpu = GPU.open()) {
            gpu.beforeSnapshot();
            for (int i = 0; i < state.shadows.size(); i++) {
                ShaderCompat.Buffer buffer = state.shadows.get(i);
                if (buffer != null && !buffer.clears()) {
                    restore(gpu, snapshots, shadowSlot(i), buffer, false);
                }
            }
        }
    }

    void restoreAfterColorClear(ShaderCompat.PipelineState state, String view, boolean fullClear) {
        // With shadow compute, history was already restored before it ran. Preserve its writes
        // unless Iris did a full clear or resize, which also clears the buffers marked Clear=false.
        if (!state.earlyShadowCompute || fullClear) {
            try (Transfer gpu = GPU.open()) {
                gpu.beforeSnapshot();
                restoreColors(gpu, views.get(view), state.colors, false, !fullClear);
            }
        }
    }

    boolean restoreMain(ShaderCompat.PipelineState state) {
        Map<Integer, Snapshot> snapshots = views.get(ViewScope.MAIN);
        if (snapshots == null) {
            return false;
        }
        try (Transfer gpu = GPU.open()) {
            gpu.beforeSnapshot();
            restoreColors(gpu, snapshots, state.colors, state.earlyShadowCompute, false);
            for (int i = 0; i < state.shadows.size(); i++) {
                restore(gpu, snapshots, shadowSlot(i), state.shadows.get(i), false);
            }
            restore(gpu, snapshots, CENTER_DEPTH, state.centerDepth, false);
        }
        return true;
    }

    private static void restoreColors(Transfer gpu, Map<Integer, Snapshot> snapshots, ShaderCompat.Targets targets,
                                      boolean includeCleared, boolean initialize) {
        for (int i = 0; i < targets.size(); i++) {
            ShaderCompat.Buffer buffer = targets.get(i);
            if (buffer != null && (includeCleared || !buffer.clears())) {
                restore(gpu, snapshots, i, buffer, initialize);
            }
        }
    }

    private static int shadowSlot(int index) {
        return -1 - index;
    }

    private static void save(Transfer gpu, Map<Integer, Snapshot> snapshots, int slot, ShaderCompat.Buffer buffer) {
        if (buffer == null) {
            return;
        }
        int width = buffer.width();
        int height = buffer.height();
        if (width <= 0 || height <= 0) {
            return;
        }
        Snapshot snapshot = matching(snapshots, slot, buffer, width, height);
        if (snapshot == null) {
            int main = gpu.createTexture(buffer.format(), width, height);
            int alt = 0;
            try {
                if (buffer.alt() != 0) {
                    alt = gpu.createTexture(buffer.format(), width, height);
                }
                snapshot = new Snapshot(width, height, buffer.format(), main, alt);
                snapshots.put(slot, snapshot);
            } catch (RuntimeException | Error e) {
                GlStateManager._deleteTexture(main);
                if (alt != 0) {
                    GlStateManager._deleteTexture(alt);
                }
                throw e;
            }
        }
        if (!gpu.copy(buffer.main(), snapshot.main, width, height, buffer.format())
                || (buffer.alt() != 0 && !gpu.copy(buffer.alt(), snapshot.alt, width, height, buffer.format()))) {
            snapshots.remove(slot);
            snapshot.delete();
        }
    }

    private static void restore(Transfer gpu, Map<Integer, Snapshot> snapshots, int slot,
                                ShaderCompat.Buffer buffer, boolean initialize) {
        if (buffer == null) {
            return;
        }
        int width = buffer.width();
        int height = buffer.height();
        if (width <= 0 || height <= 0) {
            return;
        }
        Snapshot snapshot = matching(snapshots, slot, buffer, width, height);
        if (snapshot != null) {
            gpu.copy(snapshot.main, buffer.main(), width, height, buffer.format());
            if (buffer.alt() != 0) {
                gpu.copy(snapshot.alt, buffer.alt(), width, height, buffer.format());
            }
        } else if (initialize) {
            Vector4f color = buffer.clearColor() != null ? buffer.clearColor() : ShaderCompat.fogClearColor();
            gpu.clear(buffer.main(), buffer.format(), color);
            if (buffer.alt() != 0) {
                gpu.clear(buffer.alt(), buffer.format(), color);
            }
        } else {
            return;
        }
        if (buffer.mipmaps()) {
            // Shadow mip levels survive across passes too. Derive them from this view's level zero.
            gpu.mipmap(buffer.main());
        }
    }

    private static Snapshot matching(Map<Integer, Snapshot> snapshots, int slot, ShaderCompat.Buffer buffer,
                                     int width, int height) {
        if (snapshots == null) {
            return null;
        }
        Snapshot snapshot = snapshots.get(slot);
        if (snapshot != null && (snapshot.width != width || snapshot.height != height
                || !snapshot.format.equals(buffer.format()))) {
            snapshots.remove(slot);
            snapshot.delete();
            return null;
        }
        return snapshot;
    }

    void release(String view) {
        Map<Integer, Snapshot> snapshots = views.remove(view);
        if (snapshots != null) {
            snapshots.values().forEach(Snapshot::delete);
        }
    }

    void close() {
        for (Map<Integer, Snapshot> snapshots : views.values()) {
            snapshots.values().forEach(Snapshot::delete);
        }
        views.clear();
    }

    static void deleteFramebuffers() {
        if (readFbo != 0) {
            GlStateManager._glDeleteFramebuffers(readFbo);
            readFbo = 0;
        }
        if (drawFbo != 0) {
            GlStateManager._glDeleteFramebuffers(drawFbo);
            drawFbo = 0;
        }
    }

    private record Snapshot(int width, int height, ShaderCompat.Format format, int main, int alt) {
        void delete() {
            GlStateManager._deleteTexture(main);
            if (alt != 0) {
                GlStateManager._deleteTexture(alt);
            }
        }
    }

    /** Scratch FBOs are shared on the render thread. Restore independent read/draw bindings and any changed GL state. */
    private static final class Transfer implements AutoCloseable {
        private GLCapabilities caps;
        private int previousRead = -1;
        private int previousDraw = -1;
        private int previousTexture = -1;
        private int unpackBuffer = -1;
        private boolean scissor;
        private int colorMask = -1;

        Transfer open() {
            caps = GL.getCapabilities();
            previousRead = previousDraw = previousTexture = unpackBuffer = colorMask = -1;
            scissor = false;
            return this;
        }

        void beforeSnapshot() {
            if (caps.OpenGL42 || caps.GL_ARB_shader_image_load_store) {
                ARBShaderImageLoadStore.glMemoryBarrier(ARBShaderImageLoadStore.GL_TEXTURE_UPDATE_BARRIER_BIT
                        | ARBShaderImageLoadStore.GL_FRAMEBUFFER_BARRIER_BIT);
            }
        }

        int createTexture(ShaderCompat.Format format, int width, int height) {
            if (previousTexture == -1) {
                previousTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            }
            if (unpackBuffer == -1) {
                unpackBuffer = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
                if (unpackBuffer != 0) {
                    GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
                }
            }
            int texture = GlStateManager._genTexture();
            try {
                GlStateManager._bindTexture(texture);
                GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, format.internal(), width, height, 0,
                        format.external(), format.type(), (ByteBuffer) null);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
                return texture;
            } catch (RuntimeException | Error e) {
                GlStateManager._deleteTexture(texture);
                throw e;
            }
        }

        boolean copy(int source, int destination, int width, int height, ShaderCompat.Format format) {
            if ((caps.OpenGL43 || caps.GL_ARB_copy_image) && format.internal() != GL11.GL_RGBA) {
                ARBCopyImage.glCopyImageSubData(source, GL11.GL_TEXTURE_2D, 0, 0, 0, 0,
                        destination, GL11.GL_TEXTURE_2D, 0, 0, 0, 0, width, height, 1);
                return true;
            }
            if (previousRead == -1) {
                previousRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
                if (readFbo == 0) {
                    readFbo = GL30.glGenFramebuffers();
                    GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFbo);
                    GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
                } else {
                    GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFbo);
                }
            }
            bindDraw();
            attach(GL30.GL_READ_FRAMEBUFFER, source);
            attach(GL30.GL_DRAW_FRAMEBUFFER, destination);
            if (complete(GL30.GL_READ_FRAMEBUFFER) && complete(GL30.GL_DRAW_FRAMEBUFFER)) {
                GL30.glBlitFramebuffer(0, 0, width, height, 0, 0, width, height, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
                return true;
            }
            return false;
        }

        void clear(int texture, ShaderCompat.Format format, Vector4f color) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                if (caps.OpenGL44 || caps.GL_ARB_clear_texture) {
                    if (format.type() == GL11.GL_FLOAT) {
                        ARBClearTexture.glClearTexImage(texture, 0, format.external(), format.type(),
                                stack.floats(color.x, color.y, color.z, color.w));
                    } else {
                        ARBClearTexture.glClearTexImage(texture, 0, format.external(), format.type(),
                                stack.ints((int) color.x, (int) color.y, (int) color.z, (int) color.w));
                    }
                    return;
                }
                bindDraw();
                attach(GL30.GL_DRAW_FRAMEBUFFER, texture);
                if (!complete(GL30.GL_DRAW_FRAMEBUFFER)) {
                    return;
                }
                if (colorMask == -1) {
                    ByteBuffer mask = stack.malloc(4);
                    GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, mask);
                    colorMask = mask.get(0) | (mask.get(1) << 1) | (mask.get(2) << 2) | (mask.get(3) << 3);
                    GlStateManager._colorMask(true, true, true, true);
                }
                switch (format.type()) {
                    case GL11.GL_INT -> GL30.glClearBufferiv(GL11.GL_COLOR, 0,
                            stack.ints((int) color.x, (int) color.y, (int) color.z, (int) color.w));
                    case GL11.GL_UNSIGNED_INT -> GL30.glClearBufferuiv(GL11.GL_COLOR, 0,
                            stack.ints((int) color.x, (int) color.y, (int) color.z, (int) color.w));
                    default -> GL30.glClearBufferfv(GL11.GL_COLOR, 0, stack.floats(color.x, color.y, color.z, color.w));
                }
            }
        }

        void mipmap(int texture) {
            if (previousTexture == -1) {
                previousTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            }
            GlStateManager._bindTexture(texture);
            GL30.glGenerateMipmap(GL11.GL_TEXTURE_2D);
        }

        private void bindDraw() {
            if (previousDraw == -1) {
                previousDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
                scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
                if (scissor) {
                    GlStateManager._disableScissorTest();
                }
                if (drawFbo == 0) {
                    drawFbo = GL30.glGenFramebuffers();
                    GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFbo);
                    GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
                } else {
                    GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFbo);
                }
            }
        }

        private static void attach(int framebuffer, int texture) {
            GL30.glFramebufferTexture2D(framebuffer, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, texture, 0);
        }

        private static boolean complete(int framebuffer) {
            return GL30.glCheckFramebufferStatus(framebuffer) == GL30.GL_FRAMEBUFFER_COMPLETE;
        }

        @Override
        public void close() {
            if (previousRead != -1) {
                attach(GL30.GL_READ_FRAMEBUFFER, 0);
                GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previousRead);
            }
            if (previousDraw != -1) {
                attach(GL30.GL_DRAW_FRAMEBUFFER, 0);
                GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, previousDraw);
                if (scissor) {
                    GlStateManager._enableScissorTest();
                }
            }
            if (colorMask != -1) {
                GlStateManager._colorMask((colorMask & 1) != 0, (colorMask & 2) != 0,
                        (colorMask & 4) != 0, (colorMask & 8) != 0);
            }
            if (unpackBuffer > 0) {
                GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, unpackBuffer);
            }
            if (previousTexture != -1) {
                GlStateManager._bindTexture(previousTexture);
            }
        }
    }
}
