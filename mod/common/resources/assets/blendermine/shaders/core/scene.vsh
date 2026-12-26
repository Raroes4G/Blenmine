#version 330
#extension GL_ARB_separate_shader_objects : require

// An object of a Blender scene. TextureMat places it (relative to the camera) and its last row, which is always
// 0 0 0 in such a matrix, carries the emission; ColorModulator is the base colour, ModelOffset the light (block, sky)
// where the light field says nothing, and the surface: roughness * 255, then the metal after the point.

#include <minecraft:light.glsl>
#include <minecraft:fog.glsl>
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>

layout(location = 0) in vec3 Position;
layout(location = 1) in vec2 UV0;
layout(location = 2) in vec4 Normal;
layout(location = 3) in vec4 Color;

layout(location = 0) out float sphericalVertexDistance;
layout(location = 1) out float cylindricalVertexDistance;
layout(location = 2) out vec4 backColor;
layout(location = 3) out vec4 frontColor;
layout(location = 4) out vec3 emission;
layout(location = 5) out vec2 texCoord0;
layout(location = 6) out vec3 surfaceNormal;
layout(location = 7) out vec3 fromEyes;

void main() {
    vec3 pos = (TextureMat * vec4(Position, 1.0)).xyz;
    gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0);
    sphericalVertexDistance = fog_spherical_distance(pos);
    cylindricalVertexDistance = fog_cylindrical_distance(pos);

    // Normals under any scale, mirrors included
    mat3 m = mat3(TextureMat);
    mat3 cofactor = mat3(cross(m[1], m[2]), cross(m[2], m[0]), cross(m[0], m[1]));
    float side = dot(m[0], cofactor[0]) < 0.0 ? -1.0 : 1.0;
    vec3 normal = normalize(cofactor * Normal.xyz * side + vec3(0.0, 1e-12, 0.0));
    vec2 light = minecraft_compute_light(Light0_Direction, Light1_Direction, normal);
    surfaceNormal = normal;
    fromEyes = pos;
    vec4 color = Color * ColorModulator;
    color.a = Color.a * ColorModulator.a;
    frontColor = minecraft_mix_light_separate(light * side, color);
    backColor = minecraft_mix_light_separate(-light * side, color);

    emission = vec3(TextureMat[0][3], TextureMat[1][3], TextureMat[2][3]);
    texCoord0 = UV0;
}
