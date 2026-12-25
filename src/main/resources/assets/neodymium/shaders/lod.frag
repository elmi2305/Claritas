#version 140
in vec4 Color;
flat in vec4 Aux;
flat in uint Info;
flat in int detailLevel;
uniform bool detailColors;

uniform int palette[23]; // LodDetailLegend, finest first
in vec3 APos;
in vec3 CurvedPos;
in float ViewDepth;
in vec3 worldRay;
#ifdef DEFER_QUAD_MATERIALS
flat in int deferredQuad;
uniform usamplerBuffer quadMaterials;
#endif
uniform bool background;
// During refinement a coarse parent fills only the children that still lack coverage.
uniform int fallbackMask;
uniform vec3 fallbackRect; // parent x/z origin and mask cell size, relative to the GPU origin
uniform ivec4 surfaceHoles[128]; // optional complete finer patches, one 128-bit row per entry

uniform vec4 fogColor;
uniform vec2 fogStartEnd;
uniform int fogMode;
uniform float fogDensity;
uniform float linearFogStrength;
uniform int fogEnabled;
uniform bool radialFog;
uniform bool flatTerrain;
uniform float flatTextureEnd;
// 1 where a real (full detail) chunk mesh exists. Indexed by chunk coordinate mod 256.
uniform sampler2D mask;
uniform ivec2 anchorChunk;
uniform ivec2 camChunk;
uniform bool clipWorld;
// The real terrain's far clipping plane (view depth): real chunks are not visible past it.
uniform float realFar;
// The block texture atlas, and per icon: rect (row 0), effective average (row 1), opaque average (row 2).
uniform sampler2D atlas;
uniform sampler2D icons;
uniform bool waterSurfacePass;
uniform sampler2D opaqueDepth;
uniform vec3 renderOffset;
uniform vec2 curvatureRadius;
uniform vec3 skyLight;

out vec4 FragColor;

const float HOLE_BRIGHTNESS = 0.55;

float terrainFog(vec3 rel)
{
    if(fogEnabled == 0 || fogStartEnd.y <= 0.0) return 1.0;
    // Evaluate the nonlinear fade at the fragment, so large merged faces
    // and their smaller neighbors agree along shared edges.
    float horizontal = length(rel.xz);
    float c = radialFog ? length(rel) : abs(ViewDepth);
    c = mix(c,horizontal,smoothstep(512.0,1024.0,-renderOffset.y));
    if(fogMode == 0x2601) {
        float distanceFade = clamp((fogStartEnd.y-c)/max(fogStartEnd.y-fogStartEnd.x,0.001),0.0,1.0);
        float edgeFade = clamp((fogStartEnd.y-horizontal)/max(1.0,fogStartEnd.y*0.25),0.0,1.0);
        return mix(1.0,distanceFade*edgeFade,linearFogStrength);
    }
    float density = fogDensity*c;
    return fogMode == 0x0801 ? exp(-density*density) : exp(-density);
}

float grainHash(vec2 p)
{
    vec3 q = fract(vec3(p.xyx)*0.1031);
    q += dot(q,q.yzx+33.33);
    return fract((q.x+q.y)*q.z);
}

float surfaceGrain(vec2 p, float scale, float footprint)
{
    vec2 cell = floor(p/scale);
    vec2 f = smoothstep(vec2(0.0),vec2(1.0),fract(p/scale));
    float a = mix(grainHash(cell),grainHash(cell+vec2(1.0,0.0)),f.x);
    float b = mix(grainHash(cell+vec2(0.0,1.0)),grainHash(cell+vec2(1.0)),f.x);
    return (mix(a,b,f.y)-0.5)*(1.0-smoothstep(scale*0.4,scale,footprint));
}

void main()
{
    if(background){
        // A continuous atmospheric horizon also hides the finite vanilla sky plane.
        float elevation=normalize(worldRay).y;
        FragColor=vec4(fogColor.rgb,1.0-smoothstep(0.06,0.22,elevation));
        return;
    }
    uint info = Info;
#ifdef DEFER_QUAD_MATERIALS
    if(deferredQuad >= 0)
        info = texelFetch(quadMaterials,deferredQuad).g;
#endif
    bool water = (info & (1u << 18)) != 0u;
    bool floorBackdrop = !water && (info & (1u << 21)) != 0u;
    // Texture coordinates and their derivatives first (derivatives must not be taken after a discard).
    uint axis = (info >> 16) & 3u;
    vec2 p = axis == 0u ? APos.xz : (axis == 1u ? vec2(APos.z, -APos.y) : vec2(APos.x, -APos.y));
    vec2 gx = dFdx(p), gy = dFdy(p);
    if(fallbackMask!=65535){
        ivec2 q=ivec2(clamp(floor((APos.xz-fallbackRect.xy)/fallbackRect.z),vec2(0.0),vec2(3.0)));
        if((fallbackMask & (1 << (q.x+q.y*4)))==0)discard;
        if((fallbackMask & 65536)!=0){
            ivec2 uv=ivec2(clamp(floor((APos.xz-fallbackRect.xy)*(32.0/fallbackRect.z)),vec2(0.0),vec2(127.0)));
            if((surfaceHoles[uv.y][uv.x>>5] & (1 << (uv.x&31)))!=0)discard;
        }
    }
    ivec2 chunk = ivec2(floor(APos.xz / 16.0)) + anchorChunk;
    if(clipWorld && (any(lessThan(chunk,ivec2(-1875000))) || any(greaterThanEqual(chunk,ivec2(1875000)))))discard;
    ivec2 d = abs(chunk - camChunk);
    bool masked = max(d.x, d.y) < 120 && ViewDepth < realFar && texelFetch(mask, chunk & 255, 0).r > 0.5;
    // Native water receives a floor at its real depth, never a soil sheet at its surface.
    // A ray through native water can reach a bed beyond the native mask. Keep
    // that bed; outside native water the opaque LOD surface hides it naturally.
    // When the opaque pass missed (e.g. a grazing ray into a tile still
    // loading), supply the sampled bed color behind the native water.
    bool hasBackdrop = waterSurfacePass && texelFetch(opaqueDepth,ivec2(gl_FragCoord.xy),0).r < 1.0;
    if(masked && !floorBackdrop && (!waterSurfacePass || hasBackdrop))discard;

    vec3 rel = APos + renderOffset;
    vec2 horizontal=abs(rel.xz);
    float footprint=max(length(gx),length(gy));
    float w=1.0-smoothstep(3.0,12.0,footprint*16.0);
    float distanceFromCenter=max(horizontal.x,horizontal.y);
    float overhead=0.0;
    if(flatTerrain){
        overhead=smoothstep(256.0,1024.0,abs(rel.y));
        // Match the native texture at the handoff, then fade by distance.
        // Above the normal play area, pixel footprint governs texture detail.
        w=max(w,(1.0-overhead)*(1.0-smoothstep(240.0,flatTextureEnd,distanceFromCenter)));
    }else w=max(w,1.0-smoothstep(336.0,480.0,distanceFromCenter));
    vec3 floorColor=Aux.rgb;
    int floorIcon=int(info >> 20);
    if(water && !hasBackdrop && axis==0u && floorIcon>0 && w>0.0){
        vec4 r=texelFetch(icons,ivec2(floorIcon,0),0);
        vec3 avg=texelFetch(icons,ivec2(floorIcon,1),0).rgb;
        vec2 span=r.zw-r.xy;
        vec3 tex=textureGrad(atlas,r.xy+fract(p)*span,gx*span,gy*span).rgb;
        floorColor*=mix(vec3(1.0),clamp(tex/max(avg,vec3(0.03)),0.0,2.0),w);
    }
    vec3 col;
    float opacity=1.0;
    {
        col = masked && water ? floorColor : Color.rgb;
        int icon = int(info & 0xFFFFu);
        if (icon > 0) {
            // The real block texture, applied as detail on top of the averaged color.
            // Native 1.6 terrain uses nearest filtering. Retain that same detail
            // across the handoff, then gradually average it farther away.
            if (water) {
                vec4 avg = texelFetch(icons, ivec2(icon, 2), 0);
                vec3 surface = Color.rgb;
                float alpha = avg.a;
                if (w > 0.0 && !masked) {
                    vec4 rect = texelFetch(icons, ivec2(icon, 0), 0);
                    vec2 size = rect.zw - rect.xy;
                    vec4 tex = textureGrad(atlas, rect.xy + fract(p) * size, gx * size, gy * size);
                    surface *= mix(vec3(1.0), tex.rgb / max(avg.rgb, vec3(0.03)), w);
                    alpha = mix(alpha, tex.a, w);
                }
                if(masked)col=floorColor;
                else if(hasBackdrop){
                    col=surface;
                    opacity=alpha;
                }else col = surface*alpha+floorColor*(1.0-alpha);
            } else if (w > 0.0) {
                vec4 rect = texelFetch(icons, ivec2(icon, 0), 0);
                vec3 eff = texelFetch(icons, ivec2(icon, 1), 0).rgb;
                vec3 opq = texelFetch(icons, ivec2(icon, 2), 0).rgb;
                vec2 size = rect.zw - rect.xy;
                vec4 tex = textureGrad(atlas, rect.xy + fract(p) * size, gx * size, gy * size);
                // Near-tree geometry contains real air gaps, so its leaf texels
                // must preserve cutouts rather than painting every hole dark.
                if((info & (1u<<20))!=0u && tex.a<0.5)discard;
                vec3 texel = tex.a < 0.5 ? opq * HOLE_BRIGHTNESS : tex.rgb;
                vec3 detail = clamp(texel / max(eff, vec3(0.03)), 0.0, 2.0);
                col *= mix(vec3(1.0), detail, w);
            }
            if(flatTerrain && !water && axis==0u && w<1.0){
                // Use finer, lower-contrast grain at ground level, where coarse
                // patches stretch along the horizon. Preserve the aerial grain.
                vec2 world = APos.xz + vec2(anchorChunk)*16.0;
                float grain = 0.0;
                if(overhead<1.0)
                    grain += (1.0-overhead)*(0.13*surfaceGrain(world,2.0,footprint)
                                             + 0.04*surfaceGrain(world,8.0,footprint));
                if(overhead>0.0)
                    grain += overhead*(0.14*surfaceGrain(world,16.0,footprint)
                                      + 0.09*surfaceGrain(world,64.0,footprint));
                col *= 1.0 + (1.0-w)*grain;
            }
        }
    }
    // Only grazing rays cross a long atmospheric path. Use the bent shell
    // normal rather than screen height: tilting or zooming must not move the
    // haze relative to the surface. Do not blur coasts or add geometry to sky.
    if (curvatureRadius.x > 0.0 && -renderOffset.y > 65536.0) {
        vec3 normal = normalize(CurvedPos + vec3(0.0, curvatureRadius.x, 0.0));
        float incidence = abs(dot(normal, normalize(CurvedPos)));
        float limb = 1.0 - smoothstep(0.035, 0.38, incidence);
        float altitude = smoothstep(65536.0, 524288.0, -renderOffset.y);
        col = mix(col, skyLight * vec3(0.53, 0.67, 0.84), 0.40 * altitude * limb);
    }
    // Keep all coverage and cutout tests, then replace lighting, fog and water blending.
    if(detailColors){
        int rgb = palette[detailLevel];
        FragColor = vec4(vec3(rgb >> 16, (rgb >> 8) & 255, rgb & 255) / 255.0, 1.0);
    }else{
        FragColor = vec4(mix(fogColor.rgb, col, terrainFog(CurvedPos)), opacity);
    }
}
