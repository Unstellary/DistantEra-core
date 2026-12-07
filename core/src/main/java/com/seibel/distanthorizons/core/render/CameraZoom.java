package com.seibel.distanthorizons.core.render;

import com.seibel.distanthorizons.core.pos.DhSectionPos;
import org.jetbrains.annotations.Nullable;

/**
 * Immutable snapshot describing how far the camera is currently zoomed in
 * and which area of the world is visible through it. <br><br>
 *
 * Snapshots are created on the render thread by {@link CameraZoomUpdater}
 * and published through a volatile reference so other threads
 * (IE the quad tree's tick thread) always see a complete, consistent state. <br>
 * Readers should call {@link #get()} once and keep using that snapshot
 * for the whole operation (IE a quad tree tick).
 *
 * @see ZoomCone
 * @see ZoomStateMachine
 */
public final class CameraZoom
{
	public static final double NOT_ZOOMED_MAGNIFICATION = 1.0;

	/**
	 * How much farther a position on the edge of the zoom cone is
	 * treated (for load ordering only) compared to one in the center of the view. <br>
	 * 1.0 means a position on the cone's edge is treated as twice as far away.
	 */
	public static final double ANGULAR_PRIORITY_WEIGHT = 1.0;

	public static final CameraZoom NOT_ZOOMED = new CameraZoom(null, null, false);

	private static volatile CameraZoom current = NOT_ZOOMED;



	/**
	 * The cone the camera is currently zoomed into. <br>
	 * Null if the camera isn't zoomed in.
	 */
	@Nullable
	public final ZoomCone activeCone;
	/**
	 * A cone the camera was recently zoomed into. <br>
	 * Kept for a short grace period after un-zooming (or zooming out)
	 * so quickly re-zooming doesn't have to reload everything. <br>
	 * Only used to keep the existing detail, never to prioritize loading. <br>
	 * Null if nothing is being retained.
	 */
	@Nullable
	public final ZoomCone retainedCone;
	/** if true LOD loading/generation should be ordered based on the {@link #activeCone} */
	public final boolean prioritizeActiveCone;



	//=============//
	// constructor //
	//=============//
	//region

	public CameraZoom(@Nullable ZoomCone activeCone, @Nullable ZoomCone retainedCone, boolean prioritizeActiveCone)
	{
		this.activeCone = activeCone;
		this.retainedCone = retainedCone;
		this.prioritizeActiveCone = prioritizeActiveCone;
	}

	//endregion



	//=====================//
	// snapshot publishing //
	//=====================//
	//region

	/** @return the most recently published zoom snapshot, never null */
	public static CameraZoom get() { return current; }

	/** Should only be called by the render thread. */
	public static void publish(@Nullable CameraZoom zoom) { current = (zoom != null) ? zoom : NOT_ZOOMED; }

	//endregion



	//=========//
	// getters //
	//=========//
	//region

	/** @return true if the camera is currently zoomed in */
	public boolean isZoomed() { return this.activeCone != null; }

	/**
	 * @return true if any LOD detail may be boosted by this zoom state,
	 * either due to the current zoom or a recently retained one.
	 */
	public boolean isBoostingDetail() { return this.activeCone != null || this.retainedCone != null; }

	/** @return true if load/generation ordering should take the zoom cone into account */
	public boolean shouldPrioritize() { return this.prioritizeActiveCone && this.activeCone != null; }

	//endregion



	//==============//
	// detail logic //
	//==============//
	//region

	/**
	 * @return how much the given circle's distance should be divided by when determining its detail level. <br>
	 * Returns {@link #NOT_ZOOMED_MAGNIFICATION} if no cone intersects the circle.
	 */
	public double getDetailMagnification(
		double originX, double originZ,
		double circleCenterX, double circleCenterZ, double circleRadius)
	{
		double magnification = NOT_ZOOMED_MAGNIFICATION;

		ZoomCone active = this.activeCone;
		if (active != null
			&& active.intersectsCircle(originX, originZ, circleCenterX, circleCenterZ, circleRadius))
		{
			magnification = active.magnification;
		}

		ZoomCone retained = this.retainedCone;
		if (retained != null
			&& retained.magnification > magnification
			&& retained.intersectsCircle(originX, originZ, circleCenterX, circleCenterZ, circleRadius))
		{
			magnification = retained.magnification;
		}

		return magnification;
	}

	/** @return true if the given circle intersects the active zoom cone */
	public boolean isInActiveCone(
		double originX, double originZ,
		double circleCenterX, double circleCenterZ, double circleRadius)
	{
		ZoomCone active = this.activeCone;
		return active != null
			&& active.intersectsCircle(originX, originZ, circleCenterX, circleCenterZ, circleRadius);
	}

	//endregion



	//================//
	// priority logic //
	//================//
	//region

	/**
	 * Converts a distance into a priority distance used to order loading and generation. <br>
	 * Smaller numbers should be handled first. <br><br>
	 *
	 * Positions outside the active zoom cone keep their real distance.
	 * Positions inside it use their apparent distance (IE the same rule used to select their detail level),
	 * increased slightly the farther they are from the center of the view,
	 * so the area in the middle of the screen loads first. <br><br>
	 *
	 * If the camera isn't zoomed in (or prioritization is disabled) the input distance is returned unchanged.
	 *
	 * @param distance the distance normally used to order this position,
	 *                 can be any distance metric (euclidean, manhattan, chebyshev, etc.)
	 */
	public double getPriorityDistance(
		double originX, double originZ,
		double circleCenterX, double circleCenterZ, double circleRadius,
		double distance)
	{
		ZoomCone active = this.activeCone;
		if (!this.prioritizeActiveCone
			|| active == null
			// signed distances can be negative when the origin is inside the section, 
			// those should stay first
			|| distance <= 0.0
			|| !active.intersectsCircle(originX, originZ, circleCenterX, circleCenterZ, circleRadius))
		{
			return distance;
		}

		double angularFraction = active.angularOffsetFraction(originX, originZ, circleCenterX, circleCenterZ);
		// large sections may intersect the cone with their center outside it
		angularFraction = Math.min(Math.max(angularFraction, 0.0), 1.0);

		return (distance / active.magnification) * (1.0 + (ANGULAR_PRIORITY_WEIGHT * angularFraction));
	}
	
	/** 
	 * Same as {@link #getPriorityDistance(double, double, double, double, double, double)} 
	 * but for a whole {@link DhSectionPos}. 
	 */
	public double getSectionPriorityDistance(long sectionPos, double originX, double originZ, double distance)
	{
		if (!this.shouldPrioritize())
		{
			// quick exit to skip the section math
			return distance;
		}
		
		return this.getPriorityDistance(
			originX, originZ,
			DhSectionPos.getCenterBlockPosX(sectionPos), DhSectionPos.getCenterBlockPosZ(sectionPos), getSectionBlockRadius(sectionPos),
			distance);
	}
	
	/** @return true if the given section intersects the active zoom cone */
	public boolean isSectionInActiveCone(long sectionPos, double originX, double originZ)
	{
		if (this.activeCone == null)
		{
			return false;
		}
		
		return this.isInActiveCone(
			originX, originZ,
			DhSectionPos.getCenterBlockPosX(sectionPos), DhSectionPos.getCenterBlockPosZ(sectionPos), getSectionBlockRadius(sectionPos));
	}
	
	/**
	 * Used by the quad tree to know which sections only exist because of the zoom. <br>
	 * Should only be called when a node is split (IE its detail level is lower than the zoomed expected detail level).
	 *
	 * @param parentRefinedForZoom true if the split node itself only exists because of the zoom
	 * @param sectionDetailLevel the split node's section detail level
	 * @param unzoomedExpectedDetailLevel the section detail level the tree would want for this node without any zoom
	 * @return true if the node's children only exist because of the zoom
	 */
	public static boolean areChildrenRefinedForZoom(boolean parentRefinedForZoom, int sectionDetailLevel, int unzoomedExpectedDetailLevel)
	{
		// without zoom this node wouldn't be split
		// (the tree only splits nodes coarser than the expected detail level)
		return parentRefinedForZoom
			|| sectionDetailLevel <= unzoomedExpectedDetailLevel;
	}

	/**
	 * Half of the section's diagonal. <br>
	 * Used so cone checks don't miss sections that only partially overlap the camera's view.
	 */
	public static double getSectionBlockRadius(long sectionPos) { return DhSectionPos.getBlockWidth(sectionPos) * (Math.sqrt(2.0) / 2.0); }

	//endregion



	//================//
	// base overrides //
	//================//
	//region

	/** @return true if both snapshots would produce the same results */
	public boolean sameAs(CameraZoom other)
	{
		if (other == null)
		{
			return false;
		}

		return this.prioritizeActiveCone == other.prioritizeActiveCone
			&& sameCone(this.activeCone, other.activeCone)
			&& sameCone(this.retainedCone, other.retainedCone);
	}
	private static boolean sameCone(@Nullable ZoomCone a, @Nullable ZoomCone b) { return (a == null) ? (b == null) : a.sameAs(b); }

	@Override
	public String toString() { return "active=[" + this.activeCone + "] retained=[" + this.retainedCone + "] prioritize=[" + this.prioritizeActiveCone + "]"; }

	//endregion



}
