#version 120
// Only for the tests of Blenmine: shows what a pack reads of the surface (LabPBR) of what is drawn as an entity.
uniform sampler2D specular;
varying vec2 uv;
/* DRAWBUFFERS:0 */
void main() { vec4 s = texture2D(specular, uv); gl_FragData[0] = vec4(s.r, s.g, s.a > 0.999 ? 0.0 : s.a, 1.0); }
