#version 330
#extension GL_ARB_separate_shader_objects : require

// The lens of the photo mode (Lens.java). BLUR: a point that is not in focus becomes a disc, as wide as with a real lens.
// MEASURE: how far the place ColorModulator.xy of the picture is, in quarters of a block, in three bytes.
//   ModelViewMat:   from the picture (depth from 0 to 1) to the space of the eyes
//   ColorModulator: distance of the focus, width of the lens (see Lens.java), its length in blocks, exposure
//   ModelOffset.x:  width / height of the picture

#include <minecraft:dynamictransforms.glsl>

uniform sampler2D Sampler0; // the picture
uniform sampler2D Sampler1; // its depth, 0 where there is only the sky

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

float far(vec2 uv) {
    float depth = textureLod(Sampler1, uv, 0.0).r;
    if (depth <= 0.0) {
        return 1000.0;
    }
    vec4 p = ModelViewMat * vec4(uv * 2.0 - 1.0, depth, 1.0);
    return clamp(-p.z / p.w, 0.05, 1000.0);
}

#ifdef MEASURE
void main() {
    float d = far(ColorModulator.xy) / 4.0;
    float whole = floor(d), rest = (d - whole) * 255.0;
    fragColor = vec4(whole / 255.0, floor(rest) / 255.0, fract(rest), 1.0);
}
#else
const float MOST = 0.05; // of the height of the picture

// Half of the width of the disc, for a height of 1
float disc(float d) {
    return min(0.5 * ColorModulator.y / 1000.0 * abs(d - ColorModulator.x) / (d * max(ColorModulator.x - ColorModulator.z, 0.01)), MOST);
}

vec3 light(vec2 uv) {
    vec3 c = textureLod(Sampler0, uv, 0.0).rgb;
    c = pow(c, vec3(2.2));
    return c / (1.05 - min(max(c.r, max(c.g, c.b)), 1.0)); // what is white was brighter than that: it makes discs of light
}

void main() {
    float here = far(texCoord), own = disc(here), pixel = 1.0 / float(textureSize(Sampler0, 0).y);
    vec3 sum = light(texCoord);
    float total = 1.0;
    if (ColorModulator.y > 0.0) {
        float turn = fract(52.9829189 * fract(dot(floor(gl_FragCoord.xy), vec2(0.06711056, 0.00583715)))) * 6.2831853;
        const int COUNT = 110;
        for (int i = 0; i < COUNT; i++) {
            float r = sqrt((float(i) + 0.5) / float(COUNT)) * MOST, a = float(i) * 2.39996323 + turn;
            // most of the looks go where a small disc needs them
            r *= mix(1.0, clamp(own * 1.5 / MOST, 0.12, 1.0), float(i & 1));
            vec2 uv = texCoord + vec2(cos(a) / ModelOffset.x, sin(a)) * r;
            if (min(uv.x, uv.y) < 0.0 || max(uv.x, uv.y) > 1.0) {
                continue;
            }
            float there = far(uv), size = disc(there);
            if (there > here) {
                size = min(size, own * 1.2); // what is behind does not run over what is in front
            }
            float weight = smoothstep(r - 1.5 * pixel, r + 0.5 * pixel, size) * r / max(size * size, pixel * pixel) * MOST;
            sum += light(uv) * weight;
            total += weight;
        }
    }
    vec3 c = sum / total;
    c = c * 1.05 / (1.0 + max(c.r, max(c.g, c.b)));
    fragColor = vec4(pow(min(c * ColorModulator.w, vec3(1.0)), vec3(1.0 / 2.2)), 1.0);
}
#endif
