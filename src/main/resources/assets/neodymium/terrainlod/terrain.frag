#version 120
uniform sampler2D atlas;
uniform sampler2D lightmap;
uniform bool textured;
uniform bool background;
varying float fogFactor;
varying vec3 worldRay;

void main() {
    if (background) {
        float weight = 1.0 - smoothstep(0.06, 0.22, normalize(worldRay).y);
        gl_FragColor = vec4(gl_Fog.color.rgb, weight);
        return;
    }
    vec4 color = gl_Color;
    if (textured) color *= texture2D(atlas, gl_TexCoord[0].st);
    color *= texture2D(lightmap, gl_TexCoord[1].st);
    color.rgb = mix(gl_Fog.color.rgb, color.rgb, clamp(fogFactor, 0.0, 1.0));
    gl_FragColor = color;
}
