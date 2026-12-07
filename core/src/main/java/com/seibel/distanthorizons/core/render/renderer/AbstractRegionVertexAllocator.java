package com.seibel.distanthorizons.core.render.renderer;

import com.seibel.distanthorizons.api.objects.math.DhApiVec3i;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet;

import java.nio.ByteBuffer;
import java.util.concurrent.TimeUnit;

/** Gives each new section buffer its own GPU buffer, then packs regions that stopped changing into one. */
public abstract class AbstractRegionVertexAllocator<TBuffer>
{
	/** how long a region has to stay unchanged before it's packed */
	private static final long SETTLE_NANOS = TimeUnit.SECONDS.toNanos(1);
	/** limits the copying each frame */
	private static final long PACK_BYTES_PER_FRAME = 64L * 1024 * 1024;

	private final Long2ObjectOpenHashMap<RegionVertexBuffer<TBuffer>> regionsByPos = new Long2ObjectOpenHashMap<>();
	/** regions with separate buffers or freed space */
	private final ObjectLinkedOpenHashSet<RegionVertexBuffer<TBuffer>> unpackedRegions = new ObjectLinkedOpenHashSet<>();



	//==========//
	// GPU work //
	//==========//
	//region

	protected abstract TBuffer createBuffer(long byteCount);

	protected abstract void writeBuffer(TBuffer buffer, ByteBuffer data);

	protected abstract void copyBuffer(TBuffer source, long sourceOffset, TBuffer destination, long destinationOffset, long byteCount);

	protected abstract void closeBuffer(TBuffer buffer);

	//endregion



	//=========//
	// regions //
	//=========//
	//region

	/** vertex offsets have to land on a whole vertex */
	private static long alignToVertex(long byteOffset, int bytesPerVertex) { return (byteOffset + bytesPerVertex - 1) / bytesPerVertex * bytesPerVertex; }

	/** makes the positions relative to the region's corner */
	private static void rebasePositions(ByteBuffer vertexData, int bytesPerVertex, int offsetX, int offsetZ)
	{
		// x is a vertex's first short, z its third
		for (int byteIndex = vertexData.position(); byteIndex < vertexData.limit(); byteIndex += bytesPerVertex)
		{
			vertexData.putShort(byteIndex, (short) (vertexData.getShort(byteIndex) + offsetX));
			vertexData.putShort(byteIndex + 4, (short) (vertexData.getShort(byteIndex + 4) + offsetZ));
		}
	}

	/** call on the render thread */
	public RegionVertexBuffer.Range<TBuffer> allocate(long regionPos, DhApiVec3i sectionCornerBlockPos, ByteBuffer vertexData, int bytesPerVertex)
	{
		RegionVertexBuffer<TBuffer> region = this.regionsByPos.get(regionPos);
		if (region == null)
		{
			region = new RegionVertexBuffer<>(regionPos);
			this.regionsByPos.put(regionPos, region);
		}

		int offsetX = sectionCornerBlockPos.x - DhSectionPos.getMinCornerBlockX(regionPos);
		int offsetZ = sectionCornerBlockPos.z - DhSectionPos.getMinCornerBlockZ(regionPos);
		rebasePositions(vertexData, bytesPerVertex, offsetX, offsetZ);

		// drawn on its own until the region is packed
		long byteCount = vertexData.remaining();
		TBuffer separateBuffer = this.createBuffer(byteCount);
		this.writeBuffer(separateBuffer, vertexData);

		RegionVertexBuffer.Range<TBuffer> range = new RegionVertexBuffer.Range<>(region, separateBuffer, byteCount, bytesPerVertex);
		region.ranges.add(range);
		region.lastChangeNanos = System.nanoTime();
		this.unpackedRegions.add(region);
		return range;
	}

	/** call on the render thread */
	public void free(RegionVertexBuffer.Range<TBuffer> range)
	{
		RegionVertexBuffer<TBuffer> region = range.region;
		region.ranges.remove(range);
		if (range.isPacked())
		{
			region.freedByteCount += range.byteCount;
		}
		else
		{
			this.closeBuffer(range.separateBuffer);
		}

		if (region.ranges.isEmpty())
		{
			if (region.buffer != null)
			{
				this.closeBuffer(region.buffer);
				region.buffer = null;
			}
			region.version++;
			this.regionsByPos.remove(region.regionPos);
			this.unpackedRegions.remove(region);
		}
		else
		{
			region.lastChangeNanos = System.nanoTime();
			this.unpackedRegions.add(region);
		}
	}

	/** returns how many bytes it copied */
	private long pack(RegionVertexBuffer<TBuffer> region)
	{
		long byteCount = 0;
		boolean hasSeparateBuffers = false;
		for (RegionVertexBuffer.Range<TBuffer> range : region.ranges)
		{
			byteCount = alignToVertex(byteCount, range.bytesPerVertex) + range.byteCount;
			hasSeparateBuffers |= !range.isPacked();
		}

		// already packed without gaps
		if (!hasSeparateBuffers
			&& region.freedByteCount == 0)
		{
			return 0;
		}

		TBuffer newBuffer = this.createBuffer(byteCount);
		long byteOffset = 0;
		for (RegionVertexBuffer.Range<TBuffer> range : region.ranges)
		{
			byteOffset = alignToVertex(byteOffset, range.bytesPerVertex);
			this.copyBuffer(range.getBuffer(), range.byteOffset, newBuffer, byteOffset, range.byteCount);
			if (!range.isPacked())
			{
				this.closeBuffer(range.separateBuffer);
				range.separateBuffer = null;
			}
			range.byteOffset = byteOffset;
			byteOffset += range.byteCount;
		}

		if (region.buffer != null)
		{
			this.closeBuffer(region.buffer);
		}
		region.buffer = newBuffer;
		region.bufferByteCount = byteCount;
		region.freedByteCount = 0;
		region.version++;
		return byteCount;
	}

	/** call once a frame on the render thread, before drawing */
	public void packRegions()
	{
		long nowNanos = System.nanoTime();
		long copiedByteCount = 0;
		ObjectIterator<RegionVertexBuffer<TBuffer>> regionIterator = this.unpackedRegions.iterator();
		while (regionIterator.hasNext()
			&& copiedByteCount < PACK_BYTES_PER_FRAME)
		{
			RegionVertexBuffer<TBuffer> region = regionIterator.next();
			boolean settled = (nowNanos - region.lastChangeNanos >= SETTLE_NANOS);
			// freed space isn't kept while a region keeps changing
			boolean mostlyFreed = (region.freedByteCount * 2 > region.bufferByteCount);
			if (settled || mostlyFreed)
			{
				copiedByteCount += this.pack(region);
				regionIterator.remove();
			}
		}
	}

	//endregion



}
