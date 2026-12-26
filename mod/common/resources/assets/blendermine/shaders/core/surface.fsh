#version 330
#extension GL_ARB_separate_shader_objects : require

// The material of a Blender object, live (Surfaces.java): what it mirrors, its roughness, metal, ambient occlusion, relief,
// coat, sheen and glow. With OVER, on an object that the game, or a shader pack, has just drawn with its plain colour and
// light, which are read again from the picture (CORNERS: just before, how dark its corners are); otherwise all of it: what one sees through, bent if it is glass.

#include <minecraft:light.glsl>
#include <minecraft:fog.glsl>
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:globals.glsl>
#include <minecraft:projection.glsl>
#include <blendermine:probe.glsl>

uniform sampler2D Sampler0; // colour, opacity
uniform sampler2D Sampler1; // roughness, metal, ambient occlusion, thickness of the film
uniform sampler2D Sampler2; // the colours of the light of the game
uniform sampler2D LightField; // see scene.fsh
uniform sampler2D ReliefMap;
uniform sampler2D GlowMap;
uniform sampler2D ProbeMap;
uniform sampler2D SceneColor;
uniform sampler2D Corners;
uniform sampler2D SceneDepth; // 0 where there is only the sky
uniform sampler2D Mask;  // of a mix of shaders: the colour of all of them together, and how much there is of this one
uniform sampler2D Under; // the picture with the shaders of the mix that came before this one
uniform sampler2D Crowd; // the creatures around, each as an object sees it (Crowd.java)

layout(std140) uniform Around {
    mat4 ToWorld;
    vec4 Sun;       // where it is; how strong
    vec4 SunLight;  // its colour; 1 when a shader pack drew the picture
    vec4 SkyUp;     // colour; how dark the corners are
    vec4 SkyLow;    // colour; 1 for a small picture, that does with less
    vec4 LampAt[4]; // around the eyes; how far it shines, 0 for none
    vec4 LampLight[4];
    vec4 CrowdAt[8]; // the middle of the picture of a creature, around the eyes; for which probe it is, 0 for none
    vec4 CrowdSide[8];
    vec4 CrowdUp[8];
};

layout(std140) uniform Surface {
    vec4 Shine;     // the light it gives; how strong its relief is
    vec4 Mirror;    // the colour of what it mirrors; how much, from the front
    vec4 Body;      // ambient occlusion, how much it bends light, glass, how deep light goes in it
    vec4 Coat;      // colour, how much
    vec4 Sheen;     // colour, how much
    vec4 Kind;      // roughness of the coat; 1 with an image of relief; 1 with one of glow; 0 solid, 1 seen through, 2 cut out
    vec4 Probe;     // the place that ProbeMap was seen from, around the eyes; 1 if there is one
    vec4 Place;     // how much of the sun it gets, how thick it is, roughness, metal
    vec4 Grain;     // brushed metal: the axis it goes around (none: along the image); how wide a spot is, 1 if it is round
    vec4 GrainAt;   // the middle of the object, around the eyes; how much it is turned
    vec4 Film;      // the film on it: how thick, in nanometres; how much it bends light
    vec4 Layer;     // one shader of a mix: how much of it; 0 alone, 1 the first, 2 the next ones; 1 with an image of that; which probe it uses
    vec4 Plain;     // the colour of all of them together
};

layout(location = 0) in float sphericalVertexDistance;
layout(location = 1) in float cylindricalVertexDistance;
layout(location = 2) in vec4 backColor;
layout(location = 3) in vec4 frontColor;
layout(location = 4) in vec3 emission;
layout(location = 5) in vec2 texCoord0;
layout(location = 6) in vec3 surfaceNormal;
layout(location = 7) in vec3 fromEyes;

layout(location = 0) out vec4 fragColor;

vec3 linear(vec3 c) {
    return pow(max(c, vec3(0.0)), vec3(2.2));
}

int whole(int i) {
    ivec4 b = ivec4(texelFetch(LightField, ivec2(i, 0), 0) * 255.0 + 0.5);
    return b.r | b.g << 8 | b.b << 16 | b.a << 24;
}

// As in scene.fsh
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

// What is on the screen there, around the eyes
vec3 placeAt(vec2 uv, float depth) {
    vec4 p = ToWorld * vec4(uv * 2.0 - 1.0, depth, 1.0);
    return p.xyz / p.w;
}

// The relief of an image, with no tangent sent: the slopes of the UV on the screen say how it lies
vec3 bump(vec3 normal, vec3 eye) {
    vec3 px = dFdx(fromEyes), py = dFdy(fromEyes);
    vec2 ux = dFdx(texCoord0), uy = dFdy(texCoord0);
    if (Kind.y < 0.5) {
        return normal;
    }
    vec3 crossY = cross(py, normal), crossX = cross(normal, px);
    vec3 across = crossY * ux.x + crossX * uy.x, up = crossY * ux.y + crossX * uy.y;
    float most = max(dot(across, across), dot(up, up));
    if (most < 1e-20) {
        return normal;
    }
    vec3 n = texture(ReliefMap, texCoord0).xyz * 2.0 - 1.0;
    n = vec3(n.xy * Shine.w, mix(1.0, n.z, clamp(Shine.w, 0.0, 1.0)));
    vec3 made = normalize((across * n.x + up * n.y) * inversesqrt(most) + normal * max(n.z, 0.02));
    return normalize(made - eye * max(dot(made, eye) + 0.02, 0.0)); // a slope that looks away still shows its side
}

const int TURNS[16] = int[16](0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5);

// How much of what is around is hidden by what stands near it on the screen
float corners(vec3 normal) {
    float depth = length(fromEyes), reach = 0.8;
    vec4 clip = ProjMat * ModelViewMat * vec4(fromEyes, 1.0);
    vec2 uv = clip.xy / clip.w * 0.5 + 0.5;
    float wide = clamp(reach * abs(ProjMat[1][1]) / max(clip.w, 0.05) * 0.5, 0.004, 0.22);
    // sixteen pixels in a square each look in other directions: calm() puts them together
    ivec2 cell = ivec2(gl_FragCoord.xy) & 3;
    float turn = float(TURNS[cell.y * 4 + cell.x]) / 16.0;
    float hidden = 0.0;
    const int COUNT = 11;
    for (int i = 0; i < COUNT; i++) {
        float far = wide * (float(i) + 0.15 + fract(turn * 7.0) * 0.85) / float(COUNT), angle = turn * 6.2831853 + float(i) * 2.39996323;
        vec2 at = uv + vec2(cos(angle) * ScreenSize.y / ScreenSize.x, sin(angle)) * far;
        if (min(at.x, at.y) <= 0.0 || max(at.x, at.y) >= 1.0) {
            continue;
        }
        float there = textureLod(SceneDepth, at, 0.0).r;
        if (there <= 0.0) {
            continue;
        }
        vec3 to = placeAt(at, there) - fromEyes;
        float gone = length(to);
        hidden += max(dot(to / max(gone, 1e-4), normal) - 0.08, 0.0) * (1.0 - smoothstep(reach * 0.35, reach, gone)) * smoothstep(0.0, 0.004 * depth, gone);
    }
    return clamp(1.0 - hidden * 2.6 / float(COUNT), 0.0, 1.0);
}

// What the pass before (CORNERS) found, over the sixteen directions, on this side of this object only
float calm(vec3 normal) {
    ivec2 here = ivec2(gl_FragCoord.xy), most = textureSize(Corners, 0) - 1;
    float sum = 0.0, total = 0.0;
    for (int i = 0; i < 16; i++) {
        vec4 found = texelFetch(Corners, clamp(here + ivec2((i & 3) - 2, (i >> 2) - 2), ivec2(0), most), 0);
        vec2 other = abs(found.gb * 2.0 - 1.0 - normal.xz);
        float weight = found.a * (1.0 - smoothstep(0.05, 0.2, max(other.x, other.y))) + 1e-5;
        sum += found.r * weight;
        total += weight;
    }
    return sum / total;
}

// The creatures in that direction, over what is behind them. They stand in the world as flat pictures.
vec3 crowd(vec3 way, float rough, vec3 behind, float far) {
    for (int i = 0; i < 8; i++) {
        if (CrowdAt[i].w < 0.5 || abs(CrowdAt[i].w - Layer.w) > 0.5) {
            continue;
        }
        vec3 side = CrowdSide[i].xyz, up = CrowdUp[i].xyz, n = normalize(cross(side, up)), to = CrowdAt[i].xyz - fromEyes;
        float down = dot(way, n), size = dot(side, side);
        if (abs(down) < 1e-4) {
            continue;
        }
        float t = dot(to, n) / down;
        if (t < 0.02 || t > far * 1.2 + 0.6) {
            continue; // behind, or a wall is before it
        }
        vec3 hit = way * t - to;
        vec2 at = vec2(dot(hit, side), dot(hit, up)) / size;
        float blur = min(rough * rough * 0.8 * t / sqrt(size), 3.0);
        if (max(abs(at.x), abs(at.y)) > 1.0 + blur) {
            continue;
        }
        vec2 corner = vec2(float(i & 3), float(i >> 2));
        vec4 sum = vec4(0.0);
        int count = blur < 0.02 ? 1 : 12;
        for (int k = 0; k < count; k++) {
            float angle = float(k) * 2.39996323 + fract(52.9829189 * fract(dot(floor(gl_FragCoord.xy), vec2(0.06711056, 0.00583715)))) * 6.2831853;
            vec2 uv = at + (count == 1 ? vec2(0.0) : vec2(cos(angle), sin(angle)) * blur * sqrt((float(k) + 0.5) / float(count)));
            if (max(abs(uv.x), abs(uv.y)) < 0.985) {
                vec4 found = textureLod(Crowd, (corner + uv * 0.5 + 0.5) / vec2(4.0, 2.0), 0.0);
                sum += vec4(linear(found.rgb), 1.0) * found.a;
            }
        }
        behind = behind * (1.0 - sum.a / float(count)) + sum.rgb / float(count);
    }
    return behind;
}

// What is around, in that direction, as a surface of this roughness mirrors it
vec3 around(vec3 way, float rough, vec3 lightColor) {
    if (Probe.w > 0.5) {
        vec3 from = fromEyes - Probe.xyz, to = way;
        if (Probe.w > 1.5 && rough < 0.2) { // a round mirror: along the ray, where it goes behind what was seen from its middle
            float near = 0.0, far = 0.15 + length(from) * 0.1;
            for (int i = 0; i < 22; i++) {
                vec3 p = from + way * far;
                float a = probe_band(ProbeMap, p, 0).a;
                if (length(p) > 16.0 * a / max(1.0 - a, 0.004) || far > 3000.0) {
                    break;
                }
                near = far;
                far *= i < 12 ? 1.35 : 2.0;
            }
            for (int i = 0; i < 6; i++) {
                float half_ = (near + far) * 0.5;
                vec3 p = from + way * half_;
                float a = probe_band(ProbeMap, p, 0).a;
                if (length(p) > 16.0 * a / max(1.0 - a, 0.004)) {
                    far = half_;
                } else {
                    near = half_;
                }
            }
            vec4 hit = probe_read(ProbeMap, normalize(from + way * far), rough);
            return crowd(way, rough, linear(hit.rgb), far);
        }
        for (int i = 0; i < 2; i++) { // it was not seen from here: what is near lies elsewhere
            float a = probe_read(ProbeMap, to, rough).a;
            to = normalize(from + way * (16.0 * a / max(1.0 - a, 0.004)));
        }
        vec4 there = probe_read(ProbeMap, to, rough);
        return crowd(way, rough, linear(there.rgb), 16.0 * there.a / max(1.0 - there.a, 0.004));
    }
    float blur = 0.04 + rough * 0.9;
    vec3 sky = mix(SkyLow.rgb, SkyUp.rgb, smoothstep(0.0, 0.8, way.y));
    vec3 ground = SkyLow.rgb * vec3(0.45, 0.42, 0.36);
    return linear(mix(ground, sky, smoothstep(-blur, blur, way.y)) * lightColor);
}

// How much of it is mirrored, over all the facets of the surface: a part of its own colour, and a part without colour
vec2 share(float rough, float facing) {
    vec4 r = rough * vec4(-1.0, -0.0275, -0.572, 0.022) + vec4(1.0, 0.0425, 1.04, -0.04);
    float a = min(r.x * r.x, exp2(-9.28 * facing)) * r.x + r.y;
    return vec2(-1.04, 1.04) * a + r.zw;
}

// Along the scratches of a brushed surface; w: 1 if it is one
vec4 grain(vec3 normal, vec3 px, vec3 py, vec2 ux, vec2 uy) {
    if (abs(Grain.w - 1.0) < 1e-3) {
        return vec4(0.0);
    }
    vec3 along = dot(Grain.xyz, Grain.xyz) > 0.5 ? cross(Grain.xyz, fromEyes - GrainAt.xyz) : cross(py, normal) * ux.x + cross(normal, px) * uy.x;
    along -= normal * dot(along, normal);
    float size = dot(along, along);
    if (size < 1e-14) {
        return vec4(0.0);
    }
    along *= inversesqrt(size);
    along = along * cos(GrainAt.w) + cross(normal, along) * sin(GrainAt.w);
    if (Grain.w > 1.0) { // the long side is the other one
        along = cross(normal, along);
    }
    return vec4(along, 1.0);
}

// The same as spot(), longer than wide
vec3 streak(vec3 normal, vec3 eye, vec3 to, float rough, vec3 own, vec3 along) {
    float n = dot(normal, to), v = max(dot(normal, -eye), 0.02);
    if (n <= 0.0) {
        return vec3(0.0);
    }
    vec3 across = cross(normal, along), middle = normalize(to - eye);
    float a = max(rough * rough, 0.004), thin = min(Grain.w, 1.0 / Grain.w), ax = min(a / thin, 1.5), ay = max(a * thin, 0.0015);
    vec3 h = vec3(dot(middle, along) / ax, dot(middle, across) / ay, dot(middle, normal));
    float d = dot(h, h);
    float shape = 1.0 / (3.14159265 * ax * ay * d * d);
    shape *= 0.5 / max(n * length(vec3(ax * dot(eye, along), ay * dot(eye, across), v)) + v * length(vec3(ax * dot(to, along), ay * dot(to, across), n)), 1e-4);
    vec3 fresnel = own + (clamp(own.g * 50.0, 0.0, 1.0) - own) * pow(1.0 - max(dot(to, middle), 0.0), 5.0);
    return fresnel * min(shape * n, 60.0);
}

// What a brushed surface mirrors: drawn out along its scratches' facets
vec3 brushed(vec3 normal, vec3 eye, float rough, vec3 lightColor, vec3 along) {
    const float AT[4] = float[4](0.3, 0.7, 1.25, 2.1);
    const float MUCH[4] = float[4](0.28, 0.2, 0.13, 0.08);
    float a = max(rough * rough, 0.004), thin = min(Grain.w, 1.0 / Grain.w), wide = min(a / thin, 1.5), fine = sqrt(max(a * thin, wide * 0.16));
    vec3 sum = around(reflect(eye, normal), fine, lightColor) * 0.32;
    float total = 0.32;
    for (int i = 0; i < 8; i++) {
        vec3 facet = normalize(normal + along * (wide * AT[i >> 1] * ((i & 1) == 0 ? 1.0 : -1.0)));
        vec3 way = reflect(eye, facet);
        float weight = MUCH[i >> 1] * clamp(dot(way, normal) * 4.0, 0.0, 1.0) * clamp(dot(facet, -eye) * 4.0, 0.0, 1.0);
        if (weight > 0.0) {
            sum += around(way, fine, lightColor) * weight;
            total += weight;
        }
    }
    return sum / total;
}

// A film as thin as a soap bubble: the colours that its two sides leave of what is mirrored. After L. Belcour and P. Barla,
// "A Practical Extension to Microfacet Theory for the Modeling of Varying Iridescence", as Cycles does.
vec3 waves(float path, vec3 shift) {
    float phase = 6.2831853 * path * 1e-9;
    vec3 xyz = vec3(5.4856e-13, 4.4201e-13, 5.2481e-13) * sqrt(6.2831853 * vec3(4.3278e9, 9.3046e9, 6.6121e9))
            * cos(vec3(1.6810e6, 1.7953e6, 2.2084e6) * phase + shift) * exp(-phase * phase * vec3(4.3278e9, 9.3046e9, 6.6121e9));
    xyz.x += 9.7470e-14 * sqrt(6.2831853 * 4.5282e9) * cos(2.2399e6 * phase + shift.x) * exp(-4.5282e9 * phase * phase);
    xyz /= 1.0685e-7;
    return vec3(dot(xyz, vec3(3.2404542, -1.5371385, -0.4985314)), dot(xyz, vec3(-0.9692660, 1.8760108, 0.0415560)), dot(xyz, vec3(0.0556434, -0.2040259, 1.0572252)));
}

vec3 film(float thick, vec3 own, float facing) {
    float ior = mix(1.0, Film.y, smoothstep(0.0, 1.0, thick));
    float inside = 1.0 - (1.0 - facing * facing) / (ior * ior);
    if (inside < 0.0 || ior < 1.001) {
        return own;
    }
    float c = sqrt(inside), first = (ior - 1.0) / (ior + 1.0);
    float r12 = first * first + (1.0 - first * first) * pow(1.0 - facing, 5.0), t = 1.0 - r12;
    vec3 root = sqrt(clamp(own, 0.0, 0.9999)), under = (1.0 + root) / (1.0 - root), second = (under - ior) / (under + ior);
    vec3 r23 = second * second + (1.0 - second * second) * pow(1.0 - c, 5.0);
    vec3 shift = vec3(3.14159265) + mix(vec3(0.0), vec3(3.14159265), vec3(lessThan(under, vec3(ior))));
    float path = 2.0 * ior * thick * c;
    vec3 both = clamp(r12 * r23, 1e-5, 0.9999), once = sqrt(both), s = t * t * r23 / (1.0 - both);
    vec3 sum = r12 + s, more = s - t;
    for (int m = 1; m <= 2; m++) {
        more *= once;
        sum += more * 2.0 * waves(float(m) * path, float(m) * shift);
    }
    float edge = pow(1.0 - facing, 5.0); // as seen from the front: share() adds the edges
    return clamp((clamp(sum, 0.0, 1.0) - edge) / max(1.0 - edge, 0.02), 0.0, 1.0);
}

// The bright spot of a light
vec3 spot(vec3 normal, vec3 eye, vec3 to, float rough, vec3 own) {
    float n = dot(normal, to);
    if (n <= 0.0) {
        return vec3(0.0);
    }
    vec3 middle = normalize(to - eye);
    float a = max(rough * rough, 0.004), h = max(dot(normal, middle), 0.0), v = max(dot(normal, -eye), 0.02);
    float d = h * h * (a * a - 1.0) + 1.0, k = a * 0.5;
    float shape = a * a / (3.14159265 * d * d) / (4.0 * (v * (1.0 - k) + k) * (n * (1.0 - k) + k));
    vec3 fresnel = own + (clamp(own.g * 50.0, 0.0, 1.0) - own) * pow(1.0 - max(dot(to, middle), 0.0), 5.0);
    return fresnel * min(shape * n, 60.0);
}

vec3 bright(vec3 normal, vec3 eye, vec3 to, float rough, vec3 own, vec4 along) {
    return along.w > 0.5 ? streak(normal, eye, to, rough, own, along.xyz) : spot(normal, eye, to, rough, own);
}

vec3 lamps(vec3 normal, vec3 eye, float rough, vec3 own, float open, vec4 along) {
    vec3 sum = vec3(0.0);
    if (Sun.w * Place.x * open > 0.0) {
        sum += bright(normal, eye, Sun.xyz, rough, own, along) * SunLight.rgb * Sun.w * Place.x * open;
    }
    for (int i = 0; i < 4; i++) {
        if (LampAt[i].w > 0.0) {
            vec3 to = LampAt[i].xyz - fromEyes;
            float gone = length(to), near = max(1.0 - gone / LampAt[i].w, 0.0);
            if (near > 0.0) {
                sum += bright(normal, eye, to / max(gone, 1e-3), rough, own, along) * LampLight[i].rgb * near * near;
            }
        }
    }
    return sum;
}

// The light of the picture on a side of the object: only how it changes from one side to another matters
float lit(vec3 normal) {
    float plain = SunLight.w > 0.5 ? 0.45 + 0.55 * max(dot(normal, Sun.xyz), 0.0) * Sun.w * Place.x + 0.12 * normal.y
            : min((max(dot(Light0_Direction, normal), 0.0) + max(dot(Light1_Direction, normal), 0.0)) * MINECRAFT_LIGHT_POWER + MINECRAFT_AMBIENT_LIGHT, 1.0);
    return mix(plain, 0.8, clamp(Body.w, 0.0, 1.0) * 0.6);
}

// What is behind glass, bent; the rougher, the more blurred
vec3 through(vec3 normal, vec3 eye, float rough) {
    vec3 bent = refract(eye, normal, 1.0 / max(Body.y, 1.0001));
    vec4 clip = ProjMat * ModelViewMat * vec4(fromEyes + bent * Place.y, 1.0);
    vec2 straight = gl_FragCoord.xy / ScreenSize;
    vec2 uv = clip.w > 0.05 ? clip.xy / clip.w * 0.5 + 0.5 : straight;
    uv = clamp(uv, vec2(0.002), vec2(0.998));
    float there = textureLod(SceneDepth, uv, 0.0).r;
    if (there > gl_FragCoord.z) { // that is in front of the glass
        uv = straight;
    }
    if (rough < 0.02) {
        return linear(textureLod(SceneColor, uv, 0.0).rgb);
    }
    float wide = rough * 0.16 * min(abs(ProjMat[1][1]) * Place.y / max(clip.w, 0.1), 1.5);
    float turn = fract(52.9829189 * fract(dot(floor(gl_FragCoord.xy), vec2(0.06711056, 0.00583715)))) * 6.2831853;
    vec3 sum = vec3(0.0);
    for (int i = 0; i < 20; i++) {
        float far = wide * sqrt((float(i) + 0.5) / 20.0), angle = turn + float(i) * 2.39996323;
        sum += linear(textureLod(SceneColor, clamp(uv + vec2(cos(angle) * ScreenSize.y / ScreenSize.x, sin(angle)) * far, vec2(0.002), vec2(0.998)), 0.0).rgb);
    }
    return sum / 20.0;
}

void main() {
    vec3 eye = normalize(fromEyes);
    vec3 smoothNormal = normalize(surfaceNormal);
    smoothNormal = dot(smoothNormal, eye) > 0.0 ? -smoothNormal : smoothNormal;
    vec3 normal = bump(smoothNormal, eye);
    vec4 along = grain(normal, dFdx(fromEyes), dFdy(fromEyes), dFdx(texCoord0), dFdy(texCoord0));
    vec4 image = texture(Sampler0, texCoord0);
    vec4 surface = texture(Sampler1, texCoord0);
    vec4 tint = dot(surfaceNormal, eye) <= 0.0 ? frontColor : backColor; // the side of the curve, not of the triangle
    float alpha = Kind.w > 0.5 ? clamp(image.a * tint.a, 0.0, 1.0) : 1.0;
    if (Kind.w > 1.5) {
        if (image.a < 0.5) {
            discard;
        }
        alpha = 1.0;
    }
#ifdef CORNERS
    fragColor = vec4(corners(smoothNormal), smoothNormal.xz * 0.5 + 0.5, 1.0);
    return;
#endif
    float rough = clamp(Place.z * surface.r, 0.0, 1.0), metal = clamp(Place.w * surface.g, 0.0, 1.0);
    float glass = clamp(Body.z, 0.0, 1.0) * (1.0 - metal);
    if (alpha < 0.05) {
        discard;
    }

    vec2 place = light(smoothNormal);
    vec3 lightColor = texture(Sampler2, place * 15.0 / 16.0 + 0.5 / 16.0).rgb;
    float fog = total_fog_value(sphericalVertexDistance, cylindricalVertexDistance, FogEnvironmentalStart, FogEnvironmentalEnd, FogRenderDistanceStart,
            FogRenderDistanceEnd) * FogColor.a;
    float hidden = Body.x * surface.b;
#ifdef OVER
    if (SkyUp.a > 0.0 && SkyLow.a < 0.5) {
        hidden *= mix(1.0, calm(smoothNormal), clamp(SkyUp.a, 0.0, 2.0));
    }
#endif
    hidden = clamp(hidden, 0.0, 1.0);

    // its plain colour under the light
    float slope = clamp(lit(normal) / max(lit(smoothNormal), 0.05), 0.0, 2.0);
#ifdef OVER
    vec3 picture = texelFetch(SceneColor, ivec2(gl_FragCoord.xy), 0).rgb;
    vec3 body = linear(picture * slope / (1.0 + picture * max(slope - 1.0, 0.0))); // a slope in the sun is brighter, not burnt
#else
    vec3 body = linear(image.rgb * tint.rgb * lightColor * slope);
#endif
    vec4 mask = Layer.z > 0.5 ? texture(Mask, texCoord0) : vec4(Plain.rgb, Layer.x);
#ifdef OVER
    if (Layer.y > 0.5) { // the game has drawn the colour of the whole mix: this shader has its own
        vec3 whole = linear(mask.rgb), mine = linear(image.rgb * ColorModulator.rgb);
        float sure = smoothstep(0.003, 0.03, max(whole.r, max(whole.g, whole.b)));
        body = mix(linear(image.rgb * tint.rgb * lightColor * slope), body * mine / max(whole, vec3(2e-3)), sure);
    }
#endif
    body *= hidden;

    // what it mirrors
    vec3 base = linear(image.rgb * ColorModulator.rgb);
    float facing = clamp(dot(normal, -eye), 0.0, 1.0);
    vec3 own = mix(Mirror.rgb * Mirror.a, base, metal);
    if (Film.x * surface.a > 0.5) {
        own = film(Film.x * surface.a, own, facing);
    }
    float edge = clamp(max(own.r, max(own.g, own.b)) * 50.0, 0.0, 1.0);
    vec2 parts = share(rough, facing);
    vec3 mirrored = own * parts.x + edge * parts.y;
    float open = clamp(place.y * 1.2 - 0.2, 0.0, 1.0);
    float seen = clamp(pow(facing + hidden, exp2(-16.0 * rough - 1.0)) - 1.0 + hidden, 0.0, 1.0); // corners mirror less
    vec3 way = reflect(eye, normal);
    vec3 there = along.w > 0.5 ? brushed(normal, eye, rough, lightColor, along.xyz) : around(normalize(mix(way, normal, rough * rough * 0.5)), rough, lightColor);
    vec3 shine = there * mirrored * seen + lamps(normal, eye, rough, own, open, along) * hidden;
    if (Sheen.a > 0.0) {
        shine += Sheen.rgb * linear(lightColor) * Sheen.a * pow(1.0 - facing, 4.0) * 0.6 * hidden;
    }

#ifndef OVER
    if (glass > 0.0) {
        body = mix(body, through(normal, eye, rough) * base, glass);
        alpha = mix(alpha, 1.0, glass);
    }
#endif
    float left = (1.0 - metal) * (1.0 - clamp(max(mirrored.r, max(mirrored.g, mirrored.b)), 0.0, 1.0) * (1.0 - metal));

    vec3 glow = Shine.rgb * (Kind.z > 0.5 ? linear(texture(GlowMap, texCoord0).rgb) : vec3(1.0));
    float most = max(glow.r, max(glow.g, glow.b));
    if (most > 1.0) { // brighter than the screen: whiter
        glow = mix(glow / most, vec3(1.0), clamp(log2(most) / 7.0, 0.0, 0.85));
    }
    float coat = 0.0;
    vec3 varnish = vec3(0.0);
    if (Coat.a > 0.0) { // over all the rest, without its relief
        float flat_ = clamp(dot(smoothNormal, -eye), 0.0, 1.0), polish = clamp(Kind.x, 0.0, 1.0);
        vec2 over = share(polish, flat_);
        coat = clamp((0.04 * over.x + over.y) * Coat.a, 0.0, 1.0);
        varnish = around(reflect(eye, smoothNormal), polish, lightColor) * coat * seen + lamps(smoothNormal, eye, polish, vec3(0.04), open, vec4(0.0)) * Coat.a * hidden;
    }
    vec3 dye = mix(vec3(1.0), Coat.rgb, Coat.a);

#ifdef OVER
    float kept = mix(1.0, left * (1.0 - coat), alpha); // of the picture, which has what is behind it too
    if (SunLight.w > 0.5 && Kind.z < 0.5) { // the shader pack has drawn its glow too, in a colour of its own
        kept *= 1.0 - clamp(max(glow.r, max(glow.g, glow.b)) * 1.5, 0.0, 1.0) * alpha;
    }
    vec3 color = body * kept * mix(vec3(1.0), dye, alpha) + (shine * dye * (1.0 - coat) + varnish + glow) * alpha;
    color = pow(color, vec3(1.0 / 2.2));
    fragColor = vec4(min(mix(color, picture, fog), vec3(1.0)), 1.0);
    if (Layer.y > 0.5) {
        vec3 sum = linear(fragColor.rgb) * mask.a + (Layer.y > 1.5 ? linear(texelFetch(Under, ivec2(gl_FragCoord.xy), 0).rgb) : vec3(0.0));
        fragColor.rgb = pow(min(sum, vec3(1.0)), vec3(1.0 / 2.2));
    }
#else
    vec3 color = (body * left + shine) * dye * (1.0 - coat) + varnish + glow;
    fragColor = vec4(mix(min(pow(color, vec3(1.0 / 2.2)), vec3(1.0)), FogColor.rgb, fog), alpha);
#ifdef MIXED
    vec3 through_ = texelFetch(SceneColor, ivec2(gl_FragCoord.xy), 0).rgb;
    vec3 sum = linear(mix(through_, fragColor.rgb, alpha)) * mask.a + (Layer.y > 1.5 ? linear(texelFetch(Under, ivec2(gl_FragCoord.xy), 0).rgb) : vec3(0.0));
    fragColor = vec4(pow(min(sum, vec3(1.0)), vec3(1.0 / 2.2)), 1.0);
#endif
#endif
}
