#version 330
#extension GL_ARB_separate_shader_objects : require

// The water of Minecraft as a scene of Blender changes it, over a copy of what is behind it. At one end of "realism" it
// looks as Minecraft draws it: a texture one sees through. At the other: what is under it, bent, coloured by its depth;
// what is around, mirrored; foam, and the light of the waves on the ground.

#include <minecraft:fog.glsl>
#include <minecraft:globals.glsl>
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#include <blendermine:water.glsl>

uniform sampler2D Sampler0; // its texture: the atlas of the blocks, or an image
uniform sampler2D Sampler1; // the second one
uniform sampler2D Sampler2; // the colours of the light of the game
uniform sampler2D SceneColor;
uniform sampler2D SceneDepth; // 0 where there is only the sky

layout(location = 0) in vec3 place;
layout(location = 1) in vec2 texCoord0;
layout(location = 2) in vec4 tint;
layout(location = 3) in vec4 normal;
layout(location = 4) in vec4 light;
layout(location = 5) in vec4 screen;
layout(location = 6) in vec4 room;

layout(location = 0) out vec4 fragColor;

float hash(vec2 p) {
    p = mod(p, 256.0);
    vec3 q = fract(p.xyx * 0.1031);
    q += dot(q, q.yzx + 33.33);
    return fract((q.x + q.y) * q.z);
}

// Smooth noise, and its slope
vec3 noise(vec2 p) {
    vec2 i = floor(p), f = p - i, u = f * f * (3.0 - 2.0 * f), d = 6.0 * f * (1.0 - f);
    float a = hash(i), b = hash(i + vec2(1.0, 0.0)), c = hash(i + vec2(0.0, 1.0)), e = hash(i + vec2(1.0, 1.0));
    float k = a - b - c + e;
    return vec3(a + (b - a) * u.x + (c - a) * u.y + k * u.x * u.y, d * (vec2(b - a, c - a) + k * u.yx));
}

// The slope of the small waves, which only bend the light
vec2 ripples(vec2 at, float t) {
    return noise(at + vec2(t * 0.55, t * 0.30)).yz * 0.50 + noise(at * 2.0 + vec2(-t * 0.60, t * 0.75)).yz * 0.50
            + noise(at * 4.0 + vec2(t * 0.90, -t * 1.10)).yz * 0.36;
}

// What is behind the water there, around the eyes
vec3 behind(vec2 uv, out bool sky) {
    float depth = texture(SceneDepth, uv).r;
    sky = depth <= 0.0;
    vec4 p = ToWorld * vec4(uv * 2.0 - 1.0, max(depth, 1e-5), 1.0);
    return p.xyz / p.w;
}

vec3 skyColor(vec3 way, float seen) {
    return mix(SkyLow.rgb, SkyUp.rgb, smoothstep(0.0, 0.65, way.y)) * mix(0.12, 1.0, seen);
}

vec2 onScreen(vec3 p, out float w) {
    vec4 q = ProjMat * ModelViewMat * vec4(p, 1.0);
    w = q.w;
    return q.xy / max(q.w, 0.01) * 0.5 + 0.5;
}

float inside(vec2 uv) {
    vec2 edge = smoothstep(vec2(0.0), vec2(0.08), min(uv, 1.0 - uv));
    return edge.x * edge.y;
}

// What a ray from the surface meets on the screen; alpha: how sure
vec4 mirrored(vec3 from, vec3 way) {
    float stride = 0.35, gone = 0.0, before = 0.0, w;
    bool sky = false;
    vec2 uv = vec2(0.0);
    for (int i = 0; i < 26; i++) {
        before = gone;
        gone += stride;
        vec3 p = from + way * gone;
        uv = onScreen(p, w);
        if (w <= 0.05 || min(uv.x, uv.y) <= 0.0 || max(uv.x, uv.y) >= 1.0) {
            return vec4(0.0);
        }
        float over = length(p) - length(behind(uv, sky));
        if (!sky && over > 0.0 && over < stride * 2.0 + 0.5) {
            float a = before, b = gone; // closer to where it is
            for (int k = 0; k < 5; k++) {
                float m = (a + b) * 0.5;
                p = from + way * m;
                uv = onScreen(p, w);
                if (length(p) > length(behind(uv, sky))) {
                    b = m;
                } else {
                    a = m;
                }
            }
            if (behind(uv, sky).y < from.y - 0.3) {
                return vec4(0.0); // it is under water: what is there is not mirrored from above
            }
            return vec4(texture(SceneColor, uv).rgb, inside(uv));
        }
        stride *= 1.2;
    }
    return sky ? vec4(texture(SceneColor, uv).rgb, inside(uv) * 0.8) : vec4(0.0);
}

// The net of light that waves throw on the ground
float caustics(vec2 at, float t) {
    vec2 p = mod(at * 0.7854, 6.28318) - 250.0, i = p;
    float c = 1.0;
    for (int n = 0; n < 4; n++) {
        float s = t * (1.0 - 3.5 / float(n + 1));
        i = p + vec2(cos(s - i.x) + sin(s + i.y), sin(s - i.y) + cos(s + i.x));
        c += 1.0 / length(vec2(p.x / (sin(i.x + s) / 0.005), p.y / (cos(i.y + s) / 0.005)));
    }
    c = 1.17 - pow(c / 4.0, 1.4);
    return clamp(pow(abs(c), 8.0), 0.0, 1.5);
}

vec4 texel(sampler2D image, vec2 at, vec4 rectangle) {
    return textureGrad(image, rectangle.xy + fract(at) * rectangle.zw, dFdx(at) * rectangle.zw, dFdy(at) * rectangle.zw);
}

void main() {
    if (!wet(place, room, normal.xyz, SkyUp.a > 0.5)) {
        discard;
    }
    vec2 uv = screen.xy / screen.w * 0.5 + 0.5;
    float away = length(place);
    vec3 eye = place / away;
    bool level = abs(normal.y) > 0.5;
    float follow = max(normal.a, 0.0), realism = clamp(Shape.z, 0.0, 1.0);
    vec3 shine = texture(Sampler2, light.xy * 255.0 / 256.0 + 0.5 / 16.0).rgb;
    float seen = min(light.y * 255.0 / 240.0, 1.0);

    // the surface
    vec3 wave = waves(place.xz);
    float crest = wave.x * tint.a * follow;
    vec2 slope = level && normal.y > 0.0 ? wave.yz * tint.a * follow : vec2(0.0);
    vec3 n = normalize(normal.xyz);
    if (Details.z > 0.0 && realism > 0.0) {
        vec2 bend = ripples(level ? place.xz * Details.w + Ripples.xy : vec2(place.x + place.z, place.y + Ripples.z * 2.0) * Details.w, Ripples.z);
        bend *= 0.30 * Details.z / (1.0 + away * 0.03);
        if (level) {
            slope += bend;
        } else {
            n = normalize(n + vec3(bend.x * n.z, bend.y, bend.x * n.x));
        }
    }
    if (level) {
        n = normalize(vec3(n.xz / max(abs(n.y), 0.2) * sign(n.y) - slope, 1.0).xzy);
    }
    // seen from inside: the face itself says it, not the small waves on it
    vec3 plane = cross(dFdx(place), dFdy(place));
    bool under = level ? dot(plane, eye) * sign(plane.y) > 0.0 : SkyUp.a > 0.5;
    vec3 facing = level ? (under ? -n : n) : dot(n, eye) > 0.0 ? -n : n;
    facing = normalize(facing - eye * max(dot(facing, eye) + 0.02, 0.0)); // a small wave that leans away still shows its side

    // its colour and its texture
    bool minecraft = Texturing2.y < 0.5, plain = Texturing2.y > 1.5;
    vec2 at = level ? place.xz * Texturing.z + Texturing.xy
            : vec2(abs(normal.x) > 0.5 ? place.z * Texturing.z + Texturing.y : place.x * Texturing.z + Texturing.x,
                   -place.y * Texturing.z - Texturing2.w - Texturing2.z);
    vec2 picture = vec2(at.x, -at.y); // the north of the world is the top of an image of Blender
    vec4 image = vec4(1.0);
    if (minecraft && room.w < 1.5 && (light.z > 0.5 || !level)) {
        image = textureGrad(Sampler0, texCoord0, dFdx(texCoord0), dFdy(texCoord0)); // flowing: Minecraft knows where to
    } else if (!plain) {
        image = texel(Sampler0, minecraft ? at : picture, Rectangle);
    }
    if (Texturing2.x > 0.0) {
        image = mix(image, texel(Sampler1, picture, vec4(0.0, 0.0, 1.0, 1.0)), Texturing2.x);
    }
    image = mix(minecraft ? vec4(vec3(0.72), 0.7) : vec4(1.0), image, Texturing.w);
    vec3 own = mix(tint.rgb, Tint.rgb, Tint.a);
    vec3 scene = texture(SceneColor, uv).rgb;

    // as Minecraft draws it
    vec3 simple = mix(scene, image.rgb * own * shine, clamp(image.a * Shape.w / 0.7, 0.0, 1.0));
    vec3 color = simple;

    if (realism > 0.0) {
        vec3 body = own * (minecraft ? mix(vec3(1.0), image.rgb / 0.72, 0.35) : image.rgb);
        vec3 day = max(shine, vec3(0.02));
        float open = seen * Sun.w;

        // what is behind, bent by the surface
        bool sky, skyThere;
        vec3 straightOn = behind(uv, sky);
        float thick = sky ? 64.0 : max(length(straightOn) - away, 0.0);
        vec3 side = (ModelViewMat * vec4(level ? vec3(n.x, 0.0, n.z) : n - normal.xyz, 0.0)).xyz;
        vec2 bent = uv + side.xy * vec2(ScreenSize.y / ScreenSize.x, 1.0) * 0.22 * Surface.w * min(thick * 0.35, 1.0) / (1.0 + away * 0.08);
        bent = clamp(bent, vec2(0.001), vec2(0.999));
        vec3 ground = behind(bent, skyThere);
        if (!skyThere && length(ground) < away) { // in front of the water
            bent = uv;
            ground = straightOn;
            skyThere = sky;
        }
        vec3 through = texture(SceneColor, bent).rgb;
        thick = skyThere ? 64.0 : max(length(ground) - away, 0.0);
        if (Details.y > 0.0 && !under && !skyThere && thick < 24.0 && open > 0.01) {
            vec2 spot = ground.xz - CameraOffset.xz + vec2(CameraBlockPos.xz & 1023);
            through *= 1.0 + caustics(spot, Ripples.z * 0.5 + 23.0) * 1.6 * Details.y * open * exp(-thick * 0.12) * smoothstep(0.0, 0.6, thick);
        }

        // light is lost on the way, the colour of the water last
        vec3 pure = own / max(max(own.r, max(own.g, own.b)), 0.04);
        vec3 left = under ? vec3(1.0) : exp(-thick * clamp(Shape.w / 0.7, 0.0, 1.0) * 3.0 / Glow.w * (1.2 - pure));
        vec3 depths = body * day * 0.62;
        vec3 real = mix(depths, through * mix(vec3(1.0), pure, under ? 0.15 : clamp(thick * 0.1, 0.0, 0.5)), left);
        float metal = clamp(Surface.y, 0.0, 1.0), rough = clamp(Surface.x, 0.0, 1.0);
        real = mix(real, body * day, max(smoothstep(0.7, 1.0, Shape.w), metal));
        if (!minecraft && !plain) { // what is painted on it stays in sight
            real = mix(real, body * day, Texturing.w * image.a * clamp(Shape.w, 0.0, 1.0) * 0.8);
        }

        // what is around, mirrored
        vec3 way = reflect(eye, facing);
        way.y = under ? way.y : max(way.y, 0.02);
        float straight = clamp(dot(-eye, facing), 0.0, 1.0);
        vec3 share = mix(vec3(0.02), body, metal);
        share += (max(vec3(1.0 - rough), share) - share) * pow(1.0 - straight, 5.0);
        if (under) { // from below, the sky is only seen through a round window
            float window = 1.0 - 1.77 * (1.0 - straight * straight);
            share = vec3(window <= 0.0 ? 1.0 : mix(0.02, 1.0, pow(1.0 - sqrt(window), 5.0)));
        }
        share = clamp(share * Surface.z, vec3(0.0), vec3(1.0));
        vec3 around = under ? depths : skyColor(normalize(way + vec3(0.0, rough * 0.6, 0.0)), seen);
        if (!under && rough < 0.75 && max(share.r, max(share.g, share.b)) > 0.015) {
            vec4 hit = mirrored(place + facing * 0.05, way);
            around = mix(around, hit.rgb, hit.a * (1.0 - smoothstep(0.35, 0.75, rough)));
        }
        real = mix(real, around, share);
        if (!under) { // the sun
            float spot = pow(max(dot(way, normalize(Sun.xyz + vec3(0.0, 1e-4, 0.0))), 0.0), mix(900.0, 10.0, sqrt(rough)));
            real += SunColor.rgb * spot * open * mix(4.8, 0.75, rough) * max(max(share.r, share.g), 0.12) * min(Surface.z, 1.0);
        }

        // foam: on the crests, at the shore and where the water flows
        if (Details.x > 0.0 && !under && room.w < 1.5) {
            vec2 spot = level ? (place.xz + Ripples.xy / Details.w) * 1.7 : vec2(place.x + place.z, place.y * 0.5 + Ripples.z) * 2.0;
            float grain = noise(spot + slope * 1.5 + Ripples.z * 0.15).x * 0.6 + noise(spot * 2.7 - Ripples.z * 0.2).x * 0.4;
            float top = smoothstep(0.45, 1.0, crest / max(Ripples.w * 0.5, 0.01)) * smoothstep(0.1, 1.0, Ripples.w);
            float shore = level && !sky ? 1.0 - smoothstep(0.0, 0.55, max(length(straightOn) - away, 0.0) * straight) : 0.0;
            float white = max(max(top, shore * 0.85 * (1.0 - 0.8 * light.w)), light.z * (level ? 0.25 : 0.45)) * Details.x * 1.6;
            white = white < 0.02 ? 0.0 : smoothstep(1.0 - white, 1.2 - white * 0.4, grain + 0.12);
            real = mix(real, vec3(0.92) * day, min(white, 0.92));
        }
        color = mix(simple, real, realism);
    }
    color += Glow.rgb * (minecraft ? image.rgb / 0.72 : image.rgb);
    vec4 foggy = apply_fog(vec4(min(color, vec3(1.0)), 1.0), fog_spherical_distance(place), fog_cylindrical_distance(place), FogEnvironmentalStart,
            FogEnvironmentalEnd, FogRenderDistanceStart, FogRenderDistanceEnd, FogColor);
    fragColor = vec4(foggy.rgb, 1.0);
}
