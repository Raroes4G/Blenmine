#version 330
#extension GL_ARB_separate_shader_objects : require

// The shadows of the lamps of Blender on the picture of the game (LampShadows.java). Minecraft lights a place as far as the light
// goes around the corners; where a lamp does not see it, that part of its light is taken away, but for what comes back from the walls.
// Multiplied with what is there.

uniform sampler2D Sampler0; // depth of the world, 0 where there is only the sky
uniform sampler2D Sampler1; // what each lamp sees: six sides next to each other, a lamp above the other; NEAR / distance
uniform sampler2D Field;    // see color_lights.fsh

layout(std140) uniform Lamps {
    mat4 ToWorld;     // from the screen (depth from 0 to 1) to the world around the eyes
    vec4 FieldAt;     // the corner of the field, from the eyes; how bright the sky is
    vec4 FieldSize;   // its cells; 1 after a shader pack
    vec4 LampAt[4];   // around the eyes; its level of light, 0 for none
    vec4 LampAhead[4]; // where a spot looks; the cosine of its edge, below -1 for a lamp that shines all around
    vec4 LampMore[4]; // the cosine from which it is weaker; how large it is
};

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

const float WIDE = 1.06, NEAR = 0.04;

float curve(float level) {
    return level / (4.0 - 3.0 * level);
}

float seenAt(int lamp, int face, vec2 uv) {
    vec2 at = (vec2(float(face), float(lamp)) + clamp(uv, 0.002, 0.998)) / vec2(6.0, 4.0);
    float depth = textureLod(Sampler1, at, 0.0).r;
    return depth <= 0.0 ? 1000.0 : NEAR / depth;
}

// How much of a lamp is seen from there; to goes from the lamp to the place
float visible(int lamp, vec3 to, vec3 normal, float size, float turn) {
    vec3 a = abs(to);
    int face = a.x >= a.y && a.x >= a.z ? (to.x > 0.0 ? 0 : 1) : a.y >= a.z ? (to.y > 0.0 ? 2 : 3) : (to.z > 0.0 ? 4 : 5);
    vec3 ahead = face == 0 ? vec3(1.0, 0.0, 0.0) : face == 1 ? vec3(-1.0, 0.0, 0.0) : face == 2 ? vec3(0.0, 1.0, 0.0) : face == 3 ? vec3(0.0, -1.0, 0.0)
            : face == 4 ? vec3(0.0, 0.0, 1.0) : vec3(0.0, 0.0, -1.0);
    vec3 up = abs(ahead.y) > 0.5 ? vec3(0.0, 0.0, 1.0) : vec3(0.0, 1.0, 0.0), right = cross(ahead, up);
    float deep = dot(to, ahead);
    vec2 uv = vec2(dot(to, right), dot(to, up)) / deep / WIDE * 0.5 + 0.5;
    float texel = 1.0 / 384.0;
    // on the plane of the surface, what is beside is nearer to the lamp, or farther
    vec3 n = vec3(dot(normal, right), dot(normal, up), dot(normal, ahead));
    float away = max(-dot(normal, to) / length(to), 0.05);
    float bias = 0.012 + deep * texel * 1.6 / away;
    float reach = clamp(size / max(deep, 0.2) * 0.35, texel * 1.5, 0.09), found = 0.0, far = 0.0;
    for (int i = 0; i < 8; i++) {
        float angle = float(i) * 2.39996323 + turn;
        float seen = seenAt(lamp, face, uv + vec2(cos(angle), sin(angle)) * reach * sqrt((float(i) + 0.5) / 8.0));
        if (seen < deep - bias - reach * deep * 0.8 / away * 0.5) {
            found += 1.0;
            far += seen;
        }
    }
    float soft = found < 0.5 ? texel * 1.2 : clamp((deep - far / found) * size / max(far / found, 0.05) / deep * 0.5, texel * 1.2, 0.08);
    float lit = 0.0;
    for (int i = 0; i < 12; i++) {
        float angle = float(i) * 2.39996323 + turn;
        vec2 beside = vec2(cos(angle), sin(angle)) * soft * sqrt((float(i) + 0.5) / 12.0);
        vec2 at = (uv + beside - 0.5) * 2.0 * WIDE;
        // where the plane is there, seen from the lamp
        float down = dot(vec3(at, 1.0), n);
        float plane = abs(down) > 1e-3 ? dot(to, normal) / down : deep;
        plane = plane > 0.0 ? clamp(plane, deep * 0.7, deep * 1.4) : deep;
        lit += seenAt(lamp, face, uv + beside) > plane - bias ? 1.0 : 0.0;
    }
    return lit / 12.0;
}

void main() {
    fragColor = vec4(1.0);
    float depth = texture(Sampler0, texCoord).r;
    if (depth <= 0.0) {
        return;
    }
    vec4 p = ToWorld * vec4(texCoord * 2.0 - 1.0, depth, 1.0);
    vec3 position = p.xyz / p.w;
    vec3 normal = cross(dFdx(position), dFdy(position));
    if (dot(normal, normal) < 1e-14) {
        return;
    }
    normal = normalize(normal);
    if (dot(normal, position) > 0.0) {
        normal = -normal; // the side that the eyes see
    }
    bool near = false;
    for (int i = 0; i < 4; i++) {
        near = near || LampAt[i].w > 0.0 && distance(position, LampAt[i].xyz) < LampAt[i].w + 1.0;
    }
    if (!near) {
        return;
    }
    ivec3 size = ivec3(FieldSize.xyz + 0.5);
    vec3 at = position + normal * 0.5 - FieldAt.xyz - 0.5;
    if (any(lessThan(at, vec3(-0.5))) || any(greaterThan(at, vec3(size) - 0.5))) {
        return;
    }
    ivec3 cell = ivec3(floor(at));
    vec3 part = at - vec3(cell);
    vec4 sum = vec4(0.0);
    float total = 0.0;
    for (int i = 0; i < 8; i++) {
        ivec3 corner = ivec3(i & 1, i >> 1 & 1, i >> 2);
        ivec3 c = clamp(cell + corner, ivec3(0), size - 1);
        vec4 found = texelFetch(Field, ivec2(c.y * size.x + c.x, c.z), 0);
        vec3 close = mix(1.0 - part, part, vec3(corner));
        float weight = found.a > 0.0 ? close.x * close.y * close.z : 0.0;
        sum += found * weight;
        total += weight;
    }
    if (total < 0.02) {
        return;
    }
    sum /= total;
    float level = max(sum.r, max(sum.g, sum.b));
    if (level < 0.004) {
        return;
    }
    float turn = fract(52.9829189 * fract(dot(floor(gl_FragCoord.xy), vec2(0.06711056, 0.00583715)))) * 6.2831853;
    float given = 0.0, lost = 0.0;
    for (int i = 0; i < 4; i++) {
        if (LampAt[i].w <= 0.0) {
            continue;
        }
        vec3 to = position + normal * 0.02 - LampAt[i].xyz;
        float far = length(to), own = clamp((LampAt[i].w - far + 0.5) / 15.5, 0.0, 1.0);
        if (own <= 0.0) {
            continue;
        }
        float facing = -dot(normal, to) / max(far, 1e-3), seen = 0.0, back = 0.26;
        if (LampAhead[i].w > -1.5) {
            back = 0.12;
            seen = smoothstep(LampAhead[i].w, max(LampMore[i].x, LampAhead[i].w + 1e-3), dot(to / max(far, 1e-3), LampAhead[i].xyz));
        } else {
            seen = 1.0;
        }
        seen *= smoothstep(-0.02, 0.22, facing);
        if (seen > 0.0) {
            seen *= visible(i, to, normal, LampMore[i].y, turn);
        }
        given += own;
        lost += own * (1.0 - seen) * (1.0 - back);
    }
    if (given <= 0.0 || lost <= 0.0) {
        return;
    }
    // the other lights of the place keep theirs
    float left = 1.0 - lost / max(given, level);
    float lamp = curve(level), sky = curve(clamp((sum.a * 255.0 - 16.0) / 225.0, 0.0, 1.0)) * FieldAt.w;
    float share = lamp / (lamp + sky + 0.01);
    fragColor = vec4(vec3(mix(1.0, max(curve(level * left) / max(lamp, 1e-3), 0.06), share)), 1.0);
}
