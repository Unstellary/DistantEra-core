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

import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiWorldGenerationStep;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.dataObjects.render.ColumnRenderSource;
import com.seibel.distanthorizons.core.dataObjects.render.columnViews.ColumnRenderView;
import com.seibel.distanthorizons.core.util.RenderDataPointUtil;
import org.jetbrains.annotations.Nullable;

/**
 * DistantEra: small, immutable summary of a render section used by the missing LOD fog. <br><br>
 *
 * The section's 64x64 columns are grouped into {@link #CELLS_PER_AXIS}^2 cells.
 * For each cell we keep:
 * <ul>
 *     <li>the fraction of columns that have been generated (0-255),</li>
 *     <li>the highest LOD surface Y in world coordinates (or {@link #UNKNOWN_HEIGHT}).</li>
 * </ul>
 *
 * This lets the coverage map know which parts of the world actually have
 * LOD data without having to look at the full data again on the render thread.
 */
public final class SectionCoverageInfo
{
	public static final int CELLS_PER_AXIS = 8;
	public static final int CELL_COUNT = CELLS_PER_AXIS * CELLS_PER_AXIS;
	/** number of data columns along one side of a cell */
	private static final int COLUMNS_PER_CELL = FullDataSourceV2.WIDTH / CELLS_PER_AXIS;

	public static final short UNKNOWN_HEIGHT = Short.MIN_VALUE;

	/** used when a section has no data at all (nothing in the database yet) */
	public static final SectionCoverageInfo EMPTY = new SectionCoverageInfo(new byte[CELL_COUNT], filledHeights());


	/** generated fraction per cell, unsigned byte 0-255, indexed [x * CELLS_PER_AXIS + z] */
	private final byte[] generatedFraction;
	/** highest surface world Y per cell, indexed [x * CELLS_PER_AXIS + z] */
	private final short[] surfaceHeight;



	//=============//
	// constructor //
	//=============//
	//region

	private SectionCoverageInfo(byte[] generatedFraction, short[] surfaceHeight)
	{
		this.generatedFraction = generatedFraction;
		this.surfaceHeight = surfaceHeight;
	}

	private static short[] filledHeights()
	{
		short[] heights = new short[CELL_COUNT];
		java.util.Arrays.fill(heights, UNKNOWN_HEIGHT);
		return heights;
	}

	/**
	 * @param fullDataSource the section's full data, used for the generation state
	 * @param renderSource the section's render data, used for the surface height, can be null
	 */
	public static SectionCoverageInfo create(FullDataSourceV2 fullDataSource, @Nullable ColumnRenderSource renderSource)
	{
		byte[] generatedFraction = new byte[CELL_COUNT];
		short[] surfaceHeight = filledHeights();

		int columnCount = fullDataSource.columnGenerationSteps.size();
		int columnsPerCell = COLUMNS_PER_CELL * COLUMNS_PER_CELL;

		try (ColumnRenderView columnView = (renderSource != null) ? ColumnRenderView.getPooled() : null)
		{
			for (int cellX = 0; cellX < CELLS_PER_AXIS; cellX++)
			{
				for (int cellZ = 0; cellZ < CELLS_PER_AXIS; cellZ++)
				{
					int generatedCount = 0;
					int maxY = UNKNOWN_HEIGHT;

					for (int x = cellX * COLUMNS_PER_CELL; x < (cellX + 1) * COLUMNS_PER_CELL; x++)
					{
						for (int z = cellZ * COLUMNS_PER_CELL; z < (cellZ + 1) * COLUMNS_PER_CELL; z++)
						{
							int columnIndex = FullDataSourceV2.relativePosToIndex(x, z);
							if (columnIndex < columnCount
								&& fullDataSource.columnGenerationSteps.getByte(columnIndex) != EDhApiWorldGenerationStep.EMPTY.value)
							{
								generatedCount++;
							}

							if (columnView != null)
							{
								maxY = Math.max(maxY, getColumnTopY(renderSource, columnView, x, z));
							}
						}
					}

					int cellIndex = cellX * CELLS_PER_AXIS + cellZ;
					generatedFraction[cellIndex] = (byte) Math.round(255.0f * generatedCount / columnsPerCell);
					surfaceHeight[cellIndex] = (short) maxY;
				}
			}
		}

		return new SectionCoverageInfo(generatedFraction, surfaceHeight);
	}

	private static int getColumnTopY(ColumnRenderSource renderSource, ColumnRenderView columnView, int x, int z)
	{
		int maxY = UNKNOWN_HEIGHT;
		try
		{
			renderSource.populateColumnView(columnView, x, z);
		}
		catch (IllegalArgumentException e)
		{
			return maxY;
		}

		for (int i = 0; i < columnView.size; i++)
		{
			long dataPoint = columnView.get(i);
			if (!RenderDataPointUtil.doesDataPointExist(dataPoint))
			{
				break;
			}
			if (RenderDataPointUtil.hasZeroHeight(dataPoint))
			{
				continue;
			}

			maxY = Math.max(maxY, RenderDataPointUtil.getYMax(dataPoint) + renderSource.yOffset);
		}
		return maxY;
	}

	//endregion



	//=========//
	// getters //
	//=========//
	//region

	/** @return 0.0 - 1.0 */
	public float getGeneratedFraction(int cellX, int cellZ) { return (this.generatedFraction[cellX * CELLS_PER_AXIS + cellZ] & 0xFF) / 255.0f; }

	/** @return the world Y or {@link #UNKNOWN_HEIGHT} */
	public short getSurfaceHeight(int cellX, int cellZ) { return this.surfaceHeight[cellX * CELLS_PER_AXIS + cellZ]; }

	//endregion

}
