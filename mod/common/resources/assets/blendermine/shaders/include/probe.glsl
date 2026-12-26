// What is around an object, all in one image (Probes.java): the directions are unfolded in a square, once for each
// roughness, the rougher the smaller. Colours as on a screen; alpha, how far it was: d / (d + 16).

const vec2 PROBE_SIZE = vec2(512.0, 896.0);
const float PROBE_ROUGH[6] = float[6](0.0, 0.1, 0.2, 0.35, 0.6, 1.0);
const vec3 PROBE_BAND[6] = vec3[6](vec3(0.0, 0.0, 512.0), vec3(0.0, 512.0, 256.0), vec3(256.0, 512.0, 256.0), vec3(0.0, 768.0, 128.0),
        vec3(128.0, 768.0, 128.0), vec3(256.0, 768.0, 128.0));

vec2 probe_fold(vec2 v) {
    return (1.0 - abs(v.yx)) * vec2(v.x >= 0.0 ? 1.0 : -1.0, v.y >= 0.0 ? 1.0 : -1.0);
}

vec2 probe_unfold(vec3 way) {
    vec3 n = way / (abs(way.x) + abs(way.y) + abs(way.z));
    return n.y >= 0.0 ? n.xz : probe_fold(n.xz);
}

// A little outside of the square too: the other side of its edge
vec3 probe_way(vec2 at) {
    if (abs(at.x) > 1.0) {
        at = vec2(sign(at.x) * 2.0 - at.x, -at.y);
    }
    if (abs(at.y) > 1.0) {
        at = vec2(-at.x, sign(at.y) * 2.0 - at.y);
    }
    float up = 1.0 - abs(at.x) - abs(at.y);
    return normalize(up >= 0.0 ? vec3(at.x, up, at.y) : vec3(probe_fold(at).x, up, probe_fold(at).y));
}

vec4 probe_band(sampler2D map, vec3 way, int i) {
    vec2 at = probe_unfold(way) * 0.5 + 0.5;
    return textureLod(map, (PROBE_BAND[i].xy + 1.0 + at * (PROBE_BAND[i].z - 2.0)) / PROBE_SIZE, 0.0);
}

vec4 probe_read(sampler2D map, vec3 way, float rough) {
    int i = 0;
    while (i < 4 && rough > PROBE_ROUGH[i + 1]) {
        i++;
    }
    float part = clamp((rough - PROBE_ROUGH[i]) / (PROBE_ROUGH[i + 1] - PROBE_ROUGH[i]), 0.0, 1.0);
    return mix(probe_band(map, way, i), probe_band(map, way, i + 1), part);
}
