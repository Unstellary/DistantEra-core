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

import com.seibel.distanthorizons.api.enums.config.EDhApiDepthDirection;
import com.seibel.distanthorizons.api.enums.config.EDhApiDepthRange;
import com.seibel.distanthorizons.core.render.RenderParam;
import com.seibel.distanthorizons.core.util.math.DhMat4f;

import java.awt.*;

/**
 * DistantEra: everything the missing LOD fog pass needs from one frame. <br><br>
 *
 * With a shader pack the fog is drawn after the pack's final pass,
 * once DH's {@link RenderParam} is gone, so the values are copied here.
 */
public class MissingLodFogFrame
{
	/** camera relative model view projection matrix used to draw the LODs */
	public final DhMat4f mvmProj = new DhMat4f();
	public final DhMat4f inverseMvmProj = new DhMat4f();

	public double cameraX;
	public double cameraY;
	public double cameraZ;

	public boolean isReverseZDepth;
	public boolean depthIsZeroToPositiveOne;

	public Color fogColor = Color.WHITE;
	public Color skyColor = Color.WHITE;
	public float intensity;

	/** {@link System#nanoTime()} when this frame was captured */
	public long capturedNanos;



	public void set(RenderParam renderParams, Color fogColor, Color skyColor, float intensity)
	{
		this.mvmProj.set(renderParams.dhMvmProjMatrix);
		this.inverseMvmProj.set(renderParams.dhMvmProjMatrix);
		this.inverseMvmProj.invert();

		this.cameraX = renderParams.exactCameraPosition.x;
		this.cameraY = renderParams.exactCameraPosition.y;
		this.cameraZ = renderParams.exactCameraPosition.z;

		this.isReverseZDepth = renderParams.renderDefinition.getDepthDirection() == EDhApiDepthDirection.REVERSE_Z;
		this.depthIsZeroToPositiveOne = renderParams.renderDefinition.getDepthRange() == EDhApiDepthRange.ZERO_TO_POS_ONE;

		this.fogColor = fogColor;
		this.skyColor = skyColor;
		this.intensity = intensity;

		this.capturedNanos = System.nanoTime();
	}

}
