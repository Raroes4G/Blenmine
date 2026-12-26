#version 330
#extension GL_ARB_separate_shader_objects : require

// A volume of Blender (Volumes.java, volumes.py): what a ray gathers of its light through it, and how much of what is behind is
// left (alpha). Half of the size of the picture.

layout(std140) uniform Volume {
    mat4 ToWorld;  // from the picture (depth from 0 to 1) to the world around the eyes
    mat4 ToBox;    // from there to its box, from 0 to 1
    vec4 Sun;      // towards the sun, in the world; the most it is dense, for a block
    vec4 SunColor; // its light; how much light goes on ahead (anisotropy)
    vec4 Ambient;  // the light all around; 1: everywhere, without a box
    vec4 Albedo;   // its colour; the time
    vec4 Glow;     // the light it gives; the most of the second image, or 0
};

uniform sampler2D Sampler0; // colour, and the root of the density, in slices of 64 x 64, 8 by 8
uniform sampler2D Sampler1; // the depth of the picture: 0 where there is only the sky
uniform sampler2D Lights;   // the root of the light it gives

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

vec4 slices(sampler2D image, vec3 p) {
    p = clamp(p, 0.0, 1.0);
    float z = p.z * 64.0 - 0.5, below = clamp(floor(z), 0.0, 63.0), above = min(below + 1.0, 63.0);
    vec2 in_ = clamp(p.xy * 64.0, 0.5, 63.5);
    vec2 a = (vec2(mod(below, 8.0), floor(below / 8.0)) * 64.0 + in_) / 512.0, b = (vec2(mod(above, 8.0), floor(above / 8.0)) * 64.0 + in_) / 512.0;
    return mix(textureLod(image, a, 0.0), textureLod(image, b, 0.0), clamp(z - below, 0.0, 1.0));
}

float dense(vec3 p) {
    float root = slices(Sampler0, p).a;
    return root * root * Sun.w;
}

float noise(vec2 p) {
    return fract(52.9829189 * fract(dot(p, vec2(0.06711056, 0.00583715))));
}

float phase(float c, float g) {
    return (1.0 - g * g) / pow(max(1.0 + g * g - 2.0 * g * c, 1e-3), 1.5);
}

void main() {
    float depth = textureLod(Sampler1, texCoord, 0.0).r;
    vec4 q = ToWorld * vec4(texCoord * 2.0 - 1.0, max(depth, 1e-4), 1.0);
    vec3 way = q.xyz / q.w;
    float end = depth <= 0.0 ? 1e4 : length(way);
    way = normalize(way);
    vec3 from = (ToBox * vec4(0.0, 0.0, 0.0, 1.0)).xyz, by = mat3(ToBox) * way, sun = mat3(ToBox) * Sun.xyz;
    float g = SunColor.w, ahead = mix(phase(dot(way, Sun.xyz), g), 1.0, 0.25);
    if (Ambient.w > 0.5) { // the fog of the World: the same everywhere
        float left = exp(-Sun.w * min(end, 512.0));
        vec3 light = Albedo.rgb * (Ambient.rgb + SunColor.rgb * ahead * 0.75) + Glow.rgb / max(Sun.w, 1e-5);
        fragColor = vec4(light * (1.0 - left), left);
        return;
    }
    vec3 one = (vec3(0.0) - from) / by, two = (vec3(1.0) - from) / by, low = min(one, two), high = max(one, two);
    float start = max(max(low.x, max(low.y, low.z)), 0.0), stop = min(min(high.x, min(high.y, high.z)), end);
    if (stop <= start) {
        discard;
    }
    const int STEPS = 48;
    float pace = (stop - start) / float(STEPS), t = start + pace * noise(gl_FragCoord.xy), left = 1.0;
    // how far the light has to go through it, at most
    vec3 seen = 1.0 / max(abs(sun), vec3(1e-5));
    float across = min(seen.x, min(seen.y, seen.z)) / 5.0;
    vec3 gathered = vec3(0.0);
    for (int i = 0; i < STEPS && left > 0.01; i++, t += pace) {
        vec3 p = from + by * t;
        vec4 here = slices(Sampler0, p);
        float sigma = here.a * here.a * Sun.w;
        vec3 gives = Glow.rgb;
        if (Glow.w > 0.0) {
            vec3 root = slices(Lights, p).rgb;
            gives += root * root * Glow.w;
        }
        if (sigma < 1e-5 && dot(gives, vec3(1.0)) < 1e-5) {
            continue;
        }
        float shade = 0.0;
        for (int k = 0; k < 4; k++) {
            float d = across * (float(k) + 0.5);
            vec3 s = p + sun * d;
            if (all(greaterThan(s, vec3(0.0))) && all(lessThan(s, vec3(1.0)))) {
                shade += dense(s) * across;
            }
        }
        // light that has turned many times goes farther
        float lit = 0.7 * exp(-shade) + 0.3 * exp(-shade * 0.22);
        vec3 light = here.rgb * Albedo.rgb * (SunColor.rgb * ahead * lit + Ambient.rgb * (0.55 + 0.45 * exp(-shade * 0.3)));
        float passes = exp(-sigma * pace);
        gathered += left * (light * (1.0 - passes) + gives * (sigma > 1e-4 ? (1.0 - passes) / sigma : pace));
        left *= passes;
    }
    fragColor = vec4(gathered, left);
}
