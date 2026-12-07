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

package com.seibel.distanthorizons.core.render;

import org.jetbrains.annotations.Nullable;

/**
 * Turns the raw, per-frame camera magnification into stable {@link CameraZoom} snapshots. <br><br>
 *
 * The raw magnification changes every frame while a zoom animation is playing
 * (and slightly with vanilla FOV effects), which would constantly change
 * which LODs the quad tree wants. To prevent that this class: <br>
 * - quantizes the magnification into steps ({@link #STEPS_PER_DETAIL_LEVEL} per LOD detail level), <br>
 * - steps up immediately when zooming in, but only steps down once the magnification
 *   is clearly below the current step ({@link #STEP_DOWN_MARGIN}), <br>
 * - uses a higher magnification to start zooming ({@link #ENTER_ZOOM_MAGNIFICATION})
 *   than to stop ({@link #EXIT_ZOOM_MAGNIFICATION}), <br>
 * - keeps the previous cone for a configurable grace period after zooming out
 *   so the boosted detail isn't dropped (and reloaded) when quickly re-zooming. <br><br>
 *
 * This class doesn't touch Minecraft or the config so it can be unit tested,
 * {@link CameraZoomUpdater} feeds it. <br>
 * Not thread safe, should only be used by the render thread.
 */
public class ZoomStateMachine
{
	/**
	 * The smallest camera magnification that's considered an intentional zoom. <br>
	 * Vanilla FOV effects (IE drawing a bow or swimming underwater) shrink the FOV
	 * slightly and shouldn't cause LODs to reload.
	 */
	public static final double ENTER_ZOOM_MAGNIFICATION = 1.5;
	/**
	 * Once zoomed, the magnification must drop below this before the zoom ends. <br>
	 * Lower than {@link #ENTER_ZOOM_MAGNIFICATION} so a magnification hovering
	 * around the threshold doesn't toggle the zoom on and off.
	 */
	public static final double EXIT_ZOOM_MAGNIFICATION = 1.3;

	/**
	 * How many magnification steps there are per LOD detail level. <br>
	 * IE with 2, step N has a magnification of quadraticBase^(N/2).
	 */
	public static final int STEPS_PER_DETAIL_LEVEL = 2;
	/**
	 * How far (in steps) the magnification has to drop below the current step
	 * before the step is lowered.
	 */
	public static final double STEP_DOWN_MARGIN = 0.5;


	private int currentStep = 0;

	@Nullable
	private ZoomCone retainedCone = null;
	private long retainedUntilMs = 0;

	private CameraZoom lastSnapshot = CameraZoom.NOT_ZOOMED;



	//==============//
	// step helpers //
	//==============//
	//region

	/**
	 * Calculates the quantized zoom step for the given raw magnification.
	 *
	 * @param currentStep the step from the last update, 0 = not zoomed
	 * @param rawMagnification the camera's current magnification, unclamped
	 * @param quadraticBase the LOD quality drop-off base, IE how much farther each detail level is
	 * @param maxSteps the largest step allowed (1 or more)
	 * @return the new step, 0 = not zoomed
	 */
	public static int calculateStep(int currentStep, double rawMagnification, double quadraticBase, int maxSteps)
	{
		if (maxSteps < 1
			|| quadraticBase <= 1.0
			|| Double.isNaN(rawMagnification))
		{
			return 0;
		}


		// zoom on/off thresholds
		if (currentStep <= 0)
		{
			if (rawMagnification < ENTER_ZOOM_MAGNIFICATION)
			{
				return 0;
			}
		}
		else if (rawMagnification < EXIT_ZOOM_MAGNIFICATION)
		{
			return 0;
		}


		// how many steps the raw magnification represents (continuous)
		double rawStep = (Math.log(rawMagnification) / Math.log(quadraticBase)) * STEPS_PER_DETAIL_LEVEL;
		int targetStep = clampStep((int) Math.floor(rawStep), maxSteps);

		if (currentStep <= 0)
		{
			// just started zooming
			return targetStep;
		}

		currentStep = clampStep(currentStep, maxSteps);
		if (targetStep >= currentStep)
		{
			// zooming in (or no change),
			// increase quality immediately
			return targetStep;
		}

		// zooming out,
		// only drop the step once we're clearly below it
		if (rawStep < currentStep - STEP_DOWN_MARGIN)
		{
			return targetStep;
		}
		return currentStep;
	}
	private static int clampStep(int step, int maxSteps) { return Math.max(1, Math.min(step, maxSteps)); }

	/** @return the magnification represented by the given step */
	public static double stepToMagnification(int step, double quadraticBase)
	{
		if (step <= 0)
		{
			return CameraZoom.NOT_ZOOMED_MAGNIFICATION;
		}
		return Math.pow(quadraticBase, step / (double) STEPS_PER_DETAIL_LEVEL);
	}

	//endregion



	//==========//
	// updating //
	//==========//
	//region

	/** Should be used when zoom quality is disabled. */
	public CameraZoom reset()
	{
		this.currentStep = 0;
		this.retainedCone = null;
		this.retainedUntilMs = 0;
		this.lastSnapshot = CameraZoom.NOT_ZOOMED;
		return this.lastSnapshot;
	}

	/**
	 * Advances the state machine by one frame.
	 *
	 * @param zoomValid false if the camera can't be zoomed this frame
	 *                  (IE no projection matrix yet, or looking straight up/down),
	 *                  in which case the other camera values are ignored
	 * @param rawMagnification the camera's current magnification compared to the player's FOV setting
	 * @param coneTanHalfAngle see {@link ZoomCone#coneTanHalfAngle}
	 * @param lookDirectionX normalized XZ look direction
	 * @param lookDirectionZ normalized XZ look direction
	 * @param quadraticBase the LOD quality drop-off base
	 * @param maxDetailLevelIncrease how many detail levels zooming can add
	 * @param retentionMs how long a zoom cone is kept after zooming out, 0 to disable
	 * @param prioritize if loading should be ordered based on the zoom cone
	 * @param nowMs the current time
	 * @return the snapshot that should be published,
	 *          the same instance as the last call if nothing changed
	 */
	public CameraZoom update(
		boolean zoomValid, double rawMagnification,
		double coneTanHalfAngle, double lookDirectionX, double lookDirectionZ,
		double quadraticBase, int maxDetailLevelIncrease,
		long retentionMs, boolean prioritize, long nowMs)
	{
		ZoomCone previousActive = this.lastSnapshot.activeCone;



		//=============//
		// active cone //
		//=============//

		int maxSteps = maxDetailLevelIncrease * STEPS_PER_DETAIL_LEVEL;
		this.currentStep = zoomValid ? calculateStep(this.currentStep, rawMagnification, quadraticBase, maxSteps) : 0;

		ZoomCone active = null;
		if (this.currentStep > 0)
		{
			double magnification = stepToMagnification(this.currentStep, quadraticBase);
			if (previousActive != null
				&& previousActive.step == this.currentStep
				&& previousActive.magnification == magnification
				&& previousActive.coneTanHalfAngle == coneTanHalfAngle
				&& previousActive.lookDirectionX == lookDirectionX
				&& previousActive.lookDirectionZ == lookDirectionZ)
			{
				// nothing changed, reuse the old cone to reduce allocations
				active = previousActive;
			}
			else
			{
				active = new ZoomCone(this.currentStep, magnification, coneTanHalfAngle, lookDirectionX, lookDirectionZ);
			}
		}



		//================//
		// retained cone  //
		//================//

		if (retentionMs <= 0)
		{
			this.retainedCone = null;
		}
		else
		{
			// expire the old retained cone
			if (this.retainedCone != null
				&& nowMs >= this.retainedUntilMs)
			{
				this.retainedCone = null;
			}

			// zooming out, keep what was visible for a bit
			boolean zoomDecreased = previousActive != null
				&& (active == null || active.step < previousActive.step);
			if (zoomDecreased)
			{
				if (this.retainedCone == null
					|| previousActive.step >= this.retainedCone.step)
				{
					// the grace period only restarts when the retained cone is replaced,
					// otherwise repeated weaker zooms elsewhere could keep a strong cone forever
					this.retainedCone = previousActive;
					this.retainedUntilMs = nowMs + retentionMs;
				}
			}

			// the active cone already provides everything the retained one did
			if (this.retainedCone != null
				&& active != null
				&& active.covers(this.retainedCone))
			{
				this.retainedCone = null;
			}
		}



		//==========//
		// snapshot //
		//==========//

		if (active == null && this.retainedCone == null)
		{
			// prioritization doesn't matter when nothing is zoomed
			this.lastSnapshot = CameraZoom.NOT_ZOOMED;
		}
		else if (this.lastSnapshot.activeCone != active
			|| this.lastSnapshot.retainedCone != this.retainedCone
			|| this.lastSnapshot.prioritizeActiveCone != prioritize)
		{
			// only allocate a new snapshot if something changed
			this.lastSnapshot = new CameraZoom(active, this.retainedCone, prioritize);
		}
		return this.lastSnapshot;
	}

	//endregion



}
