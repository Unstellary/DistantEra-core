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

import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.pos.blockPos.DhBlockPos2D;
import com.seibel.distanthorizons.core.render.CameraZoom;
import com.seibel.distanthorizons.core.render.ZoomCone;
import com.seibel.distanthorizons.core.render.ZoomStateMachine;
import org.junit.Assert;
import org.junit.Test;

/** DistantEra: tests the zoom quantization, hysteresis and grace period logic. */
public class ZoomStateMachineTest
{
	private static final double BASE = 2.0;
	/** 4 detail levels, 2 steps each */
	private static final int MAX_STEPS = 8;
	private static final double CONE_TAN = 0.2;



	//=================//
	// step hysteresis //
	//=================//

	@Test
	public void enterAndExitThresholds()
	{
		// below the enter threshold nothing happens
		Assert.assertEquals(0, ZoomStateMachine.calculateStep(0, 1.0, BASE, MAX_STEPS));
		Assert.assertEquals(0, ZoomStateMachine.calculateStep(0, 1.1, BASE, MAX_STEPS)); // vanilla FOV effects
		Assert.assertEquals(0, ZoomStateMachine.calculateStep(0, 1.45, BASE, MAX_STEPS));

		// entering the zoom always gives at least one step
		Assert.assertEquals(1, ZoomStateMachine.calculateStep(0, 1.5, BASE, MAX_STEPS));

		// once zoomed, the zoom stays on until the lower exit threshold
		Assert.assertEquals(1, ZoomStateMachine.calculateStep(1, 1.45, BASE, MAX_STEPS));
		Assert.assertEquals(1, ZoomStateMachine.calculateStep(1, 1.31, BASE, MAX_STEPS));
		Assert.assertEquals(0, ZoomStateMachine.calculateStep(1, 1.29, BASE, MAX_STEPS));

		// FOV increases (IE sprinting) and invalid values are never zooms
		Assert.assertEquals(0, ZoomStateMachine.calculateStep(0, 0.8, BASE, MAX_STEPS));
		Assert.assertEquals(0, ZoomStateMachine.calculateStep(3, 0.8, BASE, MAX_STEPS));
		Assert.assertEquals(0, ZoomStateMachine.calculateStep(0, Double.NaN, BASE, MAX_STEPS));
	}

	@Test
	public void quantizedSteps()
	{
		// base 2 with 2 steps per level: step N = 2^(N/2)
		Assert.assertEquals(2, ZoomStateMachine.calculateStep(0, 2.0, BASE, MAX_STEPS));
		Assert.assertEquals(3, ZoomStateMachine.calculateStep(0, 2.9, BASE, MAX_STEPS));
		Assert.assertEquals(4, ZoomStateMachine.calculateStep(0, 4.0, BASE, MAX_STEPS));
		// vanilla spyglass (~11.4x at 70 FOV)
		Assert.assertEquals(7, ZoomStateMachine.calculateStep(0, 11.4, BASE, MAX_STEPS));

		// clamped to the max
		Assert.assertEquals(MAX_STEPS, ZoomStateMachine.calculateStep(0, 1000.0, BASE, MAX_STEPS));
		Assert.assertEquals(2, ZoomStateMachine.calculateStep(5, 1000.0, BASE, 2));

		Assert.assertEquals(1.0, ZoomStateMachine.stepToMagnification(0, BASE), 0.0001);
		Assert.assertEquals(Math.sqrt(2.0), ZoomStateMachine.stepToMagnification(1, BASE), 0.0001);
		Assert.assertEquals(16.0, ZoomStateMachine.stepToMagnification(8, BASE), 0.0001);
	}

	@Test
	public void stepHysteresis()
	{
		// step 4 = 4x
		int step = ZoomStateMachine.calculateStep(0, 4.0, BASE, MAX_STEPS);
		Assert.assertEquals(4, step);

		// hovering just below the step boundary doesn't drop the step
		// (raw step 3.9 and 3.6)
		step = ZoomStateMachine.calculateStep(step, Math.pow(2.0, 3.9 / 2.0), BASE, MAX_STEPS);
		Assert.assertEquals(4, step);
		step = ZoomStateMachine.calculateStep(step, Math.pow(2.0, 3.6 / 2.0), BASE, MAX_STEPS);
		Assert.assertEquals(4, step);

		// clearly below the boundary drops the step
		step = ZoomStateMachine.calculateStep(step, Math.pow(2.0, 3.4 / 2.0), BASE, MAX_STEPS);
		Assert.assertEquals(3, step);

		// going back up to just below 4 doesn't change anything
		step = ZoomStateMachine.calculateStep(step, Math.pow(2.0, 3.95 / 2.0), BASE, MAX_STEPS);
		Assert.assertEquals(3, step);

		// zooming in is applied immediately
		step = ZoomStateMachine.calculateStep(step, Math.pow(2.0, 6.1 / 2.0), BASE, MAX_STEPS);
		Assert.assertEquals(6, step);
	}

	@Test
	public void jitterDoesNotChangeSnapshot()
	{
		ZoomStateMachine machine = new ZoomStateMachine();
		CameraZoom first = update(machine, 4.0, 1.0, 0.0, 5_000, 0);
		Assert.assertTrue(first.isZoomed());
		Assert.assertEquals(4, first.activeCone.step);

		// small magnification changes (IE a zoom animation settling) don't create new snapshots
		for (int i = 1; i < 20; i++)
		{
			double jitter = 4.0 * (1.0 + ((i % 2 == 0) ? 0.05 : -0.05));
			CameraZoom next = update(machine, jitter, 1.0, 0.0, 5_000, i * 16L);
			Assert.assertSame(first, next);
		}
	}



	//==============//
	// grace period //
	//==============//

	@Test
	public void retainedAfterUnzoom()
	{
		ZoomStateMachine machine = new ZoomStateMachine();
		CameraZoom zoomed = update(machine, 11.4, 1.0, 0.0, 5_000, 0);
		Assert.assertEquals(7, zoomed.activeCone.step);

		// un-zoom
		CameraZoom unzoomed = update(machine, 1.0, 1.0, 0.0, 5_000, 1_000);
		Assert.assertFalse(unzoomed.isZoomed());
		Assert.assertTrue(unzoomed.isBoostingDetail());
		Assert.assertNotNull(unzoomed.retainedCone);
		Assert.assertEquals(7, unzoomed.retainedCone.step);
		Assert.assertFalse("retained cones are never used for prioritizing", unzoomed.shouldPrioritize());

		// still retained just before the grace period ends
		Assert.assertTrue(update(machine, 1.0, 1.0, 0.0, 5_000, 5_999).isBoostingDetail());

		// dropped after the grace period
		CameraZoom expired = update(machine, 1.0, 1.0, 0.0, 5_000, 6_000);
		Assert.assertSame(CameraZoom.NOT_ZOOMED, expired);
	}

	@Test
	public void retentionDisabled()
	{
		ZoomStateMachine machine = new ZoomStateMachine();
		update(machine, 11.4, 1.0, 0.0, 0, 0);
		CameraZoom unzoomed = update(machine, 1.0, 1.0, 0.0, 0, 16);
		Assert.assertSame(CameraZoom.NOT_ZOOMED, unzoomed);
	}

	@Test
	public void gradualZoomOutKeepsStrongestCone()
	{
		ZoomStateMachine machine = new ZoomStateMachine();
		update(machine, 16.0, 1.0, 0.0, 5_000, 0);

		// a zoom mod animating the zoom out over several frames
		update(machine, 6.0, 1.0, 0.0, 5_000, 16);
		update(machine, 2.5, 1.0, 0.0, 5_000, 32);
		CameraZoom unzoomed = update(machine, 1.0, 1.0, 0.0, 5_000, 48);

		Assert.assertNotNull(unzoomed.retainedCone);
		Assert.assertEquals(8, unzoomed.retainedCone.step);

		// the grace period is counted from when the strongest cone was retained
		Assert.assertTrue(update(machine, 1.0, 1.0, 0.0, 5_000, 5_015).isBoostingDetail());
		Assert.assertFalse(update(machine, 1.0, 1.0, 0.0, 5_000, 5_016).isBoostingDetail());
	}
	
	@Test
	public void weakerZoomsDontExtendRetainedCone()
	{
		ZoomStateMachine machine = new ZoomStateMachine();
		// strong zoom looking east, then un-zoom
		update(machine, 16.0, 1.0, 0.0, 5_000, 0);
		Assert.assertEquals(8, update(machine, 1.0, 1.0, 0.0, 5_000, 100).retainedCone.step);
		
		// repeated weak zooms looking north
		for (long t = 1_000; t <= 4_000; t += 1_000)
		{
			Assert.assertEquals(2, update(machine, 2.0, 0.0, 1.0, 5_000, t).activeCone.step);
			CameraZoom unzoomed = update(machine, 1.0, 0.0, 1.0, 5_000, t + 100);
			Assert.assertEquals(8, unzoomed.retainedCone.step);
		}
		
		// the strong cone still expires on time
		update(machine, 2.0, 0.0, 1.0, 5_000, 5_000);
		CameraZoom zoom = update(machine, 2.0, 0.0, 1.0, 5_000, 5_100);
		Assert.assertNull(zoom.retainedCone);
		Assert.assertEquals(2, zoom.activeCone.step);
		
		// once it's gone the weaker cone can be retained
		CameraZoom unzoomed = update(machine, 1.0, 0.0, 1.0, 5_000, 5_200);
		Assert.assertEquals(2, unzoomed.retainedCone.step);
	}

	@Test
	public void rezoomReplacesRetainedCone()
	{
		ZoomStateMachine machine = new ZoomStateMachine();
		update(machine, 11.4, 1.0, 0.0, 5_000, 0);
		Assert.assertNotNull(update(machine, 1.0, 1.0, 0.0, 5_000, 500).retainedCone);

		// zooming back in on the same spot makes the retained cone redundant
		CameraZoom rezoomed = update(machine, 11.4, 1.0, 0.0, 5_000, 1_000);
		Assert.assertTrue(rezoomed.isZoomed());
		Assert.assertNull(rezoomed.retainedCone);
	}

	@Test
	public void rezoomElsewhereKeepsRetainedCone()
	{
		ZoomStateMachine machine = new ZoomStateMachine();
		update(machine, 11.4, 1.0, 0.0, 5_000, 0);
		update(machine, 1.0, 1.0, 0.0, 5_000, 500);

		// looking the other way
		CameraZoom rezoomed = update(machine, 11.4, -1.0, 0.0, 5_000, 1_000);
		Assert.assertTrue(rezoomed.isZoomed());
		Assert.assertNotNull(rezoomed.retainedCone);
	}

	@Test
	public void invalidLookDirectionUnzooms()
	{
		ZoomStateMachine machine = new ZoomStateMachine();
		update(machine, 11.4, 1.0, 0.0, 5_000, 0);

		// looking straight down
		CameraZoom zoom = machine.update(false, 11.4, CONE_TAN, 0.0, 0.0, BASE, 4, 5_000, true, 16);
		Assert.assertFalse(zoom.isZoomed());
		// but the old cone is kept for a bit
		Assert.assertTrue(zoom.isBoostingDetail());

		Assert.assertSame(CameraZoom.NOT_ZOOMED, machine.reset());
	}



	//====================//
	// cone and priority  //
	//====================//

	@Test
	public void detailMagnification()
	{
		// looking towards +X
		ZoomCone cone = new ZoomCone(4, 4.0, CONE_TAN, 1.0, 0.0);
		CameraZoom zoom = new CameraZoom(cone, null, true);

		Assert.assertEquals(4.0, zoom.getDetailMagnification(0, 0, 1000, 0, 0), 0.0001);
		// inside the cone, near the edge
		Assert.assertEquals(4.0, zoom.getDetailMagnification(0, 0, 1000, 190, 0), 0.0001);
		// outside the cone, but the circle overlaps it
		Assert.assertEquals(4.0, zoom.getDetailMagnification(0, 0, 1000, 250, 100), 0.0001);
		// outside the cone
		Assert.assertEquals(1.0, zoom.getDetailMagnification(0, 0, 1000, 400, 10), 0.0001);
		// behind the camera
		Assert.assertEquals(1.0, zoom.getDetailMagnification(0, 0, -1000, 0, 10), 0.0001);

		// the strongest cone wins
		ZoomCone retained = new ZoomCone(8, 16.0, CONE_TAN, 1.0, 0.0);
		CameraZoom both = new CameraZoom(cone, retained, true);
		Assert.assertEquals(16.0, both.getDetailMagnification(0, 0, 1000, 0, 0), 0.0001);
		CameraZoom retainedOnly = new CameraZoom(null, retained, true);
		Assert.assertEquals(16.0, retainedOnly.getDetailMagnification(0, 0, 1000, 0, 0), 0.0001);

		Assert.assertEquals(1.0, CameraZoom.NOT_ZOOMED.getDetailMagnification(0, 0, 1000, 0, 0), 0.0001);
	}

	@Test
	public void priorityDistance()
	{
		ZoomCone cone = new ZoomCone(4, 4.0, CONE_TAN, 0.0, 1.0); // looking towards +Z
		CameraZoom zoom = new CameraZoom(cone, null, true);

		// not zoomed: unchanged
		Assert.assertEquals(1234.0, CameraZoom.NOT_ZOOMED.getPriorityDistance(0, 0, 0, 1234, 10, 1234.0), 0.0001);
		// prioritization disabled: unchanged
		Assert.assertEquals(1000.0, new CameraZoom(cone, null, false).getPriorityDistance(0, 0, 0, 1000, 10, 1000.0), 0.0001);
		// retained cones don't change the priority
		Assert.assertEquals(1000.0, new CameraZoom(null, cone, true).getPriorityDistance(0, 0, 0, 1000, 10, 1000.0), 0.0001);

		// outside the cone: unchanged
		Assert.assertEquals(1000.0, zoom.getPriorityDistance(0, 0, 1000, 0, 10, 1000.0), 0.0001);

		// center of the view: apparent distance
		double center = zoom.getPriorityDistance(0, 0, 0, 2000, 10, 2000.0);
		Assert.assertEquals(500.0, center, 0.0001);

		// same distance, closer to the cone edge: farther (but less than the real distance)
		double edge = zoom.getPriorityDistance(0, 0, 360, 1967, 10, 2000.0);
		Assert.assertTrue(edge > center);
		Assert.assertTrue(edge < 2000.0);

		// far zoomed LODs come before close non-zoomed LODs
		double farZoomed = zoom.getPriorityDistance(0, 0, 0, 3000, 10, 3000.0);
		double closeBehind = zoom.getPriorityDistance(0, 0, 0, -1000, 10, 1000.0);
		Assert.assertTrue(farZoomed < closeBehind);

		// signed distances (origin inside the section) are kept as is
		Assert.assertEquals(-5.0, zoom.getPriorityDistance(0, 0, 0, 100, 10, -5.0), 0.0001);
	}

	@Test
	public void childrenRefinedForZoom()
	{
		// a node at section detail 9 is split because the zoomed expected detail is finer
		
		// without zoom the tree would want detail 9 (or 10): it's only split because of the zoom
		Assert.assertTrue(CameraZoom.areChildrenRefinedForZoom(false, 9, 9));
		Assert.assertTrue(CameraZoom.areChildrenRefinedForZoom(false, 9, 10));
		// without zoom the tree would want detail 8: the node is split anyway (IE after teleporting closer)
		Assert.assertFalse(CameraZoom.areChildrenRefinedForZoom(false, 9, 8));
		// descendants of zoom-only nodes are zoom-only too
		Assert.assertTrue(CameraZoom.areChildrenRefinedForZoom(true, 9, 8));
	}
	
	@Test
	public void sectionPriorityOrdering()
	{
		ZoomCone cone = new ZoomCone(8, 16.0, CONE_TAN, 1.0, 0.0); // looking towards +X
		CameraZoom zoom = new CameraZoom(cone, null, true);

		// detail level 6 sections (64 blocks wide)
		long nearSide = DhSectionPos.encode((byte) 6, 0, 5); // ~350 blocks to the side
		long farAhead = DhSectionPos.encode((byte) 6, 60, 0); // ~3850 blocks ahead

		double nearDist = DhSectionPos.getManhattanBlockDistance(nearSide, DhBlockPos2D.ZERO);
		double farDist = DhSectionPos.getManhattanBlockDistance(farAhead, DhBlockPos2D.ZERO);
		Assert.assertTrue(nearDist < farDist);

		Assert.assertTrue(zoom.isSectionInActiveCone(farAhead, 0, 0));
		Assert.assertFalse(zoom.isSectionInActiveCone(nearSide, 0, 0));

		// the zoomed section is handled first
		Assert.assertTrue(
			zoom.getSectionPriorityDistance(farAhead, 0, 0, farDist)
			< zoom.getSectionPriorityDistance(nearSide, 0, 0, nearDist));

		// without zoom the normal order is kept
		Assert.assertEquals(farDist, CameraZoom.NOT_ZOOMED.getSectionPriorityDistance(farAhead, 0, 0, farDist), 0.0001);
		Assert.assertFalse(CameraZoom.NOT_ZOOMED.isSectionInActiveCone(farAhead, 0, 0));
	}



	//================//
	// helper methods //
	//================//

	private static CameraZoom update(ZoomStateMachine machine, double magnification, double lookX, double lookZ, long retentionMs, long nowMs)
	{ return machine.update(true, magnification, CONE_TAN, lookX, lookZ, BASE, 4, retentionMs, true, nowMs); }

}
