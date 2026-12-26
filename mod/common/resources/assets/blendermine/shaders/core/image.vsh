#version 330
#extension GL_ARB_separate_shader_objects : require

// The same place as in scene.vsh, and where it is in the image of Blender.

#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>

layout(std140) uniform BlenderView {
    mat4 ToImage;
};

layout(location = 0) in vec3 Position;

layout(location = 0) out vec4 inImage;

void main() {
    vec3 pos = (TextureMat * vec4(Position, 1.0)).xyz;
    gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0);
    inImage = ToImage * vec4(pos, 1.0);
}
