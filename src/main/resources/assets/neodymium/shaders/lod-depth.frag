#version 140
uniform sampler2D lodDepth;
uniform sampler2D mask;
uniform vec2 size;
uniform mat4 inverseLodViewProjection;
uniform vec3 renderOffset;
uniform ivec2 anchorChunk;
uniform ivec2 camChunk;
uniform vec2 nativeTransform;
uniform vec2 inverseViewDepth;
uniform float realFar;

void main() {
    float d=texelFetch(lodDepth,ivec2(gl_FragCoord.xy),0).r;
    gl_FragDepth=1.0;
    if(d>=1.0)return;
    vec2 p=gl_FragCoord.xy/size*2.0-1.0;
    vec4 rel=inverseLodViewProjection*vec4(p,d*2.0-1.0,1.0);
    vec3 pos=rel.xyz/rel.w-renderOffset;
    ivec2 chunk=ivec2(floor(pos.xz/16.0))+anchorChunk;
    ivec2 delta=abs(chunk-camChunk);
    // The only LOD fragments inside the native mask are water/ice floor backdrops.
    // Keep their color, but let the real translucent surface and floor write depth.
    bool floorBackdrop=max(delta.x,delta.y)<120
            && inverseViewDepth.x+inverseViewDepth.y*d>1.0/realFar
            && texelFetch(mask,chunk&255,0).r>0.5;
    if(!floorBackdrop)gl_FragDepth=clamp(nativeTransform.x+nativeTransform.y*d,0.0,1.0);
}
