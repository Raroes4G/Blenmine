#version 330
#extension GL_ARB_separate_shader_objects : require

// The six pictures around a place put together, as surfaces of each roughness mirror them.

#include <blendermine:probe.glsl>

uniform sampler2D Face0;
uniform sampler2D Face1;
uniform sampler2D Face2;
uniform sampler2D Face3;
uniform sampler2D Face4;
uniform sampler2D Face5;

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

// East, west, up, down, south, north; as Probes.java turns the eyes
vec4 seen(vec3 way) {
    vec3 a = abs(way);
    vec3 ahead = a.x >= a.y && a.x >= a.z ? vec3(sign(way.x), 0.0, 0.0) : a.y >= a.z ? vec3(0.0, sign(way.y), 0.0) : vec3(0.0, 0.0, sign(way.z));
    vec3 up = abs(ahead.y) > 0.5 ? vec3(0.0, 0.0, 1.0) : vec3(0.0, 1.0, 0.0);
    vec3 right = cross(ahead, up);
    vec2 uv = clamp(vec2(dot(way, right), dot(way, up)) / dot(way, ahead) * 0.5 + 0.5, 0.002, 0.998);
    vec4 found;
    if (ahead.x > 0.5) {
        found = textureLod(Face0, uv, 0.0);
    } else if (ahead.x < -0.5) {
        found = textureLod(Face1, uv, 0.0);
    } else if (ahead.y > 0.5) {
        found = textureLod(Face2, uv, 0.0);
    } else if (ahead.y < -0.5) {
        found = textureLod(Face3, uv, 0.0);
    } else if (ahead.z > 0.5) {
        found = textureLod(Face4, uv, 0.0);
    } else {
        found = textureLod(Face5, uv, 0.0);
    }
    return vec4(pow(found.rgb, vec3(2.2)), found.a);
}

void main() {
    vec2 at = texCoord * PROBE_SIZE;
    int band = -1;
    for (int i = 0; i < 6; i++) {
        vec2 inside = at - PROBE_BAND[i].xy;
#ifdef SHARP
        if (i > 0) {
            break;
        }
#endif
        band = min(inside.x, inside.y) >= 0.0 && max(inside.x, inside.y) < PROBE_BAND[i].z ? i : band;
    }
    if (band < 0) {
#ifdef SHARP
        discard;
#endif
        fragColor = vec4(0.0);
        return;
    }
    vec3 way = probe_way((at - PROBE_BAND[band].xy - 1.0) / (PROBE_BAND[band].z - 2.0) * 2.0 - 1.0);
    vec4 sum = vec4(0.0);
    if (band == 0) {
        sum = seen(way);
    } else { // the facets of a rough surface each mirror something else (GGX)
        float wide = PROBE_ROUGH[band] * PROBE_ROUGH[band];
        vec3 side = normalize(cross(abs(way.y) < 0.9 ? vec3(0.0, 1.0, 0.0) : vec3(1.0, 0.0, 0.0), way)), other = cross(way, side);
        float total = 0.0;
        int count = band < 3 ? 64 : 224; // the small ones look much wider
        for (int i = 0; i < count; i++) {
            float turn = float(i) * 2.39996323, share = (float(i) + 0.5) / float(count);
            float c = sqrt((1.0 - share) / (1.0 + (wide * wide - 1.0) * share)), s = sqrt(max(1.0 - c * c, 0.0));
            vec3 facet = way * c + (side * cos(turn) + other * sin(turn)) * s;
            vec3 to = facet * 2.0 * c - way;
            float weight = dot(to, way);
            if (weight > 0.0) {
                sum += seen(to) * weight;
                total += weight;
            }
        }
        sum /= max(total, 1e-4);
    }
    fragColor = vec4(pow(sum.rgb, vec3(1.0 / 2.2)), sum.a);
}
