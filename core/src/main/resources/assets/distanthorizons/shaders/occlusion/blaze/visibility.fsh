#version 330
// needed for "layout(location = 0)" required as of MC 26.3
#extension GL_ARB_separate_shader_objects : require

layout(location = 0) flat in uint vVisibleCommandValue;
layout(location = 1) flat in uint vNewlyVisibleCommandValue;

layout(location = 0) out uint visibleCommandValue;
layout(location = 1) out uint newlyVisibleCommandValue;

void main()
{
    visibleCommandValue = vVisibleCommandValue;
    newlyVisibleCommandValue = vNewlyVisibleCommandValue;
}
