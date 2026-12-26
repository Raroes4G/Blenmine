#version 330
#extension GL_ARB_separate_shader_objects : require

// The shadows of the Blender objects on what Minecraft drew (ObjectShadows.java). Each pixel knows how far it is: if the
// sun sees an object before it, it is darkened, the more softly the farther that object is; behind glass, it takes the
// colour of the glass. Multiplied with what is there.
//   ModelViewMat:   from the screen (depth from 0 to 1) to the world around the eyes
//   TextureMat:     from there to the map of the shadows; its depth is higher closer to the sun
//   ModelOffset:    towards the sun
//   ColorModulator: how dark, the depth six hundredths of a block make in the map, how wide the sun is (the edge of a shadow,
//                   in blocks, for each block it falls), how far it reaches

#include <minecraft:dynamictransforms.glsl>

uniform sampler2D Sampler0; // depth of the world, 0 where there is only the sky
uniform sampler2D Sampler1; // depth of the objects seen from the sun, 0 where there is none
uniform sampler2D GlassColor; // what glass leaves of the light
uniform sampler2D GlassDepth;

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

vec3 place(vec2 uv, float depth) {
    vec4 p = ModelViewMat * vec4(uv * 2.0 - 1.0, depth, 1.0);
    return p.xyz / p.w;
}

vec2 disc(int i, float count, float turn) {
    float angle = float(i) * 2.39996323 + turn;
    return vec2(cos(angle), sin(angle)) * sqrt((float(i) + 0.5) / count);
}

void main() {
    fragColor = vec4(1.0);
    float depth = texture(Sampler0, texCoord).r;
    if (depth <= 0.0) {
        return;
    }
    vec3 position = place(texCoord, depth);
    vec3 normal = cross(dFdx(position), dFdy(position));
    if (dot(normal, normal) < 1e-12) {
        return;
    }
    normal = normalize(normal);
    if (dot(normal, position) > 0.0) {
        normal = -normal; // the side that the eyes see
    }
    float facing = dot(normal, ModelOffset);
    if (facing <= 0.02) {
        return; // turned away from the sun, it is dark already
    }
    vec4 map = TextureMat * vec4(position + normal * 0.04, 1.0);
    vec3 m = map.xyz / map.w;
    vec2 uv = m.xy * 0.5 + 0.5;
    vec2 edge = smoothstep(vec2(0.0), vec2(0.02), min(uv, 1.0 - uv));
    float inside = edge.x * edge.y * (1.0 - smoothstep(ColorModulator.w * 0.8, ColorModulator.w, length(position)));
    if (inside <= 0.0) {
        return;
    }
    vec3 right = vec3(TextureMat[0][0], TextureMat[1][0], TextureMat[2][0]), up = vec3(TextureMat[0][1], TextureMat[1][1], TextureMat[2][1]);
    vec2 scale = vec2(length(right), length(up)); // of the map, for a block
    float range = 0.06 / ColorModulator.y;  // blocks from one end of its depth to the other
    // a place beside this one on the same plane is nearer to the sun, or farther
    vec2 lean = -vec2(dot(normal, right / scale.x), dot(normal, up / scale.y)) / max(facing, 0.05) / range;
    vec2 around = scale * 0.5;
    float turn = fract(52.9829189 * fract(dot(floor(gl_FragCoord.xy), vec2(0.06711056, 0.00583715)))) * 6.2831853;
    float texel = 1.0 / (float(textureSize(Sampler1, 0).x) * min(around.x, around.y)); // in blocks
    float wide = max(ColorModulator.z, 0.0);

    // how far what hides the sun is: around here, as far as a soft edge may reach
    float reach = max(clamp(wide * 24.0, 0.0, 3.0), texel * 1.5), found = 0.0, far = 0.0, foundGlass = 0.0, farGlass = 0.0;
    for (int i = 0; i < 16; i++) {
        vec2 at = disc(i, 16.0, turn) * reach;
        float here = m.z + dot(at, lean) + ColorModulator.y, sun = textureLod(Sampler1, uv + at * around, 0.0).r, pane = textureLod(GlassDepth, uv + at * around, 0.0).r;
        if (sun > here) {
            found += 1.0;
            far += sun - here;
        }
        if (pane > here) {
            foundGlass += 1.0;
            farGlass += pane - here;
        }
    }
    if (found + foundGlass < 0.5) {
        return;
    }
    float shade = 0.0;
    vec3 stained = vec3(1.0);
    if (found > 0.5) {
        float soft = clamp(far / found * range * wide * 0.5, texel * 1.2, 3.0);
        for (int i = 0; i < 28; i++) {
            vec2 at = disc(i, 28.0, turn) * soft;
            shade += textureLod(Sampler1, uv + at * around, 0.0).r > m.z + dot(at, lean) + ColorModulator.y ? 1.0 / 28.0 : 0.0;
        }
    }
    if (foundGlass > 0.5) {
        float soft = clamp(farGlass / foundGlass * range * wide * 0.5, texel * 1.2, 3.0);
        stained = vec3(0.0);
        for (int i = 0; i < 16; i++) {
            vec2 at = disc(i, 16.0, turn) * soft;
            bool behind = textureLod(GlassDepth, uv + at * around, 0.0).r > m.z + dot(at, lean) + ColorModulator.y;
            stained += (behind ? textureLod(GlassColor, uv + at * around, 0.0).rgb : vec3(1.0)) / 16.0;
        }
    }
    vec3 light = stained * (1.0 - shade);
    fragColor = vec4(1.0 - (1.0 - light) * ColorModulator.x * smoothstep(0.02, 0.2, facing) * inside, 1.0);
}
