/*
 *    This file is part of DistantEra, a fork of the Distant Horizons mod,
 *    licensed under the GNU LGPL v3 License.
 *
 *    Copyright (C) 2026 DistantEra contributors
 *
 *    This program is free software: you can redistribute it and/or modify
 *    it under the terms of the GNU Lesser General Public License as published by
 *    the Free Software Foundation, version 3.
 *
 *    This program is distributed in the hope that it will be useful,
 *    but WITHOUT ANY WARRANTY; without even the implied warranty of
 *    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *    GNU Lesser General Public License for more details.
 *
 *    You should have received a copy of the GNU Lesser General Public License
 *    along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.seibel.distanthorizons.core.render.missingLodFog;

import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.LodBufferContainer;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.render.QuadTree.LodQuadTree;
import com.seibel.distanthorizons.core.render.QuadTree.LodRenderSection;
import com.seibel.distanthorizons.core.util.LodUtil;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IClientLevelWrapper;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;

/**
 * DistantEra: low resolution, top-down map of which areas around the camera have LODs. <br><br>
 *
 * Each texel covers a square of {@link #getTexelWidthInBlocks()} blocks and stores:
 * <ul>
 *     <li><b>R</b>: how much of the texel is covered by rendered, generated LOD data (0-1),
 *     faded over time so LODs appearing don't "pop";</li>
 *     <li><b>G</b>: an estimate of the terrain surface height, normalized to the level's height range.
 *     Texels without data get a height extrapolated from their neighbors so rays
 *     crossing a hole can be stopped at a plausible ground level.</li>
 * </ul>
 *
 * The map is addressed toroidally (world texel coordinate modulo {@link #SIZE}),
 * so moving the camera never requires shifting the data: the GPU texture
 * uses {@code GL_REPEAT} and is sampled with world coordinates. <br><br>
 *
 * Everything here is backend independent and only runs on the render thread.
 */
public class MissingLodCoverageMap implements MissingLodEdgeMap.ICoverageSource
{
	/** texels along one side of the map */
	public static final int SIZE = 256;
	private static final int TEXEL_COUNT = SIZE * SIZE;
	/** bytes per texel in {@link #getTextureData()}: two unsigned normalized shorts (RG16) */
	public static final int BYTES_PER_TEXEL = 4;

	private static final int MIN_TEXEL_WIDTH_IN_BLOCKS = 16;
	/** the quad tree is only updated every 100ms, no need to re-rasterize more often */
	private static final long TARGET_UPDATE_INTERVAL_NS = 100_000_000L;
	/** new holes need to be hidden quickly, LODs appearing can fade in slowly */
	private static final float DECREASE_SPEED_MULTIPLIER = 4.0f;
	private static final int HEIGHT_FILL_PASSES = 16;
	/** used when nothing better is known */
	private static final float FALLBACK_SURFACE_HEIGHT = 63.0f;
	private static final float FULLY_COVERED = 0.999f;


	private final float[] currentCoverage = new float[TEXEL_COUNT];
	private final float[] targetCoverage = new float[TEXEL_COUNT];
	/** coverage targets before blurring, used to find the edges (see {@link MissingLodEdgeMap}) */
	private final float[] rawCoverage = new float[TEXEL_COUNT];
	private final float[] surfaceHeight = new float[TEXEL_COUNT];
	/** world texel position each array index currently represents, used to detect texels that wrapped around */
	private final long[] texelWorldKey = new long[TEXEL_COUNT];
	private final float[] scratch = new float[TEXEL_COUNT];
	private final float[] scratch2 = new float[TEXEL_COUNT];

	private final ByteBuffer textureData = ByteBuffer.allocateDirect(TEXEL_COUNT * BYTES_PER_TEXEL).order(ByteOrder.nativeOrder());
	private final ArrayList<LodRenderSection> sectionList = new ArrayList<>();

	private IClientLevelWrapper level = null;
	private int texelWidth = -1;
	private int levelMinY = 0;
	private int levelHeight = 1;

	private long lastTargetUpdateNs = 0;
	private long lastFrameNs = 0;
	/** true until the first targets have been computed after a settings change */
	private boolean snapToTarget = false;
	/** set when the map was reset (new level, render distance change), until read */
	private boolean wasReset = true;

	private boolean textureDirty = true;
	private boolean anyMissing = true;
	private float maxSurfaceY = FALLBACK_SURFACE_HEIGHT;



	//=============//
	// constructor //
	//=============//
	//region

	public MissingLodCoverageMap() { Arrays.fill(this.texelWorldKey, Long.MIN_VALUE); }

	//endregion



	//========//
	// update //
	//========//
	//region

	/**
	 * Updates the coverage targets (throttled) and advances the time fade. <br>
	 * Must be called once per frame on the render thread before the texture data is read.
	 *
	 * @return true if the coverage targets were recomputed this frame
	 */
	public boolean update(IClientLevelWrapper level, LodQuadTree quadTree, double cameraX, double cameraZ, long nowNs)
	{
		int radiusInBlocks = Config.Client.Advanced.Graphics.Quality.lodChunkRenderDistanceRadius.get() * LodUtil.CHUNK_WIDTH;
		int texelWidth = computeTexelWidth(radiusInBlocks);

		boolean forceTargetUpdate = false;
		if (level != this.level)
		{
			// new level: start fully fogged and let LODs fade in as they load
			this.level = level;
			this.levelMinY = level.getMinHeight();
			this.levelHeight = Math.max(1, level.getMaxHeight());
			this.texelWidth = texelWidth;
			Arrays.fill(this.currentCoverage, 0.0f);
			Arrays.fill(this.texelWorldKey, Long.MIN_VALUE);
			forceTargetUpdate = true;
			this.snapToTarget = false;
			this.lastFrameNs = nowNs;
			this.wasReset = true;
		}
		else if (texelWidth != this.texelWidth)
		{
			// render distance change: avoid a fog flash
			this.texelWidth = texelWidth;
			Arrays.fill(this.texelWorldKey, Long.MIN_VALUE);
			forceTargetUpdate = true;
			this.snapToTarget = true;
			this.wasReset = true;
		}


		boolean targetsUpdated = false;
		if (forceTargetUpdate
			|| nowNs - this.lastTargetUpdateNs >= TARGET_UPDATE_INTERVAL_NS)
		{
			this.lastTargetUpdateNs = nowNs;
			this.updateTargets(quadTree, cameraX, cameraZ, radiusInBlocks);
			targetsUpdated = true;
		}

		boolean coverageChanged = this.advanceFade(nowNs);
		if (targetsUpdated || coverageChanged)
		{
			this.writeTextureData();
		}
		return targetsUpdated;
	}

	private static int computeTexelWidth(int radiusInBlocks)
	{
		// the map must contain the whole LOD render distance plus a small margin
		int requiredWidth = (int) Math.ceil(radiusInBlocks * 2.2);
		int texelWidth = MIN_TEXEL_WIDTH_IN_BLOCKS;
		while (texelWidth * SIZE < requiredWidth)
		{
			texelWidth *= 2;
		}
		return texelWidth;
	}

	private void updateTargets(LodQuadTree quadTree, double cameraX, double cameraZ, int radiusInBlocks)
	{
		final int texelWidth = this.texelWidth;
		final int halfSize = SIZE / 2;
		final int cameraTexelX = Math.floorDiv((int) Math.floor(cameraX), texelWidth);
		final int cameraTexelZ = Math.floorDiv((int) Math.floor(cameraZ), texelWidth);
		final int windowMinX = cameraTexelX - halfSize;
		final int windowMinZ = cameraTexelZ - halfSize;

		float[] coveredArea = this.scratch;
		Arrays.fill(coveredArea, 0.0f);
		Arrays.fill(this.surfaceHeight, Float.NaN);


		//=======================//
		// rasterize the sections //
		//=======================//

		quadTree.populateListWithEnabledRenderSections(this.sectionList);
		for (int i = 0; i < this.sectionList.size(); i++)
		{
			LodRenderSection section = this.sectionList.get(i);
			if (section == null)
			{
				continue;
			}

			LodBufferContainer container = section.renderBufferContainer;
			SectionCoverageInfo info = section.coverageInfo;
			if (container == null
				|| !container.buffersUploaded
				|| info == null)
			{
				continue;
			}

			int sectionMinX = DhSectionPos.getMinCornerBlockX(section.pos);
			int sectionMinZ = DhSectionPos.getMinCornerBlockZ(section.pos);
			int cellWidth = DhSectionPos.getBlockWidth(section.pos) / SectionCoverageInfo.CELLS_PER_AXIS;

			for (int cellX = 0; cellX < SectionCoverageInfo.CELLS_PER_AXIS; cellX++)
			{
				for (int cellZ = 0; cellZ < SectionCoverageInfo.CELLS_PER_AXIS; cellZ++)
				{
					this.rasterizeCell(
						sectionMinX + cellX * cellWidth, sectionMinZ + cellZ * cellWidth, cellWidth,
						info.getGeneratedFraction(cellX, cellZ), info.getSurfaceHeight(cellX, cellZ),
						windowMinX, windowMinZ, coveredArea);
				}
			}
		}
		this.sectionList.clear();



		//===================//
		// coverage targets //
		//===================//

		final float texelArea = (float) texelWidth * texelWidth;
		final double maxCoverageDistance = radiusInBlocks + texelWidth;
		for (int relX = 0; relX < SIZE; relX++)
		{
			int worldTexelX = windowMinX + relX;
			double centerOffsetX = (worldTexelX + 0.5) * texelWidth - cameraX;

			for (int relZ = 0; relZ < SIZE; relZ++)
			{
				int worldTexelZ = windowMinZ + relZ;
				int index = toIndex(worldTexelX, worldTexelZ);

				double centerOffsetZ = (worldTexelZ + 0.5) * texelWidth - cameraZ;
				float coverage;
				if (centerOffsetX * centerOffsetX + centerOffsetZ * centerOffsetZ > maxCoverageDistance * maxCoverageDistance)
				{
					// outside the LOD render distance, the far fade already handles this area
					coverage = 1.0f;
				}
				else
				{
					coverage = Math.min(1.0f, coveredArea[index] / texelArea);
				}
				this.targetCoverage[index] = coverage;
				this.rawCoverage[index] = coverage;
			}
		}

		int blurRadius = Math.round(Config.Client.Advanced.Graphics.Fog.MissingLodFog.transitionWidth.get() / (float) texelWidth);
		blurRadius = Math.max(0, Math.min(blurRadius, 8));
		if (blurRadius > 0)
		{
			boxBlur(this.targetCoverage, this.scratch2, blurRadius);
		}

		this.fillMissingHeights();



		//===================================//
		// handle texels that wrapped around //
		//===================================//

		for (int relX = 0; relX < SIZE; relX++)
		{
			int worldTexelX = windowMinX + relX;
			for (int relZ = 0; relZ < SIZE; relZ++)
			{
				int worldTexelZ = windowMinZ + relZ;
				int index = toIndex(worldTexelX, worldTexelZ);
				long key = ((long) worldTexelX << 32) | (worldTexelZ & 0xFFFF_FFFFL);
				if (this.texelWorldKey[index] != key)
				{
					boolean firstFill = (this.texelWorldKey[index] == Long.MIN_VALUE) && !this.snapToTarget;
					this.texelWorldKey[index] = key;
					if (!firstFill)
					{
						// this texel just entered the map at its edge (far outside the view)
						// or the settings changed, there's nothing to fade from
						this.currentCoverage[index] = this.targetCoverage[index];
					}
				}
			}
		}
		this.snapToTarget = false;
	}

	private void rasterizeCell(
		int cellMinX, int cellMinZ, int cellWidth,
		float generatedFraction, short surfaceY,
		int windowMinX, int windowMinZ, float[] coveredArea)
	{
		if (generatedFraction <= 0.0f)
		{
			return;
		}

		final int texelWidth = this.texelWidth;
		int cellMaxX = cellMinX + cellWidth; // exclusive
		int cellMaxZ = cellMinZ + cellWidth;

		int texelMinX = Math.max(Math.floorDiv(cellMinX, texelWidth), windowMinX);
		int texelMaxX = Math.min(Math.floorDiv(cellMaxX - 1, texelWidth), windowMinX + SIZE - 1);
		int texelMinZ = Math.max(Math.floorDiv(cellMinZ, texelWidth), windowMinZ);
		int texelMaxZ = Math.min(Math.floorDiv(cellMaxZ - 1, texelWidth), windowMinZ + SIZE - 1);

		for (int texelX = texelMinX; texelX <= texelMaxX; texelX++)
		{
			int overlapX = Math.min(cellMaxX, (texelX + 1) * texelWidth) - Math.max(cellMinX, texelX * texelWidth);
			for (int texelZ = texelMinZ; texelZ <= texelMaxZ; texelZ++)
			{
				int overlapZ = Math.min(cellMaxZ, (texelZ + 1) * texelWidth) - Math.max(cellMinZ, texelZ * texelWidth);
				int index = toIndex(texelX, texelZ);

				coveredArea[index] += generatedFraction * overlapX * overlapZ;

				if (surfaceY != SectionCoverageInfo.UNKNOWN_HEIGHT)
				{
					float currentHeight = this.surfaceHeight[index];
					if (Float.isNaN(currentHeight) || surfaceY > currentHeight)
					{
						this.surfaceHeight[index] = surfaceY;
					}
				}
			}
		}
	}

	/** Separable box blur on the toroidal array, the result is written back into {@code values}. */
	private static void boxBlur(float[] values, float[] temp, int radius)
	{
		float normalize = 1.0f / (radius * 2 + 1);

		// along X
		for (int z = 0; z < SIZE; z++)
		{
			float sum = 0;
			for (int dx = -radius; dx <= radius; dx++)
			{
				sum += values[z * SIZE + Math.floorMod(dx, SIZE)];
			}
			for (int x = 0; x < SIZE; x++)
			{
				temp[z * SIZE + x] = sum * normalize;
				sum += values[z * SIZE + Math.floorMod(x + radius + 1, SIZE)];
				sum -= values[z * SIZE + Math.floorMod(x - radius, SIZE)];
			}
		}

		// along Z
		for (int x = 0; x < SIZE; x++)
		{
			float sum = 0;
			for (int dz = -radius; dz <= radius; dz++)
			{
				sum += temp[Math.floorMod(dz, SIZE) * SIZE + x];
			}
			for (int z = 0; z < SIZE; z++)
			{
				// never let the blur increase coverage over an actual hole by more than half,
				// otherwise thin holes would be completely hidden from the fog
				values[z * SIZE + x] = Math.min(sum * normalize, values[z * SIZE + x] + 0.5f);
				sum += temp[Math.floorMod(z + radius + 1, SIZE) * SIZE + x];
				sum -= temp[Math.floorMod(z - radius, SIZE) * SIZE + x];
			}
		}
	}

	/**
	 * Texels without LOD data get a height extrapolated from their neighbors,
	 * that way a ray passing over a hole stops roughly where the ground would be.
	 */
	private void fillMissingHeights()
	{
		float[] heights = this.surfaceHeight;
		float[] next = this.scratch2;

		double knownSum = 0;
		int knownCount = 0;
		float maxY = Float.NEGATIVE_INFINITY;
		for (int i = 0; i < TEXEL_COUNT; i++)
		{
			float height = heights[i];
			if (!Float.isNaN(height))
			{
				knownSum += height;
				knownCount++;
				maxY = Math.max(maxY, height);
			}
		}

		float fallbackHeight = (knownCount != 0) ? (float) (knownSum / knownCount) : FALLBACK_SURFACE_HEIGHT;
		this.maxSurfaceY = (knownCount != 0) ? maxY : fallbackHeight;
		if (knownCount == TEXEL_COUNT)
		{
			return;
		}

		for (int pass = 0; pass < HEIGHT_FILL_PASSES; pass++)
		{
			boolean anyUnknown = false;
			for (int z = 0; z < SIZE; z++)
			{
				for (int x = 0; x < SIZE; x++)
				{
					int index = z * SIZE + x;
					float height = heights[index];
					if (!Float.isNaN(height))
					{
						next[index] = height;
						continue;
					}

					float sum = 0;
					int count = 0;
					float neighbor;
					neighbor = heights[z * SIZE + ((x + 1) & (SIZE - 1))];        if (!Float.isNaN(neighbor)) { sum += neighbor; count++; }
					neighbor = heights[z * SIZE + ((x - 1) & (SIZE - 1))];        if (!Float.isNaN(neighbor)) { sum += neighbor; count++; }
					neighbor = heights[((z + 1) & (SIZE - 1)) * SIZE + x];        if (!Float.isNaN(neighbor)) { sum += neighbor; count++; }
					neighbor = heights[((z - 1) & (SIZE - 1)) * SIZE + x];        if (!Float.isNaN(neighbor)) { sum += neighbor; count++; }

					if (count != 0)
					{
						next[index] = sum / count;
					}
					else
					{
						next[index] = Float.NaN;
						anyUnknown = true;
					}
				}
			}
			System.arraycopy(next, 0, heights, 0, TEXEL_COUNT);

			if (!anyUnknown)
			{
				return;
			}
		}

		for (int i = 0; i < TEXEL_COUNT; i++)
		{
			if (Float.isNaN(heights[i]))
			{
				heights[i] = fallbackHeight;
			}
		}
	}

	/** @return true if any texel changed */
	private boolean advanceFade(long nowNs)
	{
		float deltaSeconds = (this.lastFrameNs == 0) ? 0.0f : (nowNs - this.lastFrameNs) / 1_000_000_000.0f;
		deltaSeconds = Math.max(0.0f, Math.min(deltaSeconds, 0.25f));
		this.lastFrameNs = nowNs;

		float fadeSeconds = Config.Client.Advanced.Graphics.Fog.MissingLodFog.fadeInSeconds.get().floatValue();
		float increaseStep = (fadeSeconds <= 0.0f) ? 1.0f : deltaSeconds / fadeSeconds;
		float decreaseStep = Math.min(1.0f, increaseStep * DECREASE_SPEED_MULTIPLIER);

		boolean changed = false;
		boolean anyMissing = false;
		for (int i = 0; i < TEXEL_COUNT; i++)
		{
			float current = this.currentCoverage[i];
			float target = this.targetCoverage[i];
			if (current < target)
			{
				current = Math.min(target, current + increaseStep);
			}
			else if (current > target)
			{
				current = Math.max(target, current - decreaseStep);
			}

			if (current != this.currentCoverage[i])
			{
				this.currentCoverage[i] = current;
				changed = true;
			}
			anyMissing |= (current < FULLY_COVERED);
		}
		this.anyMissing = anyMissing;
		return changed;
	}

	private void writeTextureData()
	{
		ByteBuffer buffer = this.textureData;
		buffer.clear();
		float heightScale = 1.0f / this.levelHeight;
		for (int i = 0; i < TEXEL_COUNT; i++)
		{
			float coverage = Math.max(0.0f, Math.min(1.0f, this.currentCoverage[i]));
			float height = (this.surfaceHeight[i] - this.levelMinY) * heightScale;
			height = Math.max(0.0f, Math.min(1.0f, height));

			buffer.putShort((short) Math.round(coverage * 65535.0f));
			buffer.putShort((short) Math.round(height * 65535.0f));
		}
		buffer.flip();
		this.textureDirty = true;
	}

	private static int toIndex(int worldTexelX, int worldTexelZ) { return (worldTexelZ & (SIZE - 1)) * SIZE + (worldTexelX & (SIZE - 1)); }

	//endregion



	//=========//
	// getters //
	//=========//
	//region

	/** @return true if some area inside the LOD render distance is (partially) missing */
	public boolean isAnyAreaMissing() { return this.anyMissing; }

	@Override
	public int getTexelWidthInBlocks() { return this.texelWidth; }
	
	/**
	 * Unblurred, not faded coverage target (0-1) of the texel containing the given position.
	 * Only valid within the LOD render distance of the camera position given to the last {@link #update}.
	 */
	@Override
	public float getRawCoverage(double worldX, double worldZ)
	{
		int texelX = Math.floorDiv((int) Math.floor(worldX), this.texelWidth);
		int texelZ = Math.floorDiv((int) Math.floor(worldZ), this.texelWidth);
		return this.rawCoverage[toIndex(texelX, texelZ)];
	}
	
	/** @return true once after the map was reset (new level, render distance change) */
	public boolean consumeReset()
	{
		boolean reset = this.wasReset;
		this.wasReset = false;
		return reset;
	}
	/** @return the world width covered by one repetition of the texture */
	public int getMapWidthInBlocks() { return this.texelWidth * SIZE; }

	/**
	 * The texture is sampled with: {@code uv = offset + cameraRelativePos / mapWidth}. <br>
	 * Computing the offset in double precision avoids float precision issues far from the origin.
	 */
	public float getUvOffset(double cameraPos)
	{
		double mapWidth = this.getMapWidthInBlocks();
		double uv = cameraPos / mapWidth;
		return (float) (uv - Math.floor(uv));
	}

	public int getLevelMinY() { return this.levelMinY; }
	public int getLevelHeight() { return this.levelHeight; }
	public float getMaxSurfaceY() { return this.maxSurfaceY; }

	/** @return true once after the texture data changed */
	public boolean consumeTextureDirty()
	{
		boolean dirty = this.textureDirty;
		this.textureDirty = false;
		return dirty;
	}

	/** RG16 (unsigned normalized) texel data, {@link #SIZE}x{@link #SIZE}, rows along Z. */
	public ByteBuffer getTextureData() { return this.textureData; }

	//endregion

}
