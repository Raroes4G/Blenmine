#version 330
#extension GL_ARB_separate_shader_objects : require

// The volumes over the picture: the four nearest places of the small image, more of those that are as far as this one.

uniform sampler2D Sampler0; // the volumes
uniform sampler2D Sampler1; // the depth of the picture

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

void main() {
    vec2 size = vec2(textureSize(Sampler0, 0)), at = texCoord * size - 0.5, base = floor(at), part = at - base;
    float here = textureLod(Sampler1, texCoord, 0.0).r;
    vec4 sum = vec4(0.0);
    float total = 0.0;
    for (int i = 0; i < 4; i++) {
        vec2 o = vec2(float(i & 1), float(i >> 1)), uv = (base + o + 0.5) / size, w = mix(1.0 - part, part, o);
        float there = textureLod(Sampler1, uv, 0.0).r;
        float much = (w.x * w.y + 1e-3) / (1e-3 + abs(there - here) / max(max(there, here), 1e-6));
        sum += textureLod(Sampler0, uv, 0.0) * much;
        total += much;
    }
    fragColor = sum / total;
}
