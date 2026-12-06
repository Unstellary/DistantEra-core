package com.seibel.distanthorizons.core.render.renderer;

import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiTerrainBufferContainer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiVertexBufferWrapper;
import com.seibel.distanthorizons.api.objects.math.DhApiVec3i;
import com.seibel.distanthorizons.api.objects.util.IDhApiReadOnlyList;
import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.BufferQuadGroup;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodBufferContainer;
import com.seibel.distanthorizons.core.dependencyInjection.ModAccessorInjector;
import com.seibel.distanthorizons.core.render.RenderBufferHandler;
import com.seibel.distanthorizons.core.wrapperInterfaces.modAccessor.IIrisAccessor;
import it.unimi.dsi.fastutil.ints.IntArrayList;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.ArrayList;

/** Skips groups of LOD quads the camera can't see. */
public abstract class AbstractOcclusionCuller
{
	private static final IIrisAccessor IRIS_ACCESSOR = ModAccessorInjector.INSTANCE.get(IIrisAccessor.class);

	/** 7 quad lists times 4 tiles */
	public static final int GROUPS_PER_SLOT = 28;

	/** doubled whenever every slot is used */
	private static final int INITIAL_SLOT_CAPACITY = 1024;
	/** keeps the textures under the max width */
	private static final int MAX_SLOT_CAPACITY = 65536;
	/** the widest texture every GPU supports */
	private static final int MAX_TEXTURE_WIDTH = 4096;

	/** box min and first quad, box max and quad count, section corner and quad list */
	protected static final int TABLE_TEXELS_PER_GROUP = 3;
	private static final int TABLE_TEXELS_PER_SLOT = GROUPS_PER_SLOT * TABLE_TEXELS_PER_GROUP;
	protected static final int TABLE_SLOT_BYTES = TABLE_TEXELS_PER_SLOT * 4 * Integer.BYTES;

	/** index count, instance count, first index, vertex offset, first instance */
	protected static final int INTS_PER_COMMAND = 5;
	protected static final int SLOT_COMMAND_INTS = GROUPS_PER_SLOT * INTS_PER_COMMAND;
	protected static final int SLOT_COMMAND_BYTES = SLOT_COMMAND_INTS * Integer.BYTES;
	protected static final int COMMAND_SLOTS_PER_ROW = MAX_TEXTURE_WIDTH / SLOT_COMMAND_INTS;

	/** with the group table and commands the test binds 12 textures */
	protected static final int MAX_DEPTH_LEVEL_COUNT = 10;


	private int slotCapacity = 0;
	private IOcclusionCulledBuffer[] slotOwners = new IOcclusionCulledBuffer[0];
	private final IntArrayList freeSlots = new IntArrayList();
	/** slots past this haven't been used yet */
	protected int usedSlotCount = 0;
	/** the slots of the buffers drawn this frame */
	protected final IntArrayList drawnSlots = new IntArrayList();
	private long drawnQuadCount = 0;

	private final ByteBuffer slotTableBuffer = ByteBuffer.allocateDirect(TABLE_SLOT_BYTES).order(ByteOrder.nativeOrder());
	private final ByteBuffer slotCommandsBuffer = ByteBuffer.allocateDirect(SLOT_COMMAND_BYTES).order(ByteOrder.nativeOrder());

	/** picks which visible commands are last frame's */
	protected int frameIndex = 0;
	protected int commandRowCount = 0;



	//==========//
	// GPU work //
	//==========//
	//region

	/** false if this renderer can't draw from commands the GPU writes */
	protected abstract boolean isSupported();

	/** remakes the GPU side of every slot */
	protected abstract void createGpuSlots(int slotCapacity);

	protected abstract void uploadGroupTable(int slot, ByteBuffer table);

	/** goes into last frame's visible commands */
	protected abstract void uploadAllVisibleCommands(int slot, ByteBuffer commands);

	//endregion



	//=======//
	// slots //
	//=======//
	//region

	/** every buffer gets a new slot */
	private void createSlots(int slotCapacity)
	{
		for (IOcclusionCulledBuffer owner : this.slotOwners)
		{
			if (owner != null)
			{
				owner.setOcclusionSlot(-1);
			}
		}

		this.slotCapacity = slotCapacity;
		this.slotOwners = new IOcclusionCulledBuffer[slotCapacity];
		this.freeSlots.clear();
		this.usedSlotCount = 0;
		this.commandRowCount = (slotCapacity + COMMAND_SLOTS_PER_ROW - 1) / COMMAND_SLOTS_PER_ROW;

		this.createGpuSlots(slotCapacity);
	}

	private void writeGroupTable(int slot, ArrayList<BufferQuadGroup> quadGroups, DhApiVec3i sectionCorner)
	{
		ByteBuffer table = this.slotTableBuffer;
		table.clear();
		for (int groupIndex = 0; groupIndex < quadGroups.size(); groupIndex++)
		{
			BufferQuadGroup group = quadGroups.get(groupIndex);
			// grown by a block for sub-block offsets
			table.putInt(group.minX - 1).putInt(group.minY - 1).putInt(group.minZ - 1).putInt(group.firstQuad);
			table.putInt(group.maxX + 1).putInt(group.maxY + 1).putInt(group.maxZ + 1).putInt(group.quadCount);
			table.putInt(sectionCorner.x).putInt(sectionCorner.y).putInt(sectionCorner.z).putInt(group.quadListIndex);
		}
		// unused groups have no quads
		while (table.hasRemaining())
		{
			table.putInt(0);
		}
		table.flip();

		this.uploadGroupTable(slot, table);
	}

	/** new slots draw every group until they're tested */
	private void writeAllVisibleCommands(int slot, ArrayList<BufferQuadGroup> quadGroups)
	{
		ByteBuffer commands = this.slotCommandsBuffer;
		commands.clear();
		for (int groupIndex = 0; groupIndex < quadGroups.size(); groupIndex++)
		{
			BufferQuadGroup group = quadGroups.get(groupIndex);
			// index count, instance count, first index, vertex offset, first instance
			commands.putInt(group.quadCount * 6).putInt(1).putInt(group.firstQuad * 6).putInt(0).putInt(0);
		}
		// unused groups draw nothing
		while (commands.hasRemaining())
		{
			commands.putInt(0);
		}
		commands.flip();

		this.uploadAllVisibleCommands(slot, commands);
	}

	/** returns -1 if every slot is used */
	private int tryCreateSlot(IOcclusionCulledBuffer owner, ArrayList<BufferQuadGroup> quadGroups, DhApiVec3i sectionCorner)
	{
		int slot;
		if (!this.freeSlots.isEmpty())
		{
			slot = this.freeSlots.removeInt(this.freeSlots.size() - 1);
		}
		else if (this.usedSlotCount < this.slotCapacity)
		{
			slot = this.usedSlotCount;
			this.usedSlotCount++;
		}
		else
		{
			return -1;
		}

		this.slotOwners[slot] = owner;
		this.writeGroupTable(slot, quadGroups, sectionCorner);
		this.writeAllVisibleCommands(slot, quadGroups);
		return slot;
	}

	public void releaseSlot(int slot)
	{
		this.slotOwners[slot] = null;
		this.freeSlots.add(slot);
	}

	/** returns false if the slots ran out and can still grow */
	private boolean tryAssignBufferSlots(IDhApiVertexBufferWrapper[] bufferWrappers, ArrayList<ArrayList<BufferQuadGroup>> quadGroupsByBuffer, DhApiVec3i sectionCorner)
	{
		for (int bufferIndex = 0; bufferIndex < bufferWrappers.length; bufferIndex++)
		{
			IOcclusionCulledBuffer buffer = (IOcclusionCulledBuffer) bufferWrappers[bufferIndex];
			if (buffer == null
				|| !buffer.canDraw())
			{
				continue;
			}

			if (buffer.getOcclusionSlot() == -1)
			{
				buffer.setOcclusionSlot(this.tryCreateSlot(buffer, quadGroupsByBuffer.get(bufferIndex), sectionCorner));
				if (buffer.getOcclusionSlot() == -1
					&& this.slotCapacity < MAX_SLOT_CAPACITY)
				{
					return false;
				}
			}

			if (buffer.getOcclusionSlot() != -1)
			{
				this.drawnSlots.add(buffer.getOcclusionSlot());
				this.drawnQuadCount += buffer.getVertexCount() / 4;
			}
		}

		return true;
	}

	/** returns false if the slots ran out and can still grow */
	private boolean tryAssignSlots(IDhApiReadOnlyList<? extends IDhApiTerrainBufferContainer> bufferContainers)
	{
		this.drawnSlots.clear();
		this.drawnQuadCount = 0;

		for (int containerIndex = 0; containerIndex < bufferContainers.size(); containerIndex++)
		{
			LodBufferContainer bufferContainer = (LodBufferContainer) bufferContainers.get(containerIndex);
			DhApiVec3i sectionCorner = bufferContainer.getMinCornerBlockPos();
			if (!this.tryAssignBufferSlots(bufferContainer.getVboOpaqueWrappers(), bufferContainer.opaqueQuadGroupsByBuffer, sectionCorner)
				|| !this.tryAssignBufferSlots(bufferContainer.getVboTransparentWrappers(), bufferContainer.transparentQuadGroupsByBuffer, sectionCorner)
				|| !this.tryAssignBufferSlots(bufferContainer.getVboWithoutSsaoWrappers(), bufferContainer.withoutSsaoQuadGroupsByBuffer, sectionCorner))
			{
				return false;
			}
		}

		RenderBufferHandler.occlusionTotalQuadCount = this.drawnQuadCount;
		return true;
	}

	/** call before the terrain is drawn */
	public void prepareFrame(IDhApiReadOnlyList<? extends IDhApiTerrainBufferContainer> bufferContainers)
	{
		if (this.slotCapacity == 0)
		{
			this.createSlots(INITIAL_SLOT_CAPACITY);
		}
		this.frameIndex++;

		while (!this.tryAssignSlots(bufferContainers))
		{
			this.createSlots(this.slotCapacity * 2);
		}
	}

	//endregion



	//=========//
	// getters //
	//=========//
	//region

	public boolean isEnabled()
	{
		// forced off when this renderer can't cull
		Config.Client.Advanced.Graphics.Experimental.occlusionCulling.setMcVersionOverrideValue(this.isSupported() ? null : false);

		boolean isShadowPass = (IRIS_ACCESSOR != null && IRIS_ACCESSOR.isRenderingShadowPass());
		return Config.Client.Advanced.Graphics.Experimental.occlusionCulling.get()
			// the shadow map needs LODs the camera can't see
			&& !isShadowPass;
	}

	protected static long countVisibleQuads(IntBuffer commands, int[] drawnSlots)
	{
		long visibleQuadCount = 0;
		for (int slot : drawnSlots)
		{
			for (int command = slot * GROUPS_PER_SLOT; command < (slot + 1) * GROUPS_PER_SLOT; command++)
			{
				// index count times instance count
				visibleQuadCount += (long) commands.get(command * INTS_PER_COMMAND) * commands.get(command * INTS_PER_COMMAND + 1) / 6;
			}
		}
		return visibleQuadCount;
	}

	//endregion



}
