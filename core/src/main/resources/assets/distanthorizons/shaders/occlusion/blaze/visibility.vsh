#version 330
// needed for "layout(location = 0)" required as of MC 26.3
#extension GL_ARB_separate_shader_objects : require

// same as terrain/blaze/vert.vsh
layout (std140) uniform vertSharedUniformBlock 
{ 
    bool uIsWhiteWorld;
    
    float uWorldYOffset;
    float uMircoOffset;
    float uEarthRadius;
    
    float uFrameMod8;
    float uViewWidth;
    float uViewHeight;

    ivec3 uCorseCameraPos;
    vec3 uFineCameraPos;
    mat4 uCombinedMatrix;
};

// same as terrain/blaze/frag.fsh
layout (std140) uniform fragUniformBlock
{
    float uClipDistance;
    
    float uNoiseIntensity;
    int uNoiseSteps;
    int uNoiseDropoff;
    bool uDitherDhRendering;
    bool uNoiseEnabled;
};

layout (std140) uniform occlusionUniformBlock
{
    int uDepthLevelCount;
    int uCommandRowCount;
};

// box min and first quad, box max and quad count, section corner and quad list, first vertex
uniform isamplerBuffer uGroupTable;
uniform usamplerBuffer uPreviousVisibleCommands;

// level 0 is DH's depth
uniform sampler2D uDepthLevel0;
uniform sampler2D uDepthLevel1;
uniform sampler2D uDepthLevel2;
uniform sampler2D uDepthLevel3;
uniform sampler2D uDepthLevel4;
uniform sampler2D uDepthLevel5;
uniform sampler2D uDepthLevel6;
uniform sampler2D uDepthLevel7;
uniform sampler2D uDepthLevel8;
uniform sampler2D uDepthLevel9;

layout(location = 0) flat out uint vVisibleCommandValue;
layout(location = 1) flat out uint vNewlyVisibleCommandValue;

/** errs toward visible when the depths are almost equal */
const float DEPTH_MARGIN = 1.0001;
// same as terrain/blaze/vert.vsh
const float FLAT_MODEL_PULL = 0.001;
const float HALF_PI = 1.5707963;



float readDepthLevel(int level, ivec2 texel)
{
    switch (level)
    {
        case 0: return texelFetch(uDepthLevel0, texel, 0).r;
        case 1: return texelFetch(uDepthLevel1, texel, 0).r;
        case 2: return texelFetch(uDepthLevel2, texel, 0).r;
        case 3: return texelFetch(uDepthLevel3, texel, 0).r;
        case 4: return texelFetch(uDepthLevel4, texel, 0).r;
        case 5: return texelFetch(uDepthLevel5, texel, 0).r;
        case 6: return texelFetch(uDepthLevel6, texel, 0).r;
        case 7: return texelFetch(uDepthLevel7, texel, 0).r;
        case 8: return texelFetch(uDepthLevel8, texel, 0).r;
        default: return texelFetch(uDepthLevel9, texel, 0).r;
    }
}

/** the terrain shader's curvature drop and horizontal scale at this distance and height */
vec2 getCurvature(float horizontalDistance, float height)
{
    float localRadius = uEarthRadius + height;
    float phi = horizontalDistance / localRadius;
    float horizontalScale = (phi == 0.0) ? 1.0 : (sin(phi) / phi);
    return vec2((cos(phi) - 1.0) * localRadius, horizontalScale);
}

/** false if the bend is too large to bound */
bool tryBendBox(inout vec3 relativeMin, inout vec3 relativeMax, float minHeight, float maxHeight)
{
    float minRadius = uEarthRadius + minHeight;
    float maxRadius = uEarthRadius + maxHeight;
    float nearestDistance = length(clamp(vec2(0.0), relativeMin.xz, relativeMax.xz));
    float farthestDistance = length(max(abs(relativeMin.xz), abs(relativeMax.xz)));
    // past a quarter turn the bend no longer grows steadily with distance
    if (sign(minRadius) != sign(maxRadius)
        || farthestDistance / min(abs(minRadius), abs(maxRadius)) > HALF_PI)
    {
        return false;
    }
    
    // the bend's extremes are at these points
    vec2 nearLow = getCurvature(nearestDistance, minHeight);
    vec2 nearHigh = getCurvature(nearestDistance, maxHeight);
    vec2 farLow = getCurvature(farthestDistance, minHeight);
    vec2 farHigh = getCurvature(farthestDistance, maxHeight);
    float minDrop = min(min(nearLow.x, nearHigh.x), min(farLow.x, farHigh.x));
    float maxDrop = max(max(nearLow.x, nearHigh.x), max(farLow.x, farHigh.x));
    float minScale = min(min(nearLow.y, nearHigh.y), min(farLow.y, farHigh.y));
    
    relativeMin.y += minDrop;
    relativeMax.y += maxDrop;
    // the bend also pulls points toward the camera
    relativeMin.xz = min(relativeMin.xz, relativeMin.xz * minScale);
    relativeMax.xz = max(relativeMax.xz, relativeMax.xz * minScale);
    return true;
}

/** true if every quad in the group faces away from the camera */
bool isFacingAway(vec3 relativeMin, vec3 relativeMax, int quadList)
{
    switch (quadList)
    {
        case DOWN_QUAD_LIST: return relativeMax.y <= 0.0;
        case UP_QUAD_LIST: return relativeMin.y >= 0.0;
        case NORTH_QUAD_LIST: return relativeMax.z <= 0.0;
        case SOUTH_QUAD_LIST: return relativeMin.z >= 0.0;
        case WEST_QUAD_LIST: return relativeMax.x <= 0.0;
        case EAST_QUAD_LIST: return relativeMin.x >= 0.0;
        // model quads can face any way
        default: return false;
    }
}

/** true if every depth texel the box covers is nearer than the box */
bool isBehindOtherLods(vec2 minScreen, vec2 maxScreen, float nearestDepth)
{
    vec2 depthSize = vec2(textureSize(uDepthLevel0, 0));
    // one extra pixel on each side covers the TAA jitter
    ivec2 minPixel = ivec2(clamp(floor((minScreen + 1.0) * 0.5 * depthSize) - 1.0, vec2(0.0), depthSize - 1.0));
    ivec2 maxPixel = ivec2(clamp(floor((maxScreen + 1.0) * 0.5 * depthSize) + 1.0, vec2(0.0), depthSize - 1.0));
    
    // the first level where the box covers at most 4x4 texels
    int level = 0;
    while (level < uDepthLevelCount - 1
        && ((maxPixel.x >> level) - (minPixel.x >> level) > 3 || (maxPixel.y >> level) - (minPixel.y >> level) > 3))
    {
        level++;
    }
    ivec2 minTexel = minPixel >> level;
    ivec2 maxTexel = maxPixel >> level;
    if (maxTexel.x - minTexel.x > 3
        || maxTexel.y - minTexel.y > 3)
    {
        return false;
    }
    
    // reverse Z, bigger is nearer
    float hiddenDepth = nearestDepth * DEPTH_MARGIN;
    for (int y = minTexel.y; y <= maxTexel.y; y++)
    {
        for (int x = minTexel.x; x <= maxTexel.x; x++)
        {
            if (readDepthLevel(level, ivec2(x, y)) <= hiddenDepth)
            {
                return false;
            }
        }
    }
    return true;
}

bool isGroupVisible(vec3 relativeMin, vec3 relativeMax, float minHeight, float maxHeight, int quadList)
{
    bool curved = (uEarthRadius < -1.0 || uEarthRadius > 1.0);
    if (curved)
    {
        if (!tryBendBox(relativeMin, relativeMax, minHeight, maxHeight))
        {
            return true;
        }
    }
    // the curvature tilts faces
    else if (isFacingAway(relativeMin, relativeMax, quadList))
    {
        return false;
    }
    
    if (quadList == MODEL_QUAD_LIST)
    {
        relativeMin = min(relativeMin, relativeMin * (1.0 - FLAT_MODEL_PULL));
        relativeMax = max(relativeMax, relativeMax * (1.0 - FLAT_MODEL_PULL));
    }
    
    bool allInsideNearClip = (uClipDistance > 0.0);
    bool allLeft = true;
    bool allRight = true;
    bool allBelow = true;
    bool allAbove = true;
    bool allBehind = true;
    bool anyBehindCamera = false;
    vec2 minScreen = vec2(1.0e30);
    vec2 maxScreen = vec2(-1.0e30);
    float nearestDepth = 0.0;
    for (int i = 0; i < 8; i++)
    {
        vec3 corner = vec3(
            ((i & 1) != 0) ? relativeMax.x : relativeMin.x,
            ((i & 2) != 0) ? relativeMax.y : relativeMin.y,
            ((i & 4) != 0) ? relativeMax.z : relativeMin.z);
        
        allInsideNearClip = allInsideNearClip && (length(corner) < uClipDistance);
        
        vec4 clipPos = uCombinedMatrix * vec4(corner, 1.0);
        allLeft = allLeft && (clipPos.x < -clipPos.w);
        allRight = allRight && (clipPos.x > clipPos.w);
        allBelow = allBelow && (clipPos.y < -clipPos.w);
        allAbove = allAbove && (clipPos.y > clipPos.w);
        allBehind = allBehind && (clipPos.w <= 0.0);
        
        if (clipPos.w <= 0.0)
        {
            anyBehindCamera = true;
        }
        else
        {
            vec3 screenPos = clipPos.xyz / clipPos.w;
            minScreen = min(minScreen, screenPos.xy);
            maxScreen = max(maxScreen, screenPos.xy);
            // reverse Z, bigger is nearer
            nearestDepth = max(nearestDepth, screenPos.z);
        }
    }
    
    if (allInsideNearClip
        || allLeft || allRight || allBelow || allAbove || allBehind)
    {
        return false;
    }
    if (anyBehindCamera)
    {
        // can't be placed on screen
        return true;
    }
    
    return !isBehindOtherLods(minScreen, maxScreen, nearestDepth);
}

/** One point per draw command int. */
void main()
{
    gl_PointSize = 1.0;
    
    int vertexIndex;
    #ifdef VULKAN
    vertexIndex = gl_VertexIndex;
    #else
    vertexIndex = gl_VertexID;
    #endif
    
    int group = vertexIndex / INTS_PER_COMMAND;
    int commandInt = vertexIndex % INTS_PER_COMMAND;
    
    int tableIndex = group * TABLE_TEXELS_PER_GROUP;
    ivec4 boxMinAndFirstQuad = texelFetch(uGroupTable, tableIndex);
    ivec4 boxMaxAndQuadCount = texelFetch(uGroupTable, tableIndex + 1);
    ivec4 sectionCornerAndQuadList = texelFetch(uGroupTable, tableIndex + 2);
    int firstVertex = texelFetch(uGroupTable, tableIndex + 3).x;
    int quadCount = boxMaxAndQuadCount.w;
    
    bool visible = false;
    if (quadCount != 0)
    {
        // same as the terrain shader
        ivec3 sectionOffset = sectionCornerAndQuadList.xyz - uCorseCameraPos;
        vec3 relativeMin = vec3(sectionOffset + boxMinAndFirstQuad.xyz) - uFineCameraPos;
        vec3 relativeMax = vec3(sectionOffset + boxMaxAndQuadCount.xyz) - uFineCameraPos;
        // the terrain shader's vertex height
        float minHeight = float(boxMinAndFirstQuad.y) + uWorldYOffset;
        float maxHeight = float(boxMaxAndQuadCount.y) + uWorldYOffset;
        visible = isGroupVisible(relativeMin, relativeMax, minHeight, maxHeight, sectionCornerAndQuadList.w);
    }
    
    ivec2 commandTexel = ivec2(vertexIndex % COMMAND_TEXTURE_WIDTH, vertexIndex / COMMAND_TEXTURE_WIDTH);
    
    // index count, instance count, first index, vertex offset, first instance
    uint commandValue = 0u;
    uint newlyVisibleCommandValue = 0u;
    if (commandInt == 0)
    {
        commandValue = uint(quadCount * 6);
        newlyVisibleCommandValue = commandValue;
    }
    else if (commandInt == 1)
    {
        bool previouslyVisible = (texelFetch(uPreviousVisibleCommands, vertexIndex).r != 0u);
        commandValue = visible ? 1u : 0u;
        newlyVisibleCommandValue = (visible && !previouslyVisible) ? 1u : 0u;
    }
    else if (commandInt == 2)
    {
        commandValue = uint(boxMinAndFirstQuad.w * 6);
        newlyVisibleCommandValue = commandValue;
    }
    else if (commandInt == 3)
    {
        commandValue = uint(firstVertex);
        newlyVisibleCommandValue = commandValue;
    }
    vVisibleCommandValue = commandValue;
    vNewlyVisibleCommandValue = newlyVisibleCommandValue;
    
    vec2 targetSize = vec2(COMMAND_TEXTURE_WIDTH, uCommandRowCount);
    gl_Position = vec4((vec2(commandTexel) + 0.5) / targetSize * 2.0 - 1.0, 0.0, 1.0);
}
