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
uniform vec2 curvatureRadius;
uniform vec3 skyLight;
uniform sampler2D lightmap;
uniform bool background;
uniform int rimLevelPlusOne; // zero for ordinary meshes, parent level + 1 for generated walls
uniform ivec4 rim[64];
uniform vec3 fallbackRect;
uniform mat3 eyeToWorld;
uniform mat4 inverseProjection;

out vec4 Color;
flat out vec4 Aux;
flat out uint Info;
flat out int detailLevel;
out vec3 APos;
out vec3 CurvedPos;
out float ViewDepth;
out vec3 worldRay;
#ifdef DEFER_QUAD_MATERIALS
flat out int deferredQuad;
#endif

void main()
{
    if(background){
        vec2 corner=vec2(float(gl_VertexID & 1)*2.0-1.0,float(gl_VertexID >> 1)*2.0-1.0);
        gl_Position=vec4(corner,0.999999,1.0);
        vec4 ray=inverseProjection*vec4(corner,1.0,1.0);
        worldRay=eyeToWorld*(ray.xyz/ray.w);
        return;
    }
    uint info;
    vec4 aux;
    vec3 columnColor;
    if(rimLevelPlusOne != 0){
        detailLevel = rimLevelPlusOne - 1;
        // Same winding and 0.01-block inset as the resident land wall.
        ivec4 r=rim[gl_VertexID/6];
        int face=r.w>>24;
        int k=gl_VertexID%6;
        bool upper=k==1||k==2||k==4;
        bool end=k==2||k>=4;
        if(face==0||face==3)end=!end;
        bool xFace=face<2;
        float inset=(face&1)==0?0.01:-0.01;
        float along=end?float((r.y>>16)&127)+0.02:-0.02;
        vec2 p=fallbackRect.xy+vec2(float(r.x&65535),float(r.y&65535))
            +(xFace?vec2(inset,along):vec2(along,inset));
        float height=float((r.y>>23)&511);
        APos=vec3(p.x,float(upper?(r.z>>16):(r.z&65535))*0.125,p.y);
        info=uint((r.x>>16)&65535)|(xFace?65536u:131072u);
        aux=vec4(0.0);
        columnColor=vec3(float((r.w>>16)&255),float((r.w>>8)&255),float(r.w&255))
            *(mix(0.44,xFace?0.6:0.8,APos.y/max(1.0,height))/255.0);
#ifdef DEFER_QUAD_MATERIALS
        deferredQuad=-1;
#endif
    }else{
        detailLevel = int(round(aColor.a * 255.0)) & 127;
#ifdef PACKED_MATERIALS
#ifdef DEFER_QUAD_MATERIALS
    int quad = gl_VertexID / 4;
    deferredQuad = aColor.a > 0.5 ? quad : -1;
    uvec2 material = uvec2(0u);
    if(deferredQuad < 0)
        material=texelFetch(quadMaterials,quad).rg;
#else
    uvec2 material=texelFetch(quadMaterials,gl_VertexID/4).rg;
#endif
    info=material.y; uint bits=material.x;
    aux=vec4(bits&255u,(bits>>8)&255u,(bits>>16)&255u,bits>>24)/255.0;
#else
    info=aInfo;
    aux=aAux;
#endif
        APos=aPos;
        columnColor=aColor.rgb;
    }
    bool water = (info & (1u << 18)) != 0u;
    bool special = (info & (1u << 19)) != 0u;
    // Source water meets the native surface at the same height. Ice stays solid.
    if(water && special) APos.y += waterYOffset;
    vec3 rel = APos + renderOffset;
    vec3 curvedRel = rel;
    if(curvatureRadius.x > 0.0){
        float distanceFromEye = length(rel.xz);
        float sphereRadius = max(1.0, curvatureRadius.x + rel.y);
        float angle = min(distanceFromEye / curvatureRadius.y, 1.57079632679);
        float pastHorizon = max(0.0, distanceFromEye - angle * curvatureRadius.y);
        float halfSine = sin(angle * 0.5);
        if(distanceFromEye > 0.0001)
            curvedRel.xz *= sphereRadius * sin(angle) / distanceFromEye;
        curvedRel.y -= 2.0 * sphereRadius * halfSine * halfSine + pastHorizon;
    }
    CurvedPos = curvedRel;
    vec4 view = modelView * vec4(curvedRel, 1.0);
    gl_Position = proj * view;
    ViewDepth = -view.z;
    vec3 illumination=skyLight;
    if(!water && special)
        illumination=texture(lightmap,vec2(0.5/16.0,(aux.a*15.0+0.5)/16.0)).rgb;
    Color = vec4(columnColor * illumination, 1.0);
    Aux = aux;
    if(water)
        Aux.rgb *= texture(lightmap,vec2(0.5/16.0,(aux.a*15.0+0.5)/16.0)).rgb;
    Info = info;
}
