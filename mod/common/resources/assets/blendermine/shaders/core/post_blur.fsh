#version 330
#extension GL_ARB_separate_shader_objects : require

// Half of a gaussian blur, along one axis. ColorModulator: the step between two samples, in the picture (x, y).

#include <minecraft:dynamictransforms.glsl>

uniform sampler2D Sampler0;

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

void main() {
    const float weights[5] = float[](0.227027, 0.1945946, 0.1216216, 0.054054, 0.016216);
    vec2 step = ColorModulator.xy;
    vec3 sum = texture(Sampler0, texCoord).rgb * weights[0];
    for (int i = 1; i < 5; i++) {
        sum += texture(Sampler0, texCoord + step * float(i)).rgb * weights[i];
        sum += texture(Sampler0, texCoord - step * float(i)).rgb * weights[i];
    }
    fragColor = vec4(sum, 1.0);
}
