#version 120

// lane composite blit fragment shader (1.12.2 / GLSL 1.20).
// Same semantics as 1.20.1 ic_lane_blit.fsh: ignore lane texture alpha,
// output alpha = opacity * coverage.

uniform sampler2D Sampler0;
uniform vec4 ColorModulator;

uniform float MaskShape;      // 0 = full / 1 = rect / 2 = circle
uniform vec2 MaskCenter;      // window center (physical px, top-left origin)
uniform vec2 MaskHalfSize;    // rect half width / height (physical px)
uniform float MaskRadius;     // circle radius (physical px)
uniform vec2 ScreenSize;      // main framebuffer size (physical px)

varying vec2 texCoord0;

void main() {
    vec3 rgb = texture2D(Sampler0, texCoord0).rgb;

    float coverage = 1.0;
    if (MaskShape > 0.5) {
        vec2 screenPos = vec2(gl_FragCoord.x, ScreenSize.y - gl_FragCoord.y);
        if (MaskShape < 1.5) {
            vec2 d = abs(screenPos - MaskCenter);
            coverage = (d.x <= MaskHalfSize.x && d.y <= MaskHalfSize.y) ? 1.0 : 0.0;
        } else {
            coverage = (length(screenPos - MaskCenter) <= MaskRadius) ? 1.0 : 0.0;
        }
    }

    gl_FragColor = vec4(rgb * ColorModulator.rgb, ColorModulator.a * coverage);
}
