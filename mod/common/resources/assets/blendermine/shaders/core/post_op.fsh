#version 330
#extension GL_ARB_separate_shader_objects : require

// One node of the compositor of a Blender scene on the picture of the game (Ambiance.java, ambiance.py, "ops").
//   ColorModulator: which one, width / height of the screen, the time, 0
//   TextureMat: its numbers, sixteen of them; ModelViewMat, from the screen and its depth to a place around the eyes
//   For "depth", TextureMat and the Table have its values

#include <minecraft:dynamictransforms.glsl>

layout(std140) uniform Numbers {
    vec4 N[12];
};

uniform sampler2D Sampler0; // the picture
uniform sampler2D Sampler1; // its depth: 0 where there is only the sky

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

float number(int i) {
    return N[i >> 2][i & 3];
}

vec3 at(vec2 uv) {
    return textureLod(Sampler0, uv, 0.0).rgb;
}

vec3 inside(vec2 uv) {
    return min(uv.x, uv.y) < 0.0 || max(uv.x, uv.y) > 1.0 ? vec3(0.0) : at(uv);
}

float away(vec2 uv) {
    float depth = textureLod(Sampler1, uv, 0.0).r;
    if (depth <= 0.0) {
        return 1e4;
    }
    vec4 p = ModelViewMat * vec4(uv * 2.0 - 1.0, depth, 1.0);
    return length(p.xyz / p.w);
}

float hash(vec2 p) {
    vec3 q = fract(p.xyx * vec3(0.1031, 0.1030, 0.0973));
    q += dot(q, q.yzx + 33.33);
    return fract((q.x + q.y) * q.z);
}

vec3 linear(vec3 c) {
    return pow(max(c, vec3(0.0)), vec3(2.2));
}

vec3 screen(vec3 c) {
    return pow(max(c, vec3(0.0)), vec3(1.0 / 2.2));
}

// What is brighter than the threshold: of the glares
vec3 bright(vec2 uv) {
    if (min(uv.x, uv.y) < 0.0 || max(uv.x, uv.y) > 1.0) {
        return vec3(0.0);
    }
    vec3 c = linear(at(uv));
    float most = max(c.r, max(c.g, c.b)), low = min(number(1), 0.97); // the picture of a game is never brighter than white
    return c * smoothstep(low - max(number(2), 0.02), low + 0.02, most);
}

void main() {
    int kind = int(ColorModulator.x + 0.5);
    float ratio = ColorModulator.y;
    vec2 uv = texCoord, one = 1.0 / vec2(textureSize(Sampler0, 0)), up = vec2(1.0 / ratio, 1.0); // up: from parts of the height
    vec3 c = at(uv), made = c;
    if (kind == 1 || kind == 2) { // a filter of 3 x 3, of the size of a pixel of the render at least
        vec3 a = vec3(0.0), b = vec3(0.0);
        for (int i = 0; i < 9; i++) {
            vec2 d = vec2(float(i % 3 - 1), float(1 - i / 3));
            a += at(uv + d * one) * number(1 + i);
            b += at(uv + d.yx * one) * number(1 + i);
        }
        made = mix(c, kind == 1 ? a : sqrt(a * a + b * b), number(0));
    } else if (kind == 3) { // Kuwahara: the calmest of the four corners
        float r = clamp(number(0) / one.y, 1.0, 24.0), least = 1e9;
        for (int k = 0; k < 4; k++) {
            vec2 way = vec2(k % 2 == 0 ? 1.0 : -1.0, k < 2 ? 1.0 : -1.0);
            vec3 sum = vec3(0.0), square = vec3(0.0);
            for (int i = 0; i < 25; i++) {
                vec3 s = at(uv + way * vec2(float(i % 5), float(i / 5)) / 4.0 * r * one);
                sum += s;
                square += s * s;
            }
            sum /= 25.0;
            float wild = dot(abs(square / 25.0 - sum * sum), vec3(1.0));
            if (wild < least) {
                least = wild;
                made = sum;
            }
        }
    } else if (kind == 4) { // blurs what looks the same
        float total = 1.0;
        for (int i = 0; i < 40; i++) {
            float far = sqrt((float(i) + 0.5) / 40.0), angle = float(i) * 2.39996323;
            vec3 s = at(uv + vec2(cos(angle), sin(angle)) * far * number(0) * up);
            float w = 1.0 - smoothstep(number(1) * 0.6, number(1) * 1.2 + 0.004, distance(s, c));
            made += s * w;
            total += w;
        }
        made /= total;
    } else if (kind == 5) { // along a move: turned, larger, elsewhere
        vec3 sum = vec3(0.0);
        for (int i = 0; i < 28; i++) {
            float t = (float(i) + hash(gl_FragCoord.xy)) / 28.0, angle = -number(2) * t, zoom = mix(1.0, 1.0 / max(number(3), 0.05), t);
            vec2 p = (uv - vec2(number(0), number(1))) * vec2(ratio, 1.0);
            p = vec2(p.x * cos(angle) - p.y * sin(angle), p.x * sin(angle) + p.y * cos(angle)) * zoom;
            sum += linear(at(clamp(p / vec2(ratio, 1.0) + vec2(number(0), number(1)) - vec2(number(4), number(5)) * t, vec2(0.0), vec2(1.0))));
        }
        made = screen(sum / 28.0);
    } else if (kind == 6) { // a lens
        vec3 sum = vec3(0.0);
        for (int i = 0; i < 48; i++) {
            float far = sqrt((float(i) + 0.5) / 48.0), angle = float(i) * 2.39996323;
            sum += linear(at(uv + vec2(cos(angle), sin(angle)) * far * number(0) * up));
        }
        made = screen(sum / 48.0);
    } else if (kind == 7) { // light that streams from a place
        vec2 to = vec2(number(6), number(7)) - uv;
        vec3 sum = vec3(0.0);
        for (int i = 0; i < 40; i++) {
            float t = (float(i) + hash(gl_FragCoord.xy + 7.0)) / 40.0;
            sum += bright(uv + to * t * clamp(number(8) * 1.6, 0.05, 1.0)) * (1.0 - t);
        }
        made = screen(linear(c) + sum / 20.0 * number(0) * vec3(number(3), number(4), number(5)));
    } else if (kind == 8) { // moved, turned, larger
        vec2 p = (uv - 0.5) * vec2(ratio, 1.0) - vec2(number(4), number(5));
        p = vec2(number(0) * p.x + number(1) * p.y, number(2) * p.x + number(3) * p.y);
        made = inside(p / vec2(ratio, 1.0) + 0.5);
    } else if (kind == 9) { // far from where the lens looks
        float here = away(uv);
        float own = min(abs(number(1) * (here - number(0)) / max(here, 0.05)), number(2));
        vec3 sum = linear(c);
        float total = 1.0;
        for (int i = 0; i < 48; i++) {
            float far = sqrt((float(i) + 0.5) / 48.0) * number(2), angle = float(i) * 2.39996323;
            vec2 q = uv + vec2(cos(angle), sin(angle)) * far * up;
            float there = away(q), its = min(abs(number(1) * (there - number(0)) / max(there, 0.05)), number(2));
            its = there > here ? min(its, own) : its; // what is behind does not come over what is before
            float w = smoothstep(far - number(2) * 0.12, far + number(2) * 0.04, its);
            sum += linear(at(q)) * w;
            total += w;
        }
        made = screen(sum / total);
    } else if (kind == 10) { // streaks
        vec3 sum = vec3(0.0);
        int count = int(number(6));
        float reach = 0.045 * pow(2.0, clamp(number(9), 1.0, 5.0));
        for (int k = 0; k < count; k++) {
            float angle = number(7) + 6.2831853 * float(k) / float(count);
            vec2 way = vec2(cos(angle), sin(angle)) * up;
            for (int i = 1; i <= 12; i++) {
                float t = float(i) / 12.0;
                sum += bright(uv + way * reach * t * t) * pow(clamp(number(8), 0.0, 1.0), float(i) * 1.5);
            }
        }
        made = screen(linear(c) + sum * number(0) * 0.35 * vec3(number(3), number(4), number(5)));
    } else if (kind == 11) { // ghosts: what is bright, seen again on the other side
        vec3 sum = vec3(0.0);
        const float SIZE[4] = float[4](-0.55, -1.3, 0.6, -2.2);
        for (int k = 0; k < 4; k++) {
            vec2 p = (uv - 0.5) * SIZE[k];
            vec3 soft = vec3(0.0);
            for (int i = 0; i < 10; i++) {
                float angle = float(i) * 2.39996323;
                soft += bright(p + 0.5 + vec2(cos(angle), sin(angle)) * 0.02 * sqrt(float(i) / 10.0) * up);
            }
            vec3 split = 1.0 + number(6) * vec3(cos(float(k) * 2.1), cos(float(k) * 2.1 + 2.1), cos(float(k) * 2.1 + 4.2));
            sum += soft / 10.0 * split * (1.0 - smoothstep(0.3, 0.5, length(uv - 0.5)));
        }
        made = screen(linear(c) + sum * number(0) * 0.5 * vec3(number(3), number(4), number(5)));
    } else if (kind == 12) { // a colour, the more so the farther it is
        float t = clamp(log2(1.0 + min(away(uv), 512.0)) / log2(513.0), 0.0, 1.0) * 31.0;
        int i = int(t);
        made = screen(mix(linear(c), linear(vec3(number(0), number(1), number(2))), mix(number(4 + i), number(4 + min(i + 1, 31)), t - float(i))));
    } else if (kind == 13) { // grain
        float size = max(number(1) * 1.5, one.y);
        float g = hash(floor(uv * vec2(ratio, 1.0) / size) + fract(ColorModulator.z * 24.0) * 977.0);
        made = number(2) > 0.5 ? mix(c, vec3(g), number(0)) : c + (g - 0.5) * number(0) * 0.8 * (1.0 - 0.6 * abs(2.0 * c - 1.0));
    } else if (kind == 14) { // a pixel unlike all those around it
        vec3 low = vec3(1.0), high = vec3(0.0), sum = vec3(0.0);
        for (int i = 0; i < 9; i++) {
            if (i != 4) {
                vec3 s = at(uv + vec2(float(i % 3 - 1), float(i / 3 - 1)) * one);
                low = min(low, s);
                high = max(high, s);
                sum += s / 8.0;
            }
        }
        float out_ = max(max(max(low.r - c.r, c.r - high.r), max(low.g - c.g, c.g - high.g)), max(low.b - c.b, c.b - high.b));
        made = mix(c, sum, step(number(1) * 0.2, out_) * number(0));
    } else if (kind == 15) { // only a part of it
        made = uv.x < number(0) || uv.y < number(1) || uv.x > number(2) || uv.y > number(3) ? vec3(0.0) : c;
    }
    fragColor = vec4(clamp(made, 0.0, 1.0), 1.0);
}
