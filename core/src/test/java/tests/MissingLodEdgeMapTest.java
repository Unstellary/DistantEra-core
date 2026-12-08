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

package tests;

import com.seibel.distanthorizons.core.render.missingLodFog.MissingLodEdgeMap;
import org.junit.Assert;
import org.junit.Test;

/** DistantEra: edge distances used by the missing LOD fog. */
public class MissingLodEdgeMapTest
{
	private static final float RADIUS = 2048;
	private static final float TRANSITION = 128;
	private static final float NO_EDGE = RADIUS + TRANSITION + 1;
	private static final long SECOND = 1_000_000_000L;

	/** sector index for a direction given as an angle in degrees (0 = +X, 90 = +Z) */
	private static int sector(double degrees) { return (int) Math.floor(degrees / 360.0 * MissingLodEdgeMap.SECTOR_COUNT); }

	private static MissingLodEdgeMap.ICoverageSource source(java.util.function.BiPredicate<Double, Double> isCovered)
	{
		return new MissingLodEdgeMap.ICoverageSource()
		{
			@Override public float getRawCoverage(double worldX, double worldZ) { return isCovered.test(worldX, worldZ) ? 1.0f : 0.0f; }
			@Override public int getTexelWidthInBlocks() { return 16; }
		};
	}

	private static void update(MissingLodEdgeMap map, MissingLodEdgeMap.ICoverageSource source, boolean recompute, float startDistance, long nowNs)
	{ map.update(source, recompute, 0, 0, startDistance, RADIUS, TRANSITION, 1.5f, nowNs); }



	@Test
	public void everythingLoadedHasNoEdge()
	{
		MissingLodEdgeMap map = new MissingLodEdgeMap();
		update(map, source((x, z) -> true), true, 0, SECOND);

		Assert.assertFalse(map.isAnyEdgeVisible());
		for (int sector = 0; sector < MissingLodEdgeMap.SECTOR_COUNT; sector++)
		{
			Assert.assertEquals(NO_EDGE, map.getEdgeDistance(sector), 0.01f);
		}
	}

	@Test
	public void edgeIsTheFirstMissingAreaInEachDirection()
	{
		// loaded within 500 blocks of the camera, nothing beyond (like the edge of an explored area)
		MissingLodEdgeMap map = new MissingLodEdgeMap();
		update(map, source((x, z) -> x * x + z * z < 500 * 500), true, 0, SECOND);

		Assert.assertTrue(map.isAnyEdgeVisible());
		for (double degrees : new double[] { 0, 45, 90, 180, 270, 359 })
		{
			Assert.assertEquals("direction " + degrees, 500, map.getEdgeDistance(sector(degrees)), 12);
		}
	}

	@Test
	public void holeOnlyAffectsItsDirection()
	{
		// a missing area east of the camera (+X), between 300 and 600 blocks
		MissingLodEdgeMap map = new MissingLodEdgeMap();
		update(map, source((x, z) -> !(x > 300 && x < 600 && Math.abs(z) < 100)), true, 0, SECOND);

		Assert.assertEquals(300, map.getEdgeDistance(sector(0)), 12);
		// west, north and south see everything loaded
		Assert.assertEquals(NO_EDGE, map.getEdgeDistance(sector(180)), 0.01f);
		Assert.assertEquals(NO_EDGE, map.getEdgeDistance(sector(90)), 0.01f);
		Assert.assertEquals(NO_EDGE, map.getEdgeDistance(sector(270)), 0.01f);
	}

	@Test
	public void smallHolesAreIgnored()
	{
		// a single missing 16 block texel on the +X axis
		MissingLodEdgeMap map = new MissingLodEdgeMap();
		update(map, source((x, z) -> !(x >= 400 && x < 416 && z >= 0 && z < 16)), true, 0, SECOND);

		Assert.assertEquals(NO_EDGE, map.getEdgeDistance(sector(1)), 0.01f);
		Assert.assertFalse(map.isAnyEdgeVisible());
	}

	@Test
	public void areasDrawnByVanillaAreSkipped()
	{
		// LODs still missing right next to the camera (inside vanilla's render distance)
		MissingLodEdgeMap map = new MissingLodEdgeMap();
		update(map, source((x, z) -> x * x + z * z > 100 * 100), true, 192, SECOND);

		Assert.assertFalse(map.isAnyEdgeVisible());
	}

	@Test
	public void fogRecedesSmoothlyAndComesBackQuickly()
	{
		MissingLodEdgeMap map = new MissingLodEdgeMap();
		MissingLodEdgeMap.ICoverageSource small = source((x, z) -> x * x + z * z < 500 * 500);
		MissingLodEdgeMap.ICoverageSource large = source((x, z) -> x * x + z * z < 1500 * 1500);
		int east = sector(0);

		long now = SECOND;
		update(map, small, true, 0, now);
		Assert.assertEquals(500, map.getEdgeDistance(east), 12);

		// LODs arrive: after a tenth of a second the fog moved back, but not all the way
		now += SECOND / 10;
		update(map, large, true, 0, now);
		float afterTenth = map.getEdgeDistance(east);
		Assert.assertTrue("moved back: " + afterTenth, afterTenth > 520);
		Assert.assertTrue("not instantly: " + afterTenth, afterTenth < 1400);

		// after the fade time it's (almost) there
		for (int i = 0; i < 20; i++)
		{
			now += SECOND / 10;
			update(map, large, false, 0, now);
		}
		Assert.assertEquals(1500, map.getEdgeDistance(east), 30);

		// an area goes missing again: the fog comes back faster than it left
		now += SECOND / 10;
		update(map, small, true, 0, now);
		float comingBack = map.getEdgeDistance(east);
		float recededBy = afterTenth - 500;
		float approachedBy = 1500 - comingBack;
		Assert.assertTrue("approach " + approachedBy + " faster than recede " + recededBy, approachedBy > recededBy);
	}

	@Test
	public void snapAfterTeleport()
	{
		MissingLodEdgeMap map = new MissingLodEdgeMap();
		update(map, source((x, z) -> x * x + z * z < 500 * 500), true, 0, SECOND);

		map.snapNextUpdate();
		update(map, source((x, z) -> x * x + z * z < 1500 * 1500), true, 0, SECOND + SECOND / 60);
		Assert.assertEquals(1500, map.getEdgeDistance(sector(0)), 12);
	}

}
