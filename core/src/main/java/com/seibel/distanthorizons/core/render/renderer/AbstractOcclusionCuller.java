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
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.jetbrains.annotations.Nullable;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.function.Function;

/** Skips groups of LOD quads the camera can't see. */
public abstract class AbstractOcclusionCuller
{
	private static final IIrisAccessor IRIS_ACCESSOR = ModAccessorInjector.INSTANCE.get(IIrisAccessor.class);

	/** 7 quad lists times 4 tiles */
	public static final int GROUPS_PER_BUFFER = 28;
	/** one draw covers this many buffers */
	public static final int BUFFERS_PER_SLOT = 16;
	public static final int GROUPS_PER_SLOT = BUFFERS_PER_SLOT * GROUPS_PER_BUFFER;

	/** doubled whenever every slot is used */
	private static final int INITIAL_SLOT_CAPACITY = 64;
	/** keeps the command textures under the max height */
	private static final int MAX_SLOT_CAPACITY = 4096;
	/** the widest texture every GPU supports */
	protected static final int COMMAND_TEXTURE_WIDTH = 4096;

	/** box min and first quad, box max and quad count, section corner and quad list, first vertex */
	protected static final int TABLE_TEXELS_PER_GROUP = 4;
	private static final int TABLE_TEXELS_PER_SLOT = GROUPS_PER_SLOT * TABLE_TEXELS_PER_GROUP;
	protected static final int TABLE_SLOT_BYTES = TABLE_TEXELS_PER_SLOT * 4 * Integer.BYTES;

	/** index count, instance count, first index, vertex offset, first instance */
	protected static final int INTS_PER_COMMAND = 5;
	public static final int COMMAND_BYTES = INTS_PER_COMMAND * Integer.BYTES;
	protected static final int SLOT_COMMAND_INTS = GROUPS_PER_SLOT * INTS_PER_COMMAND;
	protected static final int SLOT_COMMAND_BYTES = SLOT_COMMAND_INTS * Integer.BYTES;

	/** with the group table and commands the test binds 12 textures */
	protected static final int MAX_DEPTH_LEVEL_COUNT = 10;


	private int slotCapacity = 0;
	private final IntArrayList freeSlots = new IntArrayList();
	/** slots past this haven't been used yet */
	protected int usedSlotCount = 0;
	/** the slots drawn this frame */
	protected final IntArrayList drawnSlots = new IntArrayList();
	private long drawnQuadCount = 0;

	private final Long2ObjectOpenHashMap<OcclusionRegion> opaqueRegionsByPos = new Long2ObjectOpenHashMap<>();
	private final Long2ObjectOpenHashMap<OcclusionRegion> transparentRegionsByPos = new Long2ObjectOpenHashMap<>();
	private final Long2ObjectOpenHashMap<OcclusionRegion> withoutSsaoRegionsByPos = new Long2ObjectOpenHashMap<>();
	/** this frame's regions, near to far */
	public final ArrayList<OcclusionRegion> drawnOpaqueRegions = new ArrayList<>();
	public final ArrayList<OcclusionRegion> drawnWithoutSsaoRegions = new ArrayList<>();
	/** this frame's containers with buffers that aren't packed yet */
	public final ArrayList<LodBufferContainer> separateOpaqueContainers = new ArrayList<>();
	public final ArrayList<LodBufferContainer> separateWithoutSsaoContainers = new ArrayList<>();
	private int regionUpdateIndex = 0;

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

	private void clearRegion(OcclusionRegion region)
	{
		this.freeSlots.addAll(region.slots);
		region.slots.clear();

		for (AbstractSectionVertexBuffer<?> buffer : region.buffers)
		{
			buffer.setOcclusionRegion(null, -1);
		}
		region.buffers.clear();
		region.largestBuffer = null;
		region.vertexBuffer = null;
	}

	/** every region gets new slots */
	private void createSlots(int slotCapacity)
	{
		// regions keep their buffers
		for (OcclusionRegion region : this.opaqueRegionsByPos.values())
		{
			region.slots.clear();
		}
		for (OcclusionRegion region : this.transparentRegionsByPos.values())
		{
			region.slots.clear();
		}
		for (OcclusionRegion region : this.withoutSsaoRegionsByPos.values())
		{
			region.slots.clear();
		}

		this.slotCapacity = slotCapacity;
		this.freeSlots.clear();
		this.usedSlotCount = 0;
		this.commandRowCount = (slotCapacity * SLOT_COMMAND_INTS + COMMAND_TEXTURE_WIDTH - 1) / COMMAND_TEXTURE_WIDTH;

		this.createGpuSlots(slotCapacity);
	}

	/** returns -1 if every slot is used */
	private int tryCreateSlot()
	{
		if (!this.freeSlots.isEmpty())
		{
			return this.freeSlots.removeInt(this.freeSlots.size() - 1);
		}
		else if (this.usedSlotCount < this.slotCapacity)
		{
			int slot = this.usedSlotCount;
			this.usedSlotCount++;
			return slot;
		}
		else
		{
			return -1;
		}
	}

	/** new slots draw every group until they're tested */
	private void writeSlot(OcclusionRegion region, int slotIndex)
	{
		ByteBuffer table = this.slotTableBuffer;
		ByteBuffer commands = this.slotCommandsBuffer;
		table.clear();
		commands.clear();

		int firstBuffer = slotIndex * BUFFERS_PER_SLOT;
		int lastBuffer = Math.min(firstBuffer + BUFFERS_PER_SLOT, region.buffers.size());
		for (int bufferIndex = firstBuffer; bufferIndex < lastBuffer; bufferIndex++)
		{
			AbstractSectionVertexBuffer<?> buffer = region.buffers.get(bufferIndex);
			DhApiVec3i sectionCorner = buffer.getSectionCornerBlockPos();
			ArrayList<BufferQuadGroup> quadGroups = buffer.getQuadGroups();
			int firstVertex = buffer.getVertexRange().getFirstVertex();
			for (int groupIndex = 0; groupIndex < GROUPS_PER_BUFFER; groupIndex++)
			{
				if (groupIndex >= quadGroups.size())
				{
					// unused groups have no quads and draw nothing
					for (int i = 0; i < TABLE_TEXELS_PER_GROUP * 4; i++)
					{
						table.putInt(0);
					}
					for (int i = 0; i < INTS_PER_COMMAND; i++)
					{
						commands.putInt(0);
					}
					continue;
				}

				BufferQuadGroup group = quadGroups.get(groupIndex);
				// grown by a block for sub-block offsets
				table.putInt(group.minX - 1).putInt(group.minY - 1).putInt(group.minZ - 1).putInt(group.firstQuad);
				table.putInt(group.maxX + 1).putInt(group.maxY + 1).putInt(group.maxZ + 1).putInt(group.quadCount);
				table.putInt(sectionCorner.x).putInt(sectionCorner.y).putInt(sectionCorner.z).putInt(group.quadListIndex);
				table.putInt(firstVertex).putInt(0).putInt(0).putInt(0);

				// index count, instance count, first index, vertex offset, first instance
				commands.putInt(group.quadCount * 6).putInt(1).putInt(group.firstQuad * 6).putInt(firstVertex).putInt(0);
			}
		}
		// unused buffers draw nothing
		while (table.hasRemaining())
		{
			table.putInt(0);
		}
		while (commands.hasRemaining())
		{
			commands.putInt(0);
		}
		table.flip();
		commands.flip();

		int slot = region.slots.getInt(slotIndex);
		this.uploadGroupTable(slot, table);
		this.uploadAllVisibleCommands(slot, commands);
	}

	private void writeAllSlots(OcclusionRegion region)
	{
		for (int slotIndex = 0; slotIndex < region.slots.size(); slotIndex++)
		{
			this.writeSlot(region, slotIndex);
		}
		region.vertexBufferVersion = region.vertexBuffer.version;
	}

	/** returns false if the slots ran out and can still grow */
	private boolean tryAssignSlots(OcclusionRegion region)
	{
		int slotCount = (region.buffers.size() + BUFFERS_PER_SLOT - 1) / BUFFERS_PER_SLOT;
		for (int slotIndex = 0; slotIndex < slotCount; slotIndex++)
		{
			int slot = this.tryCreateSlot();
			if (slot == -1)
			{
				this.freeSlots.addAll(region.slots);
				region.slots.clear();
				// drawn without culling once the slots can't grow
				return this.slotCapacity >= MAX_SLOT_CAPACITY;
			}
			region.slots.add(slot);
		}

		this.writeAllSlots(region);
		return true;
	}

	/** returns false if the slots ran out and can still grow */
	private boolean tryBuildRegion(OcclusionRegion region)
	{
		region.buffers.addAll(region.nextBuffers);
		if (region.buffers.isEmpty())
		{
			return true;
		}

		for (int bufferIndex = 0; bufferIndex < region.buffers.size(); bufferIndex++)
		{
			AbstractSectionVertexBuffer<?> buffer = region.buffers.get(bufferIndex);
			buffer.setOcclusionRegion(region, bufferIndex);
			region.vertexBuffer = buffer.getVertexRange().region;

			if (region.largestBuffer == null
				|| buffer.getVertexCount() > region.largestBuffer.getVertexCount())
			{
				region.largestBuffer = buffer;
			}
		}

		return this.tryAssignSlots(region);
	}

	/** the order can change as the camera moves */
	private static boolean hasSameBuffers(OcclusionRegion region)
	{
		if (region.buffers.size() != region.nextBuffers.size())
		{
			return false;
		}

		for (AbstractSectionVertexBuffer<?> buffer : region.nextBuffers)
		{
			if (buffer.getOcclusionRegion() != region)
			{
				return false;
			}
		}
		return true;
	}

	private static boolean canDrawAllBuffers(OcclusionRegion region)
	{
		for (AbstractSectionVertexBuffer<?> buffer : region.buffers)
		{
			if (!buffer.canDraw())
			{
				return false;
			}
		}
		return true;
	}

	/** returns false if the slots ran out and can still grow */
	private boolean tryUpdateRegions(
		IDhApiReadOnlyList<? extends IDhApiTerrainBufferContainer> bufferContainers,
		Long2ObjectOpenHashMap<OcclusionRegion> regionsByPos, @Nullable ArrayList<OcclusionRegion> drawnRegions,
		@Nullable ArrayList<LodBufferContainer> separateContainers, Function<LodBufferContainer, IDhApiVertexBufferWrapper[]> getBuffers)
	{
		// this frame's buffers by region
		for (int containerIndex = 0; containerIndex < bufferContainers.size(); containerIndex++)
		{
			LodBufferContainer bufferContainer = (LodBufferContainer) bufferContainers.get(containerIndex);
			OcclusionRegion region = regionsByPos.get(bufferContainer.regionPos);
			if (region == null)
			{
				region = new OcclusionRegion();
				regionsByPos.put(bufferContainer.regionPos, region);
			}

			if (region.updateIndex != this.regionUpdateIndex)
			{
				region.updateIndex = this.regionUpdateIndex;
				region.firstContainer = bufferContainer;
				region.nextBuffers.clear();
				if (drawnRegions != null)
				{
					drawnRegions.add(region);
				}
			}

			IDhApiVertexBufferWrapper[] bufferWrappers = getBuffers.apply(bufferContainer);
			boolean hasSeparateBuffers = false;
			for (int bufferIndex = 0; bufferIndex < bufferWrappers.length; bufferIndex++)
			{
				AbstractSectionVertexBuffer<?> buffer = (AbstractSectionVertexBuffer<?>) bufferWrappers[bufferIndex];
				if (buffer == null
					|| !buffer.canDraw())
				{
					continue;
				}

				// only packed buffers share their region's buffer
				if (buffer.getVertexRange().isPacked())
				{
					region.nextBuffers.add(buffer);
				}
				else
				{
					hasSeparateBuffers = true;
				}
			}

			if (hasSeparateBuffers
				&& separateContainers != null)
			{
				separateContainers.add(bufferContainer);
			}
		}

		Iterator<OcclusionRegion> regionIterator = regionsByPos.values().iterator();
		while (regionIterator.hasNext())
		{
			OcclusionRegion region = regionIterator.next();
			// regions not drawn this frame are kept until a buffer closes
			if (region.updateIndex != this.regionUpdateIndex)
			{
				if (region.buffers.isEmpty()
					|| !canDrawAllBuffers(region))
				{
					this.clearRegion(region);
					regionIterator.remove();
				}
				continue;
			}

			if (!hasSameBuffers(region))
			{
				this.clearRegion(region);
				if (!this.tryBuildRegion(region))
				{
					return false;
				}
			}
			// the slots grew
			else if (region.slots.isEmpty()
				&& !region.buffers.isEmpty())
			{
				if (!this.tryAssignSlots(region))
				{
					return false;
				}
			}
			// the vertices moved
			else if (!region.slots.isEmpty()
				&& region.vertexBufferVersion != region.vertexBuffer.version)
			{
				this.writeAllSlots(region);
			}

			if (!region.slots.isEmpty())
			{
				this.drawnSlots.addAll(region.slots);
				for (AbstractSectionVertexBuffer<?> buffer : region.buffers)
				{
					this.drawnQuadCount += buffer.getVertexCount() / 4;
				}
			}
		}

		return true;
	}

	/** returns false if the slots ran out and can still grow */
	private boolean tryUpdateAllRegions(IDhApiReadOnlyList<? extends IDhApiTerrainBufferContainer> bufferContainers)
	{
		this.regionUpdateIndex++;
		this.drawnSlots.clear();
		this.drawnQuadCount = 0;
		this.drawnOpaqueRegions.clear();
		this.drawnWithoutSsaoRegions.clear();
		this.separateOpaqueContainers.clear();
		this.separateWithoutSsaoContainers.clear();

		if (!this.tryUpdateRegions(bufferContainers, this.opaqueRegionsByPos, this.drawnOpaqueRegions, this.separateOpaqueContainers, LodBufferContainer::getVboOpaqueWrappers)
			|| !this.tryUpdateRegions(bufferContainers, this.transparentRegionsByPos, null, null, LodBufferContainer::getVboTransparentWrappers)
			|| !this.tryUpdateRegions(bufferContainers, this.withoutSsaoRegionsByPos, this.drawnWithoutSsaoRegions, this.separateWithoutSsaoContainers, LodBufferContainer::getVboWithoutSsaoWrappers))
		{
			return false;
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

		while (!this.tryUpdateAllRegions(bufferContainers))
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
