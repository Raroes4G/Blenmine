#version 330
#extension GL_ARB_separate_shader_objects : require

// The lamps of Blender lend their colour to what they light (ColorLights.java). Minecraft has only white light: where a lamp
// is what lights a place, the picture of the game takes its colour there. What the sky lights as well keeps its share.
//   ModelViewMat:   from the screen (depth from 0 to 1) to the world around the eyes
//   ModelOffset:    the corner of the field, from the eyes
//   TextureMat[0]:  its cells along x, y, z
//   ColorModulator: how bright the sky is; 1 / 2 of what is written is what the picture is multiplied by
// The field: its layers along y next to each other, z down. Colours of the light, and in alpha 0 for a full block, otherwise
// the light of the sky.

#include <minecraft:dynamictransforms.glsl>

uniform sampler2D Sampler0; // depth of the world, 0 where there is only the sky
uniform sampler2D Sampler1; // the field

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

float curve(float level) {
    return level / (4.0 - 3.0 * level); // the brightness of a level of light in Minecraft
}

void main() {
    fragColor = vec4(0.5);
    float depth = texture(Sampler0, texCoord).r;
    if (depth <= 0.0) {
        return;
    }
    vec4 p = ModelViewMat * vec4(texCoord * 2.0 - 1.0, depth, 1.0);
    vec3 position = p.xyz / p.w;
    vec3 normal = cross(dFdx(position), dFdy(position));
    if (dot(normal, normal) < 1e-14) {
        return;
    }
    normal = normalize(normal);
    if (dot(normal, position) > 0.0) {
        normal = -normal; // the side that the eyes see
    }
    ivec3 size = ivec3(TextureMat[0].xyz + 0.5);
    vec3 at = position + normal * 0.5 - ModelOffset - 0.5;
    if (any(lessThan(at, vec3(-0.5))) || any(greaterThan(at, vec3(size) - 0.5))) {
        return;
    }
    ivec3 cell = ivec3(floor(at));
    vec3 part = at - vec3(cell);
    vec4 sum = vec4(0.0);
    float total = 0.0;
    for (int i = 0; i < 8; i++) {
        ivec3 corner = ivec3(i & 1, i >> 1 & 1, i >> 2);
        ivec3 c = clamp(cell + corner, ivec3(0), size - 1);
        vec4 found = texelFetch(Sampler1, ivec2(c.y * size.x + c.x, c.z), 0);
        vec3 near = mix(1.0 - part, part, vec3(corner));
        float weight = found.a > 0.0 ? near.x * near.y * near.z : 0.0;
        sum += found * weight;
        total += weight;
    }
    if (total < 0.02) {
        return;
    }
    sum /= total;
    float level = max(sum.r, max(sum.g, sum.b));
    if (level < 0.004) {
        return;
    }
    float lamp = curve(level), sky = curve(clamp((sum.a * 255.0 - 16.0) / 225.0, 0.0, 1.0)) * ColorModulator.x;
    float share = lamp / (lamp + sky + 0.01);
    vec3 tint = sum.rgb / level;
    // a blue light is as strong as a white one, although it looks darker
    float seen = dot(tint, vec3(0.3, 0.6, 0.1));
    tint *= min(pow(1.0 / max(seen, 0.05), 0.35), 1.9);
    fragColor = vec4(mix(vec3(1.0), tint, share) * 0.5, 1.0);
}
