#version 330 core

flat in uint vVisibleCommandValue;
flat in uint vNewlyVisibleCommandValue;

layout(location = 0) out uint visibleCommandValue;
layout(location = 1) out uint newlyVisibleCommandValue;

void main()
{
    visibleCommandValue = vVisibleCommandValue;
    newlyVisibleCommandValue = vNewlyVisibleCommandValue;
}
