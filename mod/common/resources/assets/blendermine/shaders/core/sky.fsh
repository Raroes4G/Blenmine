#version 330
#extension GL_ARB_separate_shader_objects : require

// The World of a Blender scene as the sky (Ambiance.java): an equirectangular image as Cycles renders it, rows from the
// bottom. ModelViewMat: from the screen to the directions around the eyes; ColorModulator: the turn of the scene (cos, sin), how much of it.

#include <minecraft:dynamictransforms.glsl>

uniform sampler2D Sampler0;

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

void main() {
    vec4 p = ModelViewMat * vec4(texCoord * 2.0 - 1.0, 1e-4, 1.0);
    vec3 d = normalize(p.xyz / p.w);
    float c = ColorModulator.x, s = ColorModulator.y;
    vec3 r = vec3(d.x * c + d.z * s, d.y, -d.x * s + d.z * c); // into the axes of the scene
    vec3 b = vec3(r.x, -r.z, r.y); // Blender's
    float u = 0.5 - atan(b.y, b.x) / 6.28318531;
    float v = 0.5 + asin(clamp(b.z, -1.0, 1.0)) / 3.14159265;
    fragColor = vec4(textureLod(Sampler0, vec2(fract(u), v), 0.0).rgb, ColorModulator.z);
}
