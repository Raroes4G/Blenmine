#version 330
#extension GL_ARB_separate_shader_objects : require

// The blocks and the creatures around a lamp of Blender, seen from it (LampShadows.java).

#include <minecraft:dynamictransforms.glsl>

layout(location = 0) in vec3 Position;

void main() {
    gl_Position = ModelViewMat * vec4(Position, 1.0);
}
