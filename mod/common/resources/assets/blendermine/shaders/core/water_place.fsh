#version 330
#extension GL_ARB_separate_shader_objects : require

// Where the water is: the picture of Blender goes over it. Farther than Blender sees, this is what one looks at: its colour,
// and the sky in it.

#include <minecraft:fog.glsl>
#include <blendermine:water.glsl>

layout(location = 0) in vec3 place;
layout(location = 2) in vec4 tint;
layout(location = 3) in vec4 normal;
layout(location = 4) in vec4 light;
layout(location = 6) in vec4 room;

layout(location = 0) out vec4 fragColor;

void main() {
    if (!wet(place, room, normal.xyz, SkyUp.a > 0.5)) {
        discard;
    }
    vec3 eye = normalize(place), n = abs(normal.y) > 0.5 ? normalize(vec3(-waves(place.xz).yz * tint.a, 1.0).xzy) : normalize(normal.xyz);
    float day = mix(0.15, 1.0, Sun.w) * min(light.y * 255.0 / 240.0, 1.0);
    vec3 color = mix(mix(tint.rgb, Tint.rgb, Tint.a) * 0.62 * day, SkyLow.rgb, 0.02 + 0.98 * pow(1.0 - clamp(abs(dot(eye, n)), 0.0, 1.0), 5.0));
    fragColor = apply_fog(vec4(color, 1.0), fog_spherical_distance(place), fog_cylindrical_distance(place), FogEnvironmentalStart, FogEnvironmentalEnd,
            FogRenderDistanceStart, FogRenderDistanceEnd, FogColor);
}
