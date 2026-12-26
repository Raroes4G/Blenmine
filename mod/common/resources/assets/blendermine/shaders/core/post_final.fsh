#version 330
#extension GL_ARB_separate_shader_objects : require

// The compositor of a Blender scene on the picture of the game (Ambiance.java, ambiance.py):
//   the colours go through a table that Blender's own compositor made (Lut: 32 x 32 x 32, blue in slices side by side);
//   Glare adds what glows, Blur mixes the blurred picture, Lens Distortion bends and splits the colours, Pixelate, and a
//   vignette from an Ellipse Mask.
//   ColorModulator: glow strength, blur, vignette strength, table on
//   ModelOffset:    distortion, dispersion, size of the pixels (in pixels of the screen)
//   ModelViewMat[0]: vignette size x, size y, softness; width / height of the screen
//   ModelViewMat[1]: glow tint r, g, b
//   ModelViewMat[2]: of a zone of ambience (Zones.java): the tint; ModelViewMat[3]: saturation, contrast

#include <minecraft:dynamictransforms.glsl>

uniform sampler2D Sampler0; // the picture
uniform sampler2D Sampler1; // blurred, a quarter of it
uniform sampler2D Lut;

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

vec2 bend(vec2 uv, float amount) {
    vec2 centered = uv - 0.5;
    float r2 = dot(centered, centered);
    return 0.5 + centered * (1.0 + amount * r2 * 4.0);
}

vec3 table(vec3 c) {
    c = clamp(c, 0.0, 1.0) * 31.0;
    float slice = floor(c.b);
    float t = c.b - slice;
    vec2 size = vec2(1024.0, 32.0);
    vec2 a = vec2(slice * 32.0 + c.r + 0.5, c.g + 0.5) / size;
    vec2 b = vec2(min(slice + 1.0, 31.0) * 32.0 + c.r + 0.5, c.g + 0.5) / size;
    return mix(texture(Lut, a).rgb, texture(Lut, b).rgb, t);
}

void main() {
    vec2 uv = texCoord;
    vec2 screen = vec2(ModelViewMat[0][3], 1.0);
    if (ModelOffset.z > 1.0) {
        vec2 pixels = vec2(textureSize(Sampler0, 0)) / ModelOffset.z;
        uv = (floor(uv * pixels) + 0.5) / pixels;
    }
    float distortion = ModelOffset.x, dispersion = ModelOffset.y;
    vec3 color;
    if (abs(distortion) > 1e-4 || dispersion > 1e-4) {
        color = vec3(texture(Sampler0, bend(uv, distortion + dispersion * 0.5)).r,
                     texture(Sampler0, bend(uv, distortion)).g,
                     texture(Sampler0, bend(uv, distortion - dispersion * 0.5)).b);
    } else {
        color = texture(Sampler0, uv).rgb;
    }
    vec3 blurred = texture(Sampler1, uv).rgb;
    color = mix(color, blurred, ColorModulator.y);
    color += blurred * ColorModulator.x * ModelViewMat[1].rgb * (1.0 - ColorModulator.y);
    if (ColorModulator.w > 0.5) {
        color = table(color);
    }
    color *= ModelViewMat[2].rgb;
    color = mix(vec3(dot(color, vec3(0.2126, 0.7152, 0.0722))), color, ModelViewMat[3][0]);
    color = (color - 0.5) * ModelViewMat[3][1] + 0.5;
    if (ColorModulator.z > 0.0) {
        vec2 p = (texCoord - 0.5) * vec2(screen.x, 1.0) / max(vec2(ModelViewMat[0][0] * screen.x, ModelViewMat[0][1]), vec2(1e-3));
        float edge = smoothstep(1.0 - ModelViewMat[0][2], 1.0 + ModelViewMat[0][2], length(p));
        color *= 1.0 - edge * ColorModulator.z;
    }
    fragColor = vec4(clamp(color, 0.0, 1.0), 1.0);
}
