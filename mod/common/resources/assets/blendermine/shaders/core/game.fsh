#version 330
#extension GL_ARB_separate_shader_objects : require

// The image of Blender on the world of now. Each pixel knows how far it is: that place is looked up in the image,
// which shows what the player saw a moment ago.

#include <minecraft:dynamictransforms.glsl>

uniform sampler2D Sampler0; // Blender
uniform sampler2D Sampler1; // depth, 0 where there is only the sky

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

void main() {
    float depth = texture(Sampler1, texCoord).r;
    bool sky = depth <= 0.0;
    vec4 place = ModelViewMat * vec4(texCoord * 2.0 - 1.0, sky ? 1e-4 : depth, 1.0); // the sky: far enough for the steps not to matter
    // from the eyes of now; the sky is the same wherever one stands
    vec4 position = sky ? vec4(normalize(place.xyz / place.w), 0.0) : vec4(place.xyz / place.w, 1.0);
    vec4 screen = TextureMat * position;
    vec2 uv = screen.xy / max(screen.w, 1e-6) * 0.5 + 0.5;
    // what is not in the image has Minecraft's own colour for a moment
    vec2 edge = smoothstep(vec2(0.002), vec2(0.03), min(uv, 1.0 - uv));
    float there = screen.w <= 0.0 ? 0.0 : edge.x * edge.y;
    if (sky) {
        // the sun, the moon and the stars are already there
        fragColor = vec4(mix(ModelOffset, texture(Sampler0, uv).rgb, there), 1.0);
        return;
    }
    there *= 1.0 - smoothstep(ColorModulator.x, ColorModulator.y, length(position.xz));
    fragColor = vec4(texture(Sampler0, uv).rgb * there, 1.0 - there);
}
