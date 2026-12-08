#version 330 core

// DistantEra: fog over areas where LODs haven't been generated or loaded yet.
// Works like vanilla's render distance fog: it only depends on how far a pixel is horizontally
// compared to the edge of the loaded LODs in its direction, so it never creates walls or ceilings.
// Licensed under the GNU LGPL v3, see LICENSE.LESSER.txt.

in vec2 texCoord;

out vec4 fragColor;


uniform sampler2D uDhDepthTexture;
// R = LOD coverage (0-1, faded over time), G = normalized surface height
uniform sampler2D uCoverageTexture;
// R = horizontal distance to the first area without LODs, for each direction (u = atan2(z, x) / 2pi)
uniform sampler2D uEdgeTexture;

// model view projection matrix (camera relative) and its inverse
uniform mat4 uMvmProj;
uniform mat4 uInvMvmProj;

uniform bool uIsReverseZDepth;
uniform bool uDepthIsZeroToPositiveOne;

// uv = xy + cameraRelativeXZ * z, the texture repeats
uniform vec3 uCoverageUv;

uniform float uCameraY;
uniform float uHeightMin;
uniform float uHeightRange;
// width of the fog's soft start before the edge, in blocks
uniform float uTransitionWidth;

uniform vec3 uFogColor;
uniform vec3 uSkyColor;
uniform float uIntensity;

// Shader pack mode: the pass is drawn over the shader pack's final image.
// Pixels with vanilla geometry (terrain, entities, the hand) are left alone
// and the fog takes the color of the pack's sky just above the horizon.
uniform bool uShaderPackMode;
// Minecraft's depth (1.0 = nothing drawn)
uniform sampler2D uSceneDepthTexture;
// copy of the shader pack's final image
uniform sampler2D uSceneColorTexture;


const float TWO_PI = 6.28318530718;

// sine of the elevation over which the fog fades into the sky above the horizon (~4 degrees)
const float HORIZON_FADE = 0.07;

// elevations (sine of the angle above the horizon) where the shader pack's sky color is looked for
const int SKY_SAMPLE_COUNT = 4;
const float SKY_SAMPLE_ELEVATIONS[SKY_SAMPLE_COUNT] = float[](0.03, 0.07, 0.15, 0.3);



vec3 calcViewPosition(vec2 uv, float fragmentDepth)
{
    vec4 ndc = vec4(uv, fragmentDepth, 1.0);
    if (uDepthIsZeroToPositiveOne)
    {
        ndc.xy = ndc.xy * 2.0 - 1.0;
    }
    else
    {
        ndc.xyz = ndc.xyz * 2.0 - 1.0;
    }

    vec4 eyeCoord = uInvMvmProj * ndc;
    return eyeCoord.xyz / eyeCoord.w;
}

bool isLodDrawn(float lodDepth)
{
    return uIsReverseZDepth ? (lodDepth > 0.0) : (lodDepth < 1.0);
}

/** horizontal distance to the first area without LODs in the given direction */
float edgeDistance(vec2 cameraRelativeXZ)
{
    float u = atan(cameraRelativeXZ.y, cameraRelativeXZ.x) / TWO_PI;
    return textureLod(uEdgeTexture, vec2(u, 0.5), 0.0).r;
}

float surfaceY(vec2 cameraRelativeXZ)
{
    vec2 uv = uCoverageUv.xy + cameraRelativeXZ * uCoverageUv.z;
    return uHeightMin + textureLod(uCoverageTexture, uv, 0.0).g * uHeightRange;
}

/**
 * Shader pack mode: the color of the pack's sky slightly above the horizon,
 * in the same horizontal direction as the given ray.
 * Falls back to the vanilla fog color when no sky is visible there.
 */
vec3 shaderPackSkyColor(vec3 rayDir)
{
    float horizontal = length(rayDir.xz);
    if (horizontal < 1.0e-4)
    {
        return uFogColor;
    }
    vec2 dirXZ = rayDir.xz / horizontal;

    for (int i = 0; i < SKY_SAMPLE_COUNT; i++)
    {
        float elevation = SKY_SAMPLE_ELEVATIONS[i];
        float horizontalScale = sqrt(1.0 - elevation * elevation);
        vec3 dir = vec3(dirXZ.x * horizontalScale, elevation, dirXZ.y * horizontalScale);
        vec4 clip = uMvmProj * vec4(dir * 1000.0, 1.0);
        if (clip.w <= 0.0)
        {
            continue;
        }

        vec2 uv = (clip.xy / clip.w) * 0.5 + 0.5;
        if (any(lessThan(uv, vec2(0.0))) || any(greaterThan(uv, vec2(1.0))))
        {
            continue;
        }

        // only real sky: no vanilla geometry and no LOD in front of it
        bool sceneDrawn = textureLod(uSceneDepthTexture, uv, 0.0).r < 1.0;
        bool lodDrawn = isLodDrawn(textureLod(uDhDepthTexture, uv, 0.0).r);
        if (!sceneDrawn && !lodDrawn)
        {
            return textureLod(uSceneColorTexture, uv, 0.0).rgb;
        }
    }

    return uFogColor;
}

void main()
{
    if (uShaderPackMode
        && textureLod(uSceneDepthTexture, texCoord, 0.0).r < 1.0)
    {
        // vanilla terrain, entities or the hand are in front, they're never missing
        fragColor = vec4(0.0);
        return;
    }

    float fragmentDepth = textureLod(uDhDepthTexture, texCoord, 0.0).r;

    float fog;
    vec3 rayDir;
    if (isLodDrawn(fragmentDepth))
    {
        // LOD pixel: fogged by its horizontal distance to the edge in its direction,
        // like vanilla's render distance fog
        vec3 pos = calcViewPosition(texCoord, fragmentDepth);
        rayDir = normalize(pos);

        float horizontalDistance = length(pos.xz);
        float edge = edgeDistance(pos.xz);
        float width = max(uTransitionWidth, 1.0);
        fog = smoothstep(edge - width, edge, horizontalDistance);

        // only fog terrain: DH also draws things high above the ground (its clouds, beacons...)
        float heightAboveSurface = (uCameraY + pos.y) - surfaceY(pos.xz);
        fog *= 1.0 - smoothstep(16.0, 64.0, heightAboveSurface);
    }
    else
    {
        // nothing drawn: below the horizon that's terrain that isn't loaded yet,
        // above it the sky. The fog fades into the sky over a few degrees, never higher.
        rayDir = normalize(calcViewPosition(texCoord, 0.5));
        fog = 1.0 - smoothstep(0.0, HORIZON_FADE, rayDir.y);
    }

    vec3 color = uShaderPackMode ? shaderPackSkyColor(rayDir) : uFogColor;
    fragColor = vec4(color, clamp(fog * uIntensity, 0.0, 1.0));
}
