#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:fog.glsl>
#include <minecraft:dynamictransforms.glsl>

uniform sampler2D Sampler0;

layout(location = 0) in float sphericalVertexDistance;
layout(location = 1) in float cylindricalVertexDistance;
layout(location = 2) in vec2 texCoord0;

layout(location = 0) out vec4 fragColor;

void main() {
    // outside of the picture there is nothing: the edge of a screen does not repeat it
    vec2 inside = step(vec2(-0.001), texCoord0) * step(texCoord0, vec2(1.001));
    vec3 color = texture(Sampler0, clamp(texCoord0, 0.0, 1.0)).rgb * ColorModulator.rgb * inside.x * inside.y;
    fragColor = apply_fog(vec4(color, 1.0), sphericalVertexDistance, cylindricalVertexDistance, FogEnvironmentalStart, FogEnvironmentalEnd,
            FogRenderDistanceStart, FogRenderDistanceEnd, FogColor);
}
