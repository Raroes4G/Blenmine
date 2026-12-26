#version 330
#extension GL_ARB_separate_shader_objects : require

// The picture of the game, smaller: what a shader pack has drawn for a mirror or a screen.

uniform sampler2D Sampler0;

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

void main() {
    fragColor = vec4(texture(Sampler0, texCoord).rgb, 1.0);
}
