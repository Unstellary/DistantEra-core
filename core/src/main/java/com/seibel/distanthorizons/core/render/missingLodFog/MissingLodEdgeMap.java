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

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * DistantEra: for each horizontal direction around the camera,
 * the distance to the first area without LODs (the "edge"). <br><br>
 *
 * The fog then works like vanilla's render distance fog: it only depends on how far
 * a pixel is horizontally compared to the edge in its direction. There is no height involved,
 * so it can't create walls or ceilings over areas whose terrain is unknown. <br><br>
 *
 * The edges are found by marching {@link MissingLodCoverageMap}'s raw (unblurred) coverage outward,
 * then smoothed across neighboring directions and over time:
 * the fog moves back smoothly when LODs arrive and comes in quickly when an area goes missing. <br><br>
 *
 * Backend independent, only used on the render thread.
 */
public class MissingLodEdgeMap
{
	/** where the edges are searched, implemented by {@link MissingLodCoverageMap} */
	public interface ICoverageSource
	{
		/** unblurred coverage (0-1) at the given world position */
		float getRawCoverage(double worldX, double worldZ);
		/** resolution of the coverage data */
		int getTexelWidthInBlocks();
	}
	
	/** number of directions around the camera, also the texture's width */
	public static final int SECTOR_COUNT = 1024;

	/** coverage below this counts as missing */
	private static final float MISSING_COVERAGE = 0.5f;
	/** smaller holes (in blocks along the ray) are ignored, a single missing texel shouldn't fog everything behind it */
	private static final int MIN_HOLE_LENGTH_IN_BLOCKS = 32;
	/** directions averaged on each side of a sector to soften the edge between directions */
	private static final int ANGULAR_BLUR_RADIUS = 2;
	/** new holes need to be hidden quickly, LODs appearing can fade in slowly */
	private static final float APPROACH_SPEED_MULTIPLIER = 4.0f;
	/** time constant multiplier: ~95% of the way after "fadeInSeconds" */
	private static final float RECEDE_RATE = 3.0f;


	private final float[] targetEdge = new float[SECTOR_COUNT];
	private final float[] currentEdge = new float[SECTOR_COUNT];
	private final float[] scratch = new float[SECTOR_COUNT];
	private final float[] sectorCos = new float[SECTOR_COUNT];
	private final float[] sectorSin = new float[SECTOR_COUNT];

	private final ByteBuffer textureData = ByteBuffer.allocateDirect(SECTOR_COUNT * Float.BYTES).order(ByteOrder.nativeOrder());

	/** edges at or beyond this distance never show any fog */
	private float noEdgeDistance = Float.MAX_VALUE;
	/** jump straight to the next computed edges instead of fading */
	private boolean snapPending = true;
	private long lastFrameNs = 0;
	private boolean textureDirty = true;
	private boolean anyEdgeVisible = false;



	//=============//
	// constructor //
	//=============//
	//region

	public MissingLodEdgeMap()
	{
		for (int i = 0; i < SECTOR_COUNT; i++)
		{
			// sector i is centered on the angle atan2(z, x) the shader computes
			double angle = (i + 0.5) / SECTOR_COUNT * Math.PI * 2.0;
			this.sectorCos[i] = (float) Math.cos(angle);
			this.sectorSin[i] = (float) Math.sin(angle);
		}
	}

	//endregion



	//========//
	// update //
	//========//
	//region

	/** The next computed edges are used directly, without fading, IE after a teleport or a level change. */
	public void snapNextUpdate() { this.snapPending = true; }

	/**
	 * Must be called once per frame on the render thread, after {@link MissingLodCoverageMap#update}.
	 *
	 * @param recomputeTargets true when the coverage map's targets changed
	 * @param startDistance blocks closer than this are drawn by vanilla Minecraft and never searched
	 * @param radiusInBlocks the LOD render distance
	 * @param transitionWidth width of the fog's soft start before the edge
	 */
	public void update(
		ICoverageSource coverageMap, boolean recomputeTargets,
		double cameraX, double cameraZ,
		float startDistance, float radiusInBlocks, float transitionWidth,
		float fadeInSeconds, long nowNs)
	{
		// past this the fog is fully gone (it starts transitionWidth before the edge)
		this.noEdgeDistance = radiusInBlocks + transitionWidth + 1.0f;

		boolean snap = false;
		if (recomputeTargets)
		{
			this.computeTargets(coverageMap, cameraX, cameraZ, startDistance, radiusInBlocks);
			snap = this.snapPending;
			this.snapPending = false;
		}
		
		this.advance(fadeInSeconds, snap, nowNs);
	}

	private void computeTargets(ICoverageSource coverageMap, double cameraX, double cameraZ, float startDistance, float radiusInBlocks)
	{
		int texelWidth = coverageMap.getTexelWidthInBlocks();
		float step = Math.max(4.0f, texelWidth * 0.5f);
		float minHoleLength = Math.max(MIN_HOLE_LENGTH_IN_BLOCKS, texelWidth);

		for (int sector = 0; sector < SECTOR_COUNT; sector++)
		{
			float dirX = this.sectorCos[sector];
			float dirZ = this.sectorSin[sector];

			float edge = this.noEdgeDistance;
			float holeStart = -1.0f;
			for (float distance = Math.max(0.0f, startDistance); distance <= radiusInBlocks; distance += step)
			{
				double worldX = cameraX + dirX * distance;
				double worldZ = cameraZ + dirZ * distance;
				if (coverageMap.getRawCoverage(worldX, worldZ) < MISSING_COVERAGE)
				{
					if (holeStart < 0.0f)
					{
						holeStart = distance;
					}
					if (distance - holeStart + step >= minHoleLength)
					{
						edge = holeStart;
						break;
					}
				}
				else
				{
					holeStart = -1.0f;
				}
			}
			this.targetEdge[sector] = edge;
		}

		// a min filter followed by a box blur: the fog never pulls back from a hole
		// because of a neighboring direction, and the edge doesn't jump between directions
		float[] values = this.targetEdge;
		float[] temp = this.scratch;
		for (int sector = 0; sector < SECTOR_COUNT; sector++)
		{
			float min = values[sector];
			for (int offset = -ANGULAR_BLUR_RADIUS; offset <= ANGULAR_BLUR_RADIUS; offset++)
			{
				min = Math.min(min, values[Math.floorMod(sector + offset, SECTOR_COUNT)]);
			}
			temp[sector] = min;
		}
		for (int sector = 0; sector < SECTOR_COUNT; sector++)
		{
			float sum = 0.0f;
			for (int offset = -ANGULAR_BLUR_RADIUS; offset <= ANGULAR_BLUR_RADIUS; offset++)
			{
				sum += temp[Math.floorMod(sector + offset, SECTOR_COUNT)];
			}
			values[sector] = sum / (ANGULAR_BLUR_RADIUS * 2 + 1);
		}
	}

	private void advance(float fadeInSeconds, boolean snapToTarget, long nowNs)
	{
		float deltaSeconds = (this.lastFrameNs == 0) ? 0.0f : (nowNs - this.lastFrameNs) / 1_000_000_000.0f;
		deltaSeconds = Math.max(0.0f, Math.min(deltaSeconds, 0.25f));
		this.lastFrameNs = nowNs;

		boolean snap = snapToTarget || fadeInSeconds <= 0.0f;

		float recedeFactor = snap ? 1.0f : (float) (1.0 - Math.exp(-deltaSeconds * RECEDE_RATE / fadeInSeconds));
		float approachFactor = snap ? 1.0f : (float) (1.0 - Math.exp(-deltaSeconds * RECEDE_RATE * APPROACH_SPEED_MULTIPLIER / fadeInSeconds));

		boolean changed = false;
		boolean anyVisible = false;
		for (int sector = 0; sector < SECTOR_COUNT; sector++)
		{
			float current = this.currentEdge[sector];
			float target = this.targetEdge[sector];
			float next;
			if (snap)
			{
				next = target;
			}
			else if (target > current)
			{
				// LODs arrived, the fog moves back
				next = current + (target - current) * recedeFactor;
				if (target - next < 0.5f)
				{
					next = target;
				}
			}
			else
			{
				// an area went missing, the fog comes in
				next = current + (target - current) * approachFactor;
				if (next - target < 0.5f)
				{
					next = target;
				}
			}

			if (next != current)
			{
				this.currentEdge[sector] = next;
				changed = true;
			}
			anyVisible |= (next < this.noEdgeDistance);
		}

		this.anyEdgeVisible = anyVisible;
		if (changed)
		{
			this.textureData.clear();
			this.textureData.asFloatBuffer().put(this.currentEdge);
			this.textureDirty = true;
		}
	}

	//endregion



	//=========//
	// getters //
	//=========//
	//region

	/** @return true if the fog is visible in at least one direction */
	public boolean isAnyEdgeVisible() { return this.anyEdgeVisible; }

	/** @return the current (smoothed) edge distance of a sector, for tests */
	public float getEdgeDistance(int sector) { return this.currentEdge[Math.floorMod(sector, SECTOR_COUNT)]; }

	/** @return true once after the texture data changed */
	public boolean consumeTextureDirty()
	{
		boolean dirty = this.textureDirty;
		this.textureDirty = false;
		return dirty;
	}

	/** R32F, {@link #SECTOR_COUNT} x 1, sector i covers the angles atan2(z, x) in [i, i+1] * 2pi / SECTOR_COUNT */
	public ByteBuffer getTextureData() { return this.textureData; }

	//endregion

}
