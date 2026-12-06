#version 330 core

uniform sampler2D uPreviousLevel;

out float farthestDepth;

/** Keeps the farthest depth of each 2x2 square of the level above. */
void main()
{
    ivec2 previousSize = textureSize(uPreviousLevel, 0);
    ivec2 firstTexel = ivec2(gl_FragCoord.xy) * 2;
    // odd sizes repeat the last texel
    ivec2 lastTexel = min(firstTexel + 1, previousSize - 1);
    
    // reverse Z, the smallest depth is the farthest
    farthestDepth = min(
        min(texelFetch(uPreviousLevel, firstTexel, 0).r, texelFetch(uPreviousLevel, ivec2(lastTexel.x, firstTexel.y), 0).r),
        min(texelFetch(uPreviousLevel, ivec2(firstTexel.x, lastTexel.y), 0).r, texelFetch(uPreviousLevel, lastTexel, 0).r));
}
