#version 330
#extension GL_ARB_separate_shader_objects : require

// What glows (Blender's Glare, type Bloom or Fog Glow), or all of it for a Blur: a quarter of the picture.
// ColorModulator: threshold, smoothness, 1 for all of it.

#include <minecraft:dynamictransforms.glsl>

uniform sampler2D Sampler0;

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

void main() {
    vec3 color = texture(Sampler0, texCoord).rgb;
    if (ColorModulator.z > 0.5) {
        fragColor = vec4(color, 1.0);
        return;
    }
    float bright = max(color.r, max(color.g, color.b));
    float keep = smoothstep(ColorModulator.x - ColorModulator.y, ColorModulator.x + ColorModulator.y, bright);
    fragColor = vec4(color * keep, 1.0);
}
