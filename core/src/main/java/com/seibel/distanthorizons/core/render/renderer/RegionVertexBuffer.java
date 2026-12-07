package com.seibel.distanthorizons.core.render.renderer;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;

/** Nearby sections' vertices, packed into one buffer once they stop changing. */
public class RegionVertexBuffer<TBuffer>
{
	final long regionPos;
	/** null until the region is first packed */
	@Nullable
	TBuffer buffer = null;
	long bufferByteCount = 0;
	/** the buffer's bytes whose sections were freed */
	long freedByteCount = 0;
	/** changes whenever the packed ranges move */
	int version = 0;
	final ArrayList<Range<TBuffer>> ranges = new ArrayList<>();
	/** when a section was last added or freed */
	long lastChangeNanos = 0;



	RegionVertexBuffer(long regionPos) { this.regionPos = regionPos; }

	public TBuffer getBuffer() { return this.buffer; }



	/** One section buffer's vertices. */
	public static class Range<TBuffer>
	{
		public final RegionVertexBuffer<TBuffer> region;
		final long byteCount;
		final int bytesPerVertex;
		/** its own buffer until the region is packed */
		@Nullable
		TBuffer separateBuffer;
		long byteOffset = 0;

		Range(RegionVertexBuffer<TBuffer> region, TBuffer separateBuffer, long byteCount, int bytesPerVertex)
		{
			this.region = region;
			this.separateBuffer = separateBuffer;
			this.byteCount = byteCount;
			this.bytesPerVertex = bytesPerVertex;
		}

		public boolean isPacked() { return this.separateBuffer == null; }
		public TBuffer getBuffer() { return this.isPacked() ? this.region.buffer : this.separateBuffer; }
		public int getFirstVertex() { return (int) (this.byteOffset / this.bytesPerVertex); }
	}

}
