package com.seibel.distanthorizons.core.render.renderer;

import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiTerrainBufferContainer;
import it.unimi.dsi.fastutil.ints.IntArrayList;

import java.util.ArrayList;

/** One region's buffers that are culled and drawn together. */
public class OcclusionRegion
{
	public RegionVertexBuffer<?> vertexBuffer = null;
	/** the vertex buffer's version the slots were written for */
	int vertexBufferVersion = -1;
	public final ArrayList<AbstractSectionVertexBuffer<?>> buffers = new ArrayList<>();
	/** its index buffer is long enough for every buffer */
	public AbstractSectionVertexBuffer<?> largestBuffer = null;
	public final IntArrayList slots = new IntArrayList();
	/** a region's containers share their corner and uniforms */
	public IDhApiTerrainBufferContainer firstContainer = null;

	/** this update's buffers */
	final ArrayList<AbstractSectionVertexBuffer<?>> nextBuffers = new ArrayList<>();
	int updateIndex = -1;



	/** false without slots or after the vertices moved */
	public boolean canDrawFromCommands()
	{
		return !this.slots.isEmpty()
			&& this.vertexBufferVersion == this.vertexBuffer.version;
	}

	/** the first of a buffer's commands */
	public int getFirstCommand(int bufferIndex)
	{
		int slot = this.slots.getInt(bufferIndex / AbstractOcclusionCuller.BUFFERS_PER_SLOT);
		return slot * AbstractOcclusionCuller.GROUPS_PER_SLOT
			+ (bufferIndex % AbstractOcclusionCuller.BUFFERS_PER_SLOT) * AbstractOcclusionCuller.GROUPS_PER_BUFFER;
	}

}
