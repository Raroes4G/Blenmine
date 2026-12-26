#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:light.glsl>
#include <minecraft:fog.glsl>
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:globals.glsl>

uniform sampler2D Sampler0;
// Roughness in red, metal in green; white when the numbers say it all
uniform sampler2D Sampler1;
// The colours of the light of the game
uniform sampler2D Sampler2;
// The light of the blocks around (see LightField.java). First row: the corner of the box in the world, then how many
// cells and how large; below, the cells: light of the lamps, light of the sky, and how open they are in alpha.
uniform sampler2D LightField;

layout(location = 0) in float sphericalVertexDistance;
layout(location = 1) in float cylindricalVertexDistance;
layout(location = 2) in vec4 backColor;
layout(location = 3) in vec4 frontColor;
layout(location = 4) in vec3 emission;
layout(location = 5) in vec2 texCoord0;
layout(location = 6) in vec3 surfaceNormal;
layout(location = 7) in vec3 fromEyes;

layout(location = 0) out vec4 fragColor;

int whole(int i) {
    ivec4 b = ivec4(texelFetch(LightField, ivec2(i, 0), 0) * 255.0 + 0.5);
    return b.r | b.g << 8 | b.b << 16 | b.a << 24;
}

// Lamps and sky, from 0 to 1, where this pixel is: between the cells around it, on the side that is seen.
vec2 light(vec3 normal) {
    vec2 alone = ModelOffset.xy / 240.0;
    ivec4 size = ivec4(texelFetch(LightField, ivec2(3, 0), 0) * 255.0 + 0.5);
    if (size.w == 0) {
        return alone;
    }
    vec3 at = vec3(CameraBlockPos - ivec3(whole(0), whole(1), whole(2))) + (fromEyes + normal * 0.5 - CameraOffset);
    at = at / float(size.w) - 0.5;
    ivec3 cell = ivec3(floor(at));
    vec3 part = at - vec3(cell);
    vec2 sum = vec2(0.0);
    float total = 0.0;
    for (int i = 0; i < 8; i++) {
        ivec3 corner = ivec3(i & 1, i >> 1 & 1, i >> 2);
        ivec3 c = clamp(cell + corner, ivec3(0), size.xyz - 1);
        vec4 found = texelFetch(LightField, ivec2(c.y * size.x + c.x, c.z + 1), 0);
        vec3 near = mix(1.0 - part, part, vec3(corner));
        float weight = near.x * near.y * near.z * found.a;
        sum += found.rg * weight;
        total += weight;
    }
    return total > 0.02 ? sum / total : alone;
}

// What a shiny surface reflects: the sky of the moment, the ground, and two lights. The less rough, the sharper.
vec3 reflection(vec3 base, float metal, float rough, vec3 eye, vec3 normal, vec3 lightColor) {
    vec3 mirror = reflect(eye, normal);
    vec3 sky = mix(FogColor.rgb, FogColor.rgb * vec3(0.78, 0.88, 1.05), smoothstep(0.0, 0.8, mirror.y));
    vec3 ground = FogColor.rgb * vec3(0.45, 0.42, 0.36);
    float blur = 0.04 + rough * 0.9;
    vec3 around = mix(ground, sky, smoothstep(-blur, blur, mirror.y));
    float sharp = mix(400.0, 6.0, sqrt(rough));
    float shine = pow(max(dot(mirror, normalize(Light0_Direction)), 0.0), sharp) + 0.5 * pow(max(dot(mirror, normalize(Light1_Direction)), 0.0), sharp);
    vec3 facing = mix(vec3(0.04), base, metal);
    vec3 fresnel = facing + (max(vec3(1.0 - rough), facing) - facing) * pow(1.0 - max(dot(-eye, normal), 0.0), 5.0);
    return (around * mix(1.0, 0.75, rough) + shine * (1.0 - rough) * 1.5) * fresnel * lightColor;
}

void main() {
    vec3 eye = normalize(fromEyes);
    vec3 normal = normalize(surfaceNormal);
    normal = dot(normal, eye) > 0.0 ? -normal : normal;
    vec3 lightColor = texture(Sampler2, light(normal) * 15.0 / 16.0 + 0.5 / 16.0).rgb;
    vec4 image = texture(Sampler0, texCoord0);
    vec4 color = image * (dot(surfaceNormal, eye) <= 0.0 ? frontColor : backColor); // the side of the curve, not of the triangle
    color.rgb *= lightColor;
#ifdef BLEND
    if (color.a < 0.05) {
        discard;
    }
#else
    if (ColorModulator.a > 1.5 && image.a < 0.5) { // cut out
        discard;
    }
    color.a = 1.0;
#endif
    if (ModelOffset.z < 0.0) { // what it mirrors comes later: see surface.fsh
        fragColor = apply_fog(color, sphericalVertexDistance, cylindricalVertexDistance, FogEnvironmentalStart, FogEnvironmentalEnd,
                FogRenderDistanceStart, FogRenderDistanceEnd, FogColor);
        return;
    }
    vec2 surface = texture(Sampler1, texCoord0).rg;
    float rough = floor(ModelOffset.z) / 255.0 * surface.r, metal = fract(ModelOffset.z) / 0.99 * surface.g;
    vec3 base = image.rgb * ColorModulator.rgb;
    color.rgb = color.rgb * (1.0 - metal) + reflection(base, metal, rough, eye, normal, lightColor);
    color.rgb = min(color.rgb + emission, vec3(1.0));
    fragColor = apply_fog(color, sphericalVertexDistance, cylindricalVertexDistance, FogEnvironmentalStart, FogEnvironmentalEnd,
            FogRenderDistanceStart, FogRenderDistanceEnd, FogColor);
}
