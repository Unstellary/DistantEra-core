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

import com.seibel.distanthorizons.core.render.RenderParam;

import java.awt.*;

/**
 * DistantEra: backend specific part of the missing LOD fog
 * (uploading the coverage map and drawing the fog pass). <br>
 * The backend independent logic lives in {@link MissingLodCoverageMap} and {@link MissingLodFogHandler}.
 */
public interface IDhMissingLodFogRenderer
{
	/**
	 * Draws the fog into DH's active framebuffer.
	 * Called after the far fade pass, before anti-aliasing and before DH's image is applied to Minecraft's.
	 */
	void render(RenderParam renderParams, MissingLodCoverageMap coverageMap, Color fogColor, Color skyColor, float intensity);
	
	/** Frees any GPU resources. */
	void free();
	
}
