#version 120
uniform int fogMode;
uniform bool radialFog;
uniform bool fogEnabled;
uniform float radius;
uniform vec2 pageOffset;
uniform bool background;
uniform mat3 eyeToWorld;
varying float fogFactor;
varying vec3 worldRay;

void main() {
    if (background) {
        gl_Position = vec4(gl_Vertex.xy, 0.999999, 1.0);
        vec4 eyeRay = gl_ProjectionMatrixInverse * vec4(gl_Vertex.xy, 1.0, 1.0);
        worldRay = eyeToWorld * (eyeRay.xyz / eyeRay.w);
        return;
    }
    vec4 eye = gl_ModelViewMatrix * gl_Vertex;
    gl_Position = gl_ProjectionMatrix * eye;
    gl_TexCoord[0] = gl_TextureMatrix[0] * gl_MultiTexCoord0;
    gl_TexCoord[1] = gl_TextureMatrix[1] * gl_MultiTexCoord1;
    gl_FrontColor = gl_Color;
    gl_BackColor = gl_Color;
    float distance = radialFog ? length(eye.xyz) : abs(eye.z);
    float baseFog = fogMode == 0x2601
        ? clamp((gl_Fog.end - distance) / max(0.0001, gl_Fog.end - gl_Fog.start), 0.0, 1.0)
        : fogMode == 0x0801 ? exp(-pow(gl_Fog.density * distance, 2.0))
        : exp(-gl_Fog.density * distance);
    // Geometry extends beyond radius. Fade its circular boundary to the same fog
    // color at every screen angle, including drivers without NV radial fog.
    float edge = clamp((radius - length(gl_Vertex.xz + pageOffset)) / (radius * 0.25), 0.0, 1.0);
    fogFactor = fogEnabled ? baseFog * edge : 1.0;
}
