#version 330
#extension GL_ARB_separate_shader_objects : require

// A window of Blender. Its alpha means nothing (the 3D views leave it at zero), so no pixel may be dropped for it.

uniform sampler2D Sampler0;

layout(location = 0) in vec2 texCoord0;
layout(location = 1) in vec4 vertexColor;

layout(location = 0) out vec4 fragColor;

void main() {
    fragColor = vec4(texture(Sampler0, texCoord0).rgb, 1.0);
}
