#version 330
#extension GL_ARB_separate_shader_objects : require

// One of the six pictures around a place (Probes.java): its middle square, and how far each point is.
// ColorModulator: how much of the width counts, then what turns a depth into a distance (two numbers), and the kind of depth.

#include <minecraft:dynamictransforms.glsl>

uniform sampler2D Sampler0;
uniform sampler2D Sampler1;

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

void main() {
    vec2 at = texCoord * 2.0 - 1.0;
    vec2 uv = vec2(at.x * ColorModulator.x, at.y) * 0.5 + 0.5;
    float depth = texture(Sampler1, uv).r;
    float deep = ColorModulator.z / max((ColorModulator.w > 0.5 ? depth : depth * 2.0 - 1.0) + ColorModulator.y, 1e-6);
    float away = depth <= 0.0 ? 4000.0 : clamp(deep, 0.0, 4000.0) * length(vec3(at, 1.0));
    fragColor = vec4(texture(Sampler0, uv).rgb, away / (away + 16.0));
}
