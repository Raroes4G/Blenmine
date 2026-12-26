#version 330
#extension GL_ARB_separate_shader_objects : require

// Only the depth counts, except behind glass: what is left of the light (GLASS).
//   ColorModulator: the colour of the material, its opacity
//   ModelOffset.x:  how much of it is glass; ModelOffset.y: 1 if its image cuts holes in it

#include <minecraft:dynamictransforms.glsl>

uniform sampler2D Sampler0;

layout(location = 0) in vec2 texCoord0;

layout(location = 0) out vec4 fragColor;

void main() {
    vec4 image = texture(Sampler0, texCoord0);
    if (ModelOffset.y > 0.5 && image.a < 0.5) {
        discard;
    }
#ifdef GLASS
    float alpha = clamp(image.a * ColorModulator.a, 0.0, 1.0);
    if (alpha < 0.02) {
        discard;
    }
    fragColor = vec4(mix(vec3(1.0), image.rgb * ColorModulator.rgb * ModelOffset.x * 0.95, alpha), 1.0);
#else
    fragColor = vec4(1.0);
#endif
}
