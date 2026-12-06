package com.seibel.distanthorizons.core.render.renderer;

import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiVertexBufferWrapper;

/** A vertex buffer the occlusion culler can give a slot. */
public interface IOcclusionCulledBuffer extends IDhApiVertexBufferWrapper
{
	/** -1 if this buffer isn't culled */
	int getOcclusionSlot();
	void setOcclusionSlot(int slot);

	/** false if this buffer can't be drawn right now */
	boolean canDraw();
}
