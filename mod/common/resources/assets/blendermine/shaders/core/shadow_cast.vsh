#version 330
#extension GL_ARB_separate_shader_objects : require

// An object of a Blender scene seen from the sun: ModelViewMat goes from the object to the map of its shadows.

#include <minecraft:dynamictransforms.glsl>

layout(location = 0) in vec3 Position;
layout(location = 1) in vec2 UV0;

layout(location = 0) out vec2 texCoord0;

void main() {
    gl_Position = ModelViewMat * vec4(Position, 1.0);
    texCoord0 = UV0;
}
