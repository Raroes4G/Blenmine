#version 330
#extension GL_ARB_separate_shader_objects : require

// With a shader pack, which has a sky and a fog of its own: those of a zone of ambience (Zones.java), over the picture.
//   ModelViewMat:   from the picture (depth from 0 to 1) to the world around the eyes
//   ColorModulator: colour of the fog, how much of it
//   ModelOffset:    where the fog starts and ends, in blocks; how much of the sky is the World of the scene
//   TextureMat[0]:  colour of the sky, how much of it
//   TextureMat[1]:  the turn of the scene (cos, sin)

#include <minecraft:dynamictransforms.glsl>

uniform sampler2D Sampler0; // the World of the scene, as in sky.fsh
uniform sampler2D Sampler1; // depth of the picture, 0 where there is only the sky

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

void main() {
    float depth = textureLod(Sampler1, texCoord, 0.0).r;
    vec4 p = ModelViewMat * vec4(texCoord * 2.0 - 1.0, max(depth, 1e-4), 1.0);
    vec3 place = p.xyz / p.w;
    vec4 made = vec4(0.0);
    float fog = 1.0;
    if (depth <= 0.0) {
        vec3 d = normalize(place);
        float high = smoothstep(-0.05, 0.5, d.y);
        made = vec4(mix(mix(TextureMat[0].rgb, vec3(1.0), 0.12), TextureMat[0].rgb, high), TextureMat[0].a);
        if (ModelOffset.z > 0.0) {
            float c = TextureMat[1].x, s = TextureMat[1].y;
            vec3 r = vec3(d.x * c + d.z * s, d.y, -d.x * s + d.z * c), b = vec3(r.x, -r.z, r.y);
            vec3 world = textureLod(Sampler0, vec2(fract(0.5 - atan(b.y, b.x) / 6.28318531), 0.5 + asin(clamp(b.z, -1.0, 1.0)) / 3.14159265), 0.0).rgb;
            made = vec4(world, ModelOffset.z);
        }
    } else {
        fog = clamp((length(place) - ModelOffset.x) / max(ModelOffset.y - ModelOffset.x, 0.1), 0.0, 1.0);
    }
    fog *= ColorModulator.a;
    // the fog is before the sky
    float whole = fog + made.a * (1.0 - fog);
    if (whole <= 0.0) {
        discard;
    }
    fragColor = vec4((ColorModulator.rgb * fog + made.rgb * made.a * (1.0 - fog)) / whole, whole);
}
