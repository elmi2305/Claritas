#version 140
uniform sampler2D sceneColor;
uniform sampler2D sceneDepth;
uniform bool reproject;
uniform mat4 targetToSource;
uniform mat4 sourceToTarget;

void main() {
    ivec2 pixel=ivec2(gl_FragCoord.xy);
    if (reproject) {
        vec2 size = vec2(textureSize(sceneColor, 0));
        vec2 current = gl_FragCoord.xy / size * 2.0 - 1.0;
        vec4 source = targetToSource * vec4(current, 0.0, 1.0);
        if (source.w <= 0.0) discard;
        vec2 uv = source.xy / source.w * 0.5 + 0.5;
        if (any(lessThan(uv, vec2(0))) || any(greaterThanEqual(uv, vec2(1)))) discard;
        pixel = ivec2(uv * size);
        float depth = texelFetch(sceneDepth, pixel, 0).r;
        if (depth >= 1.0) discard;
        vec4 target = sourceToTarget * vec4(uv * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
        if (target.w <= 0.0) discard;
        gl_FragDepth = clamp(target.z / target.w * 0.5 + 0.5, 0.0, 1.0);
        gl_FragColor = texelFetch(sceneColor, pixel, 0);
        return;
    }
    float depth=texelFetch(sceneDepth,pixel,0).r;
    if(depth>=1.0)discard;
    gl_FragDepth=depth;
    gl_FragColor=texelFetch(sceneColor,pixel,0);
}
