#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D Sampler0; // Blender

layout(location = 0) in vec4 inImage;

layout(location = 0) out vec4 fragColor;

void main() {
    if (inImage.w <= 0.0) {
        discard;
    }
    vec2 uv = inImage.xy / inImage.w * 0.5 + 0.5;
    // outside of the image, what Minecraft drew stays
    vec2 edge = smoothstep(vec2(0.002), vec2(0.03), min(uv, 1.0 - uv));
    fragColor = vec4(texture(Sampler0, uv).rgb, edge.x * edge.y);
}
