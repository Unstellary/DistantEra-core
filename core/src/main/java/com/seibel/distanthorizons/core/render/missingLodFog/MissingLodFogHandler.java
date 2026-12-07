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

import com.seibel.distanthorizons.api.interfaces.render.renderDef.AbstractDhApiRenderDefinition;
import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.dependencyInjection.ModAccessorInjector;
import com.seibel.distanthorizons.core.dependencyInjection.SingletonInjector;
import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import com.seibel.distanthorizons.core.render.RenderParam;
import com.seibel.distanthorizons.core.wrapperInterfaces.minecraft.IMinecraftRenderWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.modAccessor.IIrisAccessor;

import java.awt.*;

/**
 * DistantEra: hides areas where LODs haven't been generated or loaded yet
 * behind fog that fades away as the LODs arrive. <br><br>
 *
 * How it works:
 * <ol>
 *     <li>each {@link com.seibel.distanthorizons.core.render.QuadTree.LodRenderSection LodRenderSection}
 *     keeps a tiny {@link SectionCoverageInfo} built alongside its render data;</li>
 *     <li>{@link MissingLodCoverageMap} rasterizes the enabled sections into a low resolution
 *     top-down texture around the camera and fades it over time;</li>
 *     <li>the backend's {@link IDhMissingLodFogRenderer} draws a screen space pass that fogs
 *     LOD pixels by their coverage and ray-marches the map for pixels DH didn't draw (the holes).</li>
 * </ol>
 *
 * Shader packs replace DH's post processing, so the fog is disabled while one is active.
 */
public class MissingLodFogHandler
{
	public static final MissingLodFogHandler INSTANCE = new MissingLodFogHandler();
	
	private static final DhLogger LOGGER = new DhLoggerBuilder().maxCountPerSecond(1).build();
	private static final IMinecraftRenderWrapper MC_RENDER = SingletonInjector.INSTANCE.get(IMinecraftRenderWrapper.class);
	/** Delayed since this class may be loaded before the mod accessors are bound. */
	private static class DelayedAccessors
	{
		private static final IIrisAccessor IRIS = ModAccessorInjector.INSTANCE.get(IIrisAccessor.class);
	}
	
	private final MissingLodCoverageMap coverageMap = new MissingLodCoverageMap();
	
	
	
	private MissingLodFogHandler() { }
	
	
	
	/** Called once per frame by the LOD renderer, after the far fade pass. */
	public void render(RenderParam renderParams, Color fogColor)
	{
		if (!Config.Client.Advanced.Graphics.Fog.MissingLodFog.enableMissingLodFog.get())
		{
			return;
		}
		
		AbstractDhApiRenderDefinition renderDefinition = renderParams.renderDefinition;
		if (!(renderDefinition instanceof IDhMissingLodFogRendererProvider))
		{
			// this backend doesn't support the fog (yet)
			return;
		}
		
		if (DelayedAccessors.IRIS != null
			&& (DelayedAccessors.IRIS.isShaderPackInUse() || DelayedAccessors.IRIS.isRenderingShadowPass()))
		{
			// shader packs handle their own post processing
			return;
		}
		
		if (MC_RENDER.isFogStateSpecial())
		{
			// underwater, blindness, etc. already hide everything
			return;
		}
		
		if (renderParams.renderBufferHandler == null
			|| renderParams.clientLevelWrapper == null)
		{
			return;
		}
		
		
		try
		{
			this.coverageMap.update(
				renderParams.clientLevelWrapper,
				renderParams.renderBufferHandler.lodQuadTree,
				renderParams.exactCameraPosition.x, renderParams.exactCameraPosition.z,
				System.nanoTime());
			
			float intensity = Config.Client.Advanced.Graphics.Fog.MissingLodFog.intensity.get();
			if (!this.coverageMap.isAnyAreaMissing()
				|| intensity <= 0.0f)
			{
				// nothing to hide, skip the GPU pass
				return;
			}
			
			IDhMissingLodFogRenderer renderer = ((IDhMissingLodFogRendererProvider) renderDefinition).getMissingLodFogRenderer();
			if (renderer != null)
			{
				renderer.render(renderParams, this.coverageMap, fogColor, MC_RENDER.getSkyColor(), intensity);
			}
		}
		catch (Exception e)
		{
			// never let the fog break LOD rendering
			LOGGER.error("Unexpected error rendering the missing LOD fog: ["+e.getMessage()+"].", e);
		}
	}
	
}
