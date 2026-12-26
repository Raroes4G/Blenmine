#version 330
#extension GL_ARB_separate_shader_objects : require

// The water of Minecraft as a scene of Blender changes it: the faces of one section (WaterMesh.java).

#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#include <blendermine:water.glsl>

layout(location = 0) in vec3 Position;
layout(location = 1) in vec2 UV0;
layout(location = 2) in vec4 Color;   // colour of the biome; how open the water is
layout(location = 3) in vec4 Normal;  // and how much it follows the surface
layout(location = 4) in vec4 UV2;     // light of the lamps, of the sky; what it is (WaterMesh.STILL...); how far the sea is
layout(location = 5) in vec4 Hold;    // where a flood stays, from where it rises, when, how fast
layout(location = 6) in vec2 Room;    // a floor and a ceiling; for a wall, the still surface of the sea; for the water of the world, see below

layout(location = 0) out vec3 place;
layout(location = 1) out vec2 texCoord0;
layout(location = 2) out vec4 tint;
layout(location = 3) out vec4 normal;
layout(location = 4) out vec4 light;  // lamps, sky, whether it flows, how much its bed holds it
layout(location = 5) out vec4 screen;
layout(location = 6) out vec4 room;   // see wet()

void main() {
    vec3 pos = (TextureMat * vec4(Position, 1.0)).xyz + ModelOffset;
    float kind = UV2.z * 255.0;
    bool hull = abs(kind - 32.0) < 8.0, wall = abs(kind - 64.0) < 8.0, land = abs(kind - 128.0) < 8.0, pond = abs(kind - 16.0) < 8.0;
    // the inside of something closed has the water of its place: it comes with it
    float kept = 0.0;
    float still = hull ? ColorModulator.y : wall ? Room.x + ModelOffset.y : pos.y;
    float open = opened(Color.a, hull ? ColorModulator.x : UV2.w), up;
    open = pond ? Color.a * (1.0 - opened(0.0, UV2.w)) : open; // WaterState.calm
    up = surface(waves(pos.xz).x, open);
    if (!hull && !wall && !land) { // Room: how far it may go down, and whether up too
        float base = min(Shape.y, 0.1);
        float free = open;
        up = base + held(up - base, max(Room.x + 0.6 * min(Shape.y, 0.0), 0.0), Room.y > 0.5, open);
        kept = free > 1e-4 ? 1.0 - open / free : 0.0;
    }
    up *= max(Normal.a, 0.0);
    float level = still + up;
    if (hull || wall || land) {
        float stays = hull ? ColorModulator.z : Hold.x + ModelOffset.y, comes = hull ? 1e5 : Hold.y + ModelOffset.y + Hold.w * (Flood.z - Hold.z);
        if (!hull && Hold.x > -5e4 && comes > stays) { // it is full: the wave goes over it (Deluge.Result.risen)
            comes = stays + (comes - stays) * max(1.0, 24.0 / Hold.w);
        }
        float now = min(max(level, stays), comes);
        open *= 1.0 - smoothstep(0.02, 0.3, abs(now - level)); // what stays in a hollow has no waves
        level = now;
        room = land ? vec4(Room + ModelOffset.y, level, 1.0) : vec4(0.0, 0.0, level, 2.0);
        pos.y = land ? level : pos.y;
    } else {
        pos.y += up;
        room = vec4(0.0);
    }
    gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0);
    place = pos;
    texCoord0 = UV0;
    tint = vec4(Color.rgb, open);
    vec3 n = mat3(TextureMat) * Normal.xyz;
    normal = vec4(n / max(length(n), 1e-4), Normal.a);
    light = vec4(UV2.xy, step(0.75, UV2.z), kept);
    screen = gl_Position;
}
