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

import com.seibel.distanthorizons.api.objects.math.DhApiMat4f;
import com.seibel.distanthorizons.core.api.internal.rendering.DhRenderState;
import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.dependencyInjection.SingletonInjector;
import com.seibel.distanthorizons.core.util.math.DhMat4f;
import com.seibel.distanthorizons.core.util.math.DhVec3f;
import com.seibel.distanthorizons.core.wrapperInterfaces.minecraft.IMinecraftRenderWrapper;
import com.seibel.distanthorizons.coreapi.util.MathUtil;

/**
 * Reads the camera's zoom from Minecraft once per frame
 * and publishes the resulting {@link CameraZoom} snapshot. <br><br>
 *
 * The magnification is read from the per-frame projection matrix
 * so any zoom source (spyglass, zoom mods, FOV changing mods) is detected. <br>
 * Smoothing/hysteresis is handled by {@link ZoomStateMachine}. <br><br>
 *
 * Based on the original Distant Horizons CameraZoom update logic,
 * split out so the published zoom state can be immutable.
 */
public class CameraZoomUpdater
{
	private static final IMinecraftRenderWrapper MC_RENDER = SingletonInjector.INSTANCE.get(IMinecraftRenderWrapper.class);

	/**
	 * How much wider the zoom quality cone is than the zoomed camera's actual FOV.
	 * @see ZoomCone#coneTanHalfAngle
	 */
	private static final double ZOOM_CONE_PADDING_MULTIPLIER = 1.5;

	public static final CameraZoomUpdater INSTANCE = new CameraZoomUpdater();


	private final ZoomStateMachine stateMachine = new ZoomStateMachine();



	//=============//
	// constructor //
	//=============//

	private CameraZoomUpdater() { }



	//==========//
	// updating //
	//==========//
	//region

	/**
	 * Updates and publishes the zoom state with how far the camera is currently zoomed in
	 * (IE when using a spyglass or zoom mod) and which direction the zoomed camera is looking. <br>
	 * Should only be called on the render thread, once per frame, when rendering the player's camera.
	 */
	public void update(DhRenderState renderState)
	{
		if (!Config.Client.Advanced.Graphics.Quality.increaseQualityWhenZoomedIn.get())
		{
			// zoom quality disabled
			CameraZoom.publish(this.stateMachine.reset());
			return;
		}

		double quadraticBase = Config.Client.Advanced.Graphics.Quality.horizontalQuality.get().quadraticBase;
		int maxDetailLevelIncrease = Config.Client.Advanced.Graphics.Quality.maxZoomQualityIncrease.get();
		long retentionMs = Config.Client.Advanced.Graphics.Quality.zoomQualityRetentionSeconds.get() * 1_000L;
		boolean prioritize = Config.Client.Advanced.Graphics.Quality.prioritizeZoomedLods.get();
		// monotonic clock, unaffected by system clock changes
		long nowMs = System.nanoTime() / 1_000_000L;



		// will be null before the first frame has rendered
		DhApiMat4f projectionMatrix = renderState.mcProjectionMatrix;
		if (projectionMatrix != null
			&& projectionMatrix.equals(DhMat4f.IDENTITY))
		{
			// on some MC versions the model view and projection matrices are
			// pre-multiplied together and stored in the model view matrix
			projectionMatrix = renderState.mcModelViewMatrix;
		}

		if (projectionMatrix == null)
		{
			CameraZoom.publish(this.stateMachine.update(
				false, CameraZoom.NOT_ZOOMED_MAGNIFICATION, 0.0, 0.0, 0.0,
				quadraticBase, maxDetailLevelIncrease, retentionMs, prioritize, nowMs));
			return;
		}



		// For a perspective projection this row's length is the cotangent of half the vertical FOV.
		// The row's length is used instead of m11 alone so the FOV can also be read from
		// pre-multiplied matrices, where the row is rotated by the model view's unit length rotation rows.
		double projectionYScale = Math.sqrt(
			MathUtil.pow2(projectionMatrix.m10)
				+ MathUtil.pow2(projectionMatrix.m11)
				+ MathUtil.pow2(projectionMatrix.m12));
		double fovSettingYScale = 1.0 / Math.tan(Math.toRadians(MC_RENDER.getFovSetting()) / 2.0);

		// how many times larger objects appear on screen compared to the player's FOV setting.
		// Note: FOV increases (IE sprinting) and non-perspective projections
		// (IE shadow map rendering) result in magnifications below 1 and are ignored by the state machine.
		double rawMagnification = projectionYScale / fovSettingYScale;

		// LOD detail is selected in 2D so only the look direction's horizontal component matters
		DhVec3f lookAtVector = MC_RENDER.getLookAtVector();
		double lookLengthXZ = Math.sqrt(MathUtil.pow2(lookAtVector.x) + MathUtil.pow2(lookAtVector.z));
		// looking almost straight up or down,
		// no horizontal direction is being zoomed at
		boolean lookDirectionValid = (lookLengthXZ >= 0.1);

		// same as the vertical FOV above, just for the horizontal FOV
		double projectionXScale = Math.sqrt(
			MathUtil.pow2(projectionMatrix.m00)
				+ MathUtil.pow2(projectionMatrix.m01)
				+ MathUtil.pow2(projectionMatrix.m02));
		double coneTanHalfAngle = (1.0 / projectionXScale) * ZOOM_CONE_PADDING_MULTIPLIER;

		boolean zoomValid = lookDirectionValid
			&& !Double.isNaN(rawMagnification) && !Double.isInfinite(rawMagnification)
			&& !Double.isNaN(coneTanHalfAngle) && !Double.isInfinite(coneTanHalfAngle);

		CameraZoom.publish(this.stateMachine.update(
			zoomValid, rawMagnification,
			coneTanHalfAngle,
			lookDirectionValid ? lookAtVector.x / lookLengthXZ : 0.0,
			lookDirectionValid ? lookAtVector.z / lookLengthXZ : 0.0,
			quadraticBase, maxDetailLevelIncrease, retentionMs, prioritize, nowMs));
	}

	//endregion



}
