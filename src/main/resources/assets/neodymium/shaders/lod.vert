#version 140
in vec3 aPos;
in vec4 aColor;
#ifdef PACKED_MATERIALS
uniform usamplerBuffer quadMaterials;
#else
in vec4 aAux;
in uint aInfo;
#endif

uniform mat4 modelView;
uniform mat4 proj;
uniform vec3 renderOffset;
uniform float waterYOffset;
uniform vec3 skyLight;
uniform sampler2D lightmap;
uniform bool background;
uniform mat3 eyeToWorld;
uniform mat4 inverseProjection;

out vec4 Color;
flat out vec4 Aux;
flat out uint Info;
out vec3 APos;
out float ViewDepth;
out vec3 worldRay;

void main()
{
    if(background){
        vec2 corner=vec2(float(gl_VertexID & 1)*2.0-1.0,float(gl_VertexID >> 1)*2.0-1.0);
        gl_Position=vec4(corner,0.999999,1.0);
        vec4 ray=inverseProjection*vec4(corner,1.0,1.0);
        worldRay=eyeToWorld*(ray.xyz/ray.w);
        return;
    }
#ifdef PACKED_MATERIALS
    uvec2 material=texelFetch(quadMaterials,gl_VertexID/4).rg;
    uint info=material.y, bits=material.x;
    vec4 aux=vec4(bits&255u,(bits>>8)&255u,(bits>>16)&255u,bits>>24)/255.0;
#else
    uint info=aInfo;
    vec4 aux=aAux;
#endif
    bool water = (info & (1u << 18)) != 0u;
    bool special = (info & (1u << 19)) != 0u;
    APos = aPos;
    // Source water meets the native surface at the same height. Ice stays solid.
    if(water && special) APos.y += waterYOffset;
    vec3 rel = APos + renderOffset;
    vec4 view = modelView * vec4(rel, 1.0);
    gl_Position = proj * view;
    ViewDepth = -view.z;
    vec3 illumination=skyLight;
    if(!water && special)
        illumination=texture(lightmap,vec2(0.5/16.0,(aux.a*15.0+0.5)/16.0)).rgb;
    Color = vec4(aColor.rgb * illumination, 1.0);
    Aux = aux;
    if(water)
        Aux.rgb *= texture(lightmap,vec2(0.5/16.0,(aux.a*15.0+0.5)/16.0)).rgb;
    Info = info;
}
