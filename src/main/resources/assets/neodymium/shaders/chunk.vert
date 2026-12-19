#version 140
#extension GL_ARB_explicit_attrib_location : enable
layout (location = ATTRIB_POS) in vec3 aPos;
layout (location = ATTRIB_TEXTURE) in vec2 aTexCoord;
#ifdef RPLE
layout (location = ATTRIB_BRIGHTNESS_RED) in vec2 aBTexCoordR;
layout (location = ATTRIB_BRIGHTNESS_GREEN) in vec2 aBTexCoordG;
layout (location = ATTRIB_BRIGHTNESS_BLUE) in vec2 aBTexCoordB;
#else
layout (location = ATTRIB_BRIGHTNESS) in vec2 aBTexCoord;
#endif
layout (location = ATTRIB_COLOR) in vec4 aColor;

uniform mat4 modelView;
uniform mat4 proj;
//uniform mat4 projInv;
uniform vec4 viewport;
uniform vec4 fogColor;
uniform vec2 fogStartEnd;
uniform int fogMode;
uniform float fogDensity;
uniform int radialFog;
uniform float horizontalFogBlend;
uniform float terrainYOffset;

uniform vec3 renderOffset;
uniform float positionScale;
uniform vec2 curvatureRadius;

out vec2 TexCoord;
#ifdef RPLE
out vec2 BTexCoordR;
out vec2 BTexCoordG;
out vec2 BTexCoordB;
#else
out vec2 BTexCoord;
#endif
#ifdef DYN_LIGHTS
out vec3 UPos;
#endif
out vec4 Color;
out vec4 Viewport;
//out mat4 ProjInv;
out vec2 FogStartEnd;
out float FogFactor; // -1 means: disable fog

vec3 curveWorldPosition(vec3 position)
{
	if (curvatureRadius.x <= 0.0) return position;
	float distanceFromEye = length(position.xz);
	float sphereRadius = max(1.0, curvatureRadius.x + position.y);
	float angle = min(distanceFromEye / curvatureRadius.y, 1.57079632679);
	float pastHorizon = max(0.0, distanceFromEye - angle * curvatureRadius.y);
	float halfSine = sin(angle * 0.5);
	if(distanceFromEye > 0.0001)
		position.xz *= sphereRadius * sin(angle) / distanceFromEye;
	position.y -= 2.0 * sphereRadius * halfSine * halfSine + pastHorizon;
	return position;
}

void main()
{
    vec4 untransformedPos = (vec4(aPos * positionScale, 1.0) + vec4(renderOffset.x, renderOffset.y + terrainYOffset, renderOffset.z, 0));
    untransformedPos.xyz = curveWorldPosition(untransformedPos.xyz);
    vec4 eyeSpacePos = modelView * untransformedPos;
    gl_Position = proj * eyeSpacePos;
	TexCoord = aTexCoord;
#ifdef RPLE
	BTexCoordR = aBTexCoordR;
	BTexCoordG = aBTexCoordG;
	BTexCoordB = aBTexCoordB;
#else
	BTexCoord = aBTexCoord;
#endif
#ifdef DYN_LIGHTS
	UPos = untransformedPos.xyz;
#endif
	Color = aColor;

	Viewport = viewport;
	//ProjInv = projInv;

	if(fogStartEnd.x >= 0.0 && fogStartEnd.y >= 0.0){
		float s = fogStartEnd.x;
		float e = fogStartEnd.y;
		// Match the compatibility renderer used by clouds, entities and LOD.
		float c = radialFog != 0 ? length(eyeSpacePos.xyz) : abs(eyeSpacePos.z);
		// Match the altitude-aware LOD fog metric across the native handoff.
		c=mix(c,length(untransformedPos.xz),horizontalFogBlend);

		float fogFactor = fogMode == 0x2601
						? clamp((e - c) / (e - s), 0, 1) /* GL_LINEAR */
						: fogMode == 0x0801 ? exp(-(fogDensity*c)*(fogDensity*c))
                                                : exp(-fogDensity * c);


		if(fogMode==0x2601)fogFactor*=mix(1.0,clamp((e-length(untransformedPos.xz))/max(1.0,e*0.25),0.0,1.0),horizontalFogBlend);
		FogFactor = fogFactor;
	} else {
		FogFactor = -1.0;
	}
	FogStartEnd = fogStartEnd;
}
