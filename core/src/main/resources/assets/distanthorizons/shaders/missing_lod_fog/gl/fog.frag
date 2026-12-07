#version 330 core

// DistantEra: fog over areas where LODs haven't been generated or loaded yet.
// Licensed under the GNU LGPL v3, see LICENSE.LESSER.txt.

in vec2 texCoord;

out vec4 fragColor;


uniform sampler2D uDhDepthTexture;
// R = LOD coverage (0-1, faded over time), G = normalized surface height
uniform sampler2D uCoverageTexture;

// inverted model view matrix and projection matrix (camera relative)
uniform mat4 uInvMvmProj;

uniform bool uIsReverseZDepth;
uniform bool uDepthIsZeroToPositiveOne;

// uv = xy + cameraRelativeXZ * z, the texture repeats
uniform vec3 uCoverageUv;

uniform float uCameraY;
uniform float uHeightMin;
uniform float uHeightRange;
uniform float uMaxSurfaceY;
uniform float uMaxDistance;

uniform vec3 uFogColor;
uniform vec3 uSkyColor;
uniform float uIntensity;


const int MARCH_STEPS = 32;
const int REFINE_STEPS = 5;
const float MARCH_START_DISTANCE = 8.0;



vec3 calcViewPosition(float fragmentDepth)
{
    vec4 ndc = vec4(texCoord.xy, fragmentDepth, 1.0);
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

vec2 sampleMap(vec2 cameraRelativeXZ)
{
    vec2 uv = uCoverageUv.xy + cameraRelativeXZ * uCoverageUv.z;
    return textureLod(uCoverageTexture, uv, 0.0).rg;
}

float surfaceY(vec2 mapSample) { return uHeightMin + mapSample.g * uHeightRange; }

/** 
 * Coverage -> fog thickness. Partially covered areas (the edges of holes, sections fading in)
 * stay mostly hidden, the fog only clears in the upper part of the range.
 */
float fogFromCoverage(float coverage) { return 1.0 - smoothstep(0.35, 1.0, coverage); }

/**
 * Follows a view ray that didn't hit any LOD over the coverage map.
 * If it goes below the estimated terrain surface,
 * returns how "missing" the LODs are at that point.
 */
float marchHole(vec3 rayDir)
{
    float horizontal = length(rayDir.xz);
    if (horizontal < 1.0e-4)
    {
        return 0.0;
    }

    // looking up from above the highest known terrain, nothing to hit
    if (rayDir.y >= 0.0 && uCameraY >= uMaxSurfaceY)
    {
        return 0.0;
    }

    // distances are measured horizontally and spaced exponentially,
    // the map gets coarser with distance anyway
    float invHorizontal = 1.0 / horizontal;
    float stepFactor = pow(max(uMaxDistance, MARCH_START_DISTANCE * 2.0) / MARCH_START_DISTANCE, 1.0 / float(MARCH_STEPS - 1));

    float previousMarchDistance = 0.0;
    float marchDistance = MARCH_START_DISTANCE;
    for (int i = 0; i < MARCH_STEPS; i++)
    {
        vec3 pos = rayDir * (marchDistance * invHorizontal);
        float y = uCameraY + pos.y;
        if (rayDir.y > 0.0 && y > uMaxSurfaceY)
        {
            // the ray left the terrain's height range
            return 0.0;
        }

        if (y <= surfaceY(sampleMap(pos.xz)))
        {
            // refine the hit point
            float low = previousMarchDistance;
            float high = marchDistance;
            for (int r = 0; r < REFINE_STEPS; r++)
            {
                float mid = (low + high) * 0.5;
                vec3 midPos = rayDir * (mid * invHorizontal);
                if (uCameraY + midPos.y <= surfaceY(sampleMap(midPos.xz)))
                {
                    high = mid;
                }
                else
                {
                    low = mid;
                }
            }

            vec3 hitPos = rayDir * (high * invHorizontal);
            return fogFromCoverage(sampleMap(hitPos.xz).r);
        }

        previousMarchDistance = marchDistance;
        marchDistance *= stepFactor;
    }

    return 0.0;
}

void main()
{
    float fragmentDepth = textureLod(uDhDepthTexture, texCoord, 0.0).r;

    bool drawnTo;
    if (uIsReverseZDepth)
    {
        drawnTo = (fragmentDepth > 0.0);
    }
    else
    {
        drawnTo = (fragmentDepth < 1.0);
    }

    float fog;
    vec3 color = uFogColor;
    if (drawnTo)
    {
        // LOD pixel: fade it by how covered its area is,
        // this gives soft edges around holes and the fade-in over time
        vec3 pos = calcViewPosition(fragmentDepth);
        vec2 mapSample = sampleMap(pos.xz);
        fog = fogFromCoverage(mapSample.r);
        
        // only fog terrain: DH also draws things high above the ground (its clouds, beacons...)
        // which would otherwise be fogged by the coverage of the ground below them
        float heightAboveSurface = (uCameraY + pos.y) - surfaceY(mapSample);
        fog *= 1.0 - smoothstep(16.0, 64.0, heightAboveSurface);
    }
    else
    {
        // nothing drawn: either the sky or a hole in the LODs
        vec3 rayDir = normalize(calcViewPosition(0.5));
        fog = marchHole(rayDir);
        
        // the heights inside holes are extrapolated, don't let them fog the sky:
        // only rays near or below the horizon can be hiding missing terrain
        fog *= 1.0 - smoothstep(0.02, 0.15, rayDir.y);

        // match the sky for rays pointing upward (mountains that haven't loaded)
        color = mix(uFogColor, uSkyColor, smoothstep(0.05, 0.5, rayDir.y));
    }

    fragColor = vec4(color, clamp(fog * uIntensity, 0.0, 1.0));
}
