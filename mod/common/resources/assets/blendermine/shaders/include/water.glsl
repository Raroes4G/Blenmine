#ifndef BLENDERMINE_WATER_GLSL
#define BLENDERMINE_WATER_GLSL

// The settings of the water at this moment (WaterRenderer.java), from the eyes of the player
layout(std140) uniform Water {
    mat4 ToWorld;        // from the screen and its depth to a place around the eyes
    vec4 Waves[6];       // how the phase goes with x and z, height, phase at the eyes
    vec4 Shape;          // sharpness of the crests, level, realism, opacity
    vec4 Tint;           // colour, how much of it rather than the one of the biome
    vec4 Glow;           // light of its own, blocks one sees through
    vec4 Surface;        // roughness, metal, reflections, refraction
    vec4 Details;        // foam, light on the ground, ripples, ripples in a block
    vec4 Ripples;        // where the eyes are among them (x, z), their time, height of the waves
    vec4 Rectangle;      // of the texture in its image
    vec4 Texturing;      // where the eyes are in the texture, textures in a block, how much of it
    vec4 Texturing2;     // how much of the second one, kind (0 Minecraft, 1 image, 2 none), how far it has fallen, height of the eyes in it
    vec4 Sun;            // direction, strength
    vec4 SunColor;       // and whether there is a sky
    vec4 SkyUp;          // and whether the eyes are under water
    vec4 SkyLow;
    vec4 Flood;          // how much the waves go past the shore, how far, the seconds since their story began, WaterState.fade
};

// Over the still surface, at a place around the eyes; the slope along x and z in the second and the third
vec3 waves(vec2 at) {
    vec3 sum = vec3(0.0);
    for (int i = 0; i < 6; i++) {
        float angle = dot(Waves[i].xy, at) + Waves[i].w;
        sum.x += Waves[i].z * (cos(angle) + Shape.x * cos(2.0 * angle));
        sum.yz -= Waves[i].z * (sin(angle) + 2.0 * Shape.x * sin(2.0 * angle)) * Waves[i].xy;
    }
    return sum;
}

// The same as WaterState.offset
float surface(float wave, float open) {
    return min(Shape.y, 0.1) + (max(Shape.y - 0.1, 0.0) + wave) * open;
}

// The water keeps a part of its depth: the same as WaterState.held. The waves on it are less steep then
float held(float up, float most, bool both, inout float open) {
    if (up >= 0.0 && !both || abs(up) <= most * 0.5) {
        return up;
    }
    float less = most < 1e-3 ? 0.0 : exp(1.0 - 2.0 * abs(up) / most);
    open *= less;
    return most < 1e-3 ? 0.0 : sign(up) * most * (1.0 - 0.5 * less);
}

// How open the water is for these waves (WaterState.open); far: of 127.5 blocks
float opened(float open, float far) {
    float s = Flood.y <= 0.0 ? 0.0 : clamp((Flood.y - far * 127.5) / (Flood.w * Flood.y), 0.0, 1.0);
    return far > 0.998 ? open : mix(open, s * s * (3.0 - 2.0 * s), Flood.x);
}

// What is closed among the objects of the scenes (HullView.java): no water is in it. The same cubes as Hulls.java, one
// after the other in an image
layout(std140) uniform Hulls {
    vec4 Count;
    vec4 Rows[24];       // three for each: from a place around the eyes to its cubes
    vec4 Size[8];        // how many cubes, and the height of the water that has come in
    vec4 Where[8];       // the corner in the image, how many layers next to each other
};

uniform sampler2D Cubes;

float layer(int i, vec2 at, float z) {
    vec3 size = Size[i].xyz;
    if (z < 0.0 || z > size.z - 1.0) {
        return 0.0;
    }
    vec2 cell = vec2(mod(z, Where[i].z), floor(z / Where[i].z));
    return textureLod(Cubes, (Where[i].xy + cell * size.xy + clamp(at, vec2(0.5), size.xy - 0.5)) / vec2(textureSize(Cubes, 0)), 0.0).r;
}

bool dry(vec3 place) {
    for (int i = 0; i < int(Count.x); i++) {
        if (place.y < Size[i].w) {
            continue;
        }
        vec4 p = vec4(place, 1.0);
        vec3 c = vec3(dot(Rows[i * 3], p), dot(Rows[i * 3 + 1], p), dot(Rows[i * 3 + 2], p));
        if (all(greaterThan(c, vec3(0.0))) && all(lessThan(c, Size[i].xyz))) {
            float z = floor(c.z - 0.5);
            if (mix(layer(i, c.xy, z), layer(i, c.xy, z + 1.0), c.z - 0.5 - z) > 0.5) {
                return true;
            }
        }
    }
    return false;
}

// Whether there is water at this place of a face. room: between which heights it is seen, its surface there, and its kind:
// 0 the water of the world, 1 the surface of a flood, 2 what one sees it through from a dry place
bool wet(vec3 place, vec4 room, vec3 normal, bool under) {
    if (room.w > 1.5) {
        return place.y < room.z && !under && dot(normal, place) < 0.0;
    }
    return (room.w < 0.5 || place.y > room.x + 0.04 && place.y < room.y + 0.02) && !dry(place);
}

#endif
