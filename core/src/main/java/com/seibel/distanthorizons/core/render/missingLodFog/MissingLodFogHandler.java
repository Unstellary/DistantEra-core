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
import com.seibel.distanthorizons.core.util.LodUtil;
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
 *     top-down map around the camera;</li>
 *     <li>{@link MissingLodEdgeMap} finds, for each horizontal direction, the distance to the first
 *     area without LODs (the edge), smoothed over time;</li>
 *     <li>the backend's {@link IDhMissingLodFogRenderer} draws a screen space pass like vanilla's
 *     render distance fog: LOD pixels are fogged by their horizontal distance to the edge,
 *     empty pixels below the horizon are fully fogged and the fog fades into the sky just above it.</li>
 * </ol>
 *
 * Shader packs replace DH's post processing and draw their own sky, so with a shader pack
 * the pass isn't drawn into DH's framebuffer: the frame is kept and the loader calls
 * {@link #renderOverShaderPack} once the pack's final pass is done.
 * The fog then takes the color of the pack's sky.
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

	/** a frame kept for the shader pack pass older than this is ignored (game paused, DH not rendering...) */
	private static final long MAX_SHADER_PACK_FRAME_AGE_NANOS = 250_000_000L;

	private final MissingLodCoverageMap coverageMap = new MissingLodCoverageMap();
	private final MissingLodEdgeMap edgeMap = new MissingLodEdgeMap();
	/** used to detect teleports, the edges then jump instead of fading */
	private double lastCameraX = Double.NaN;
	private double lastCameraZ = Double.NaN;
private final MissingLodFogFrame frame = new MissingLodFogFrame();

	/** set when a frame is waiting for {@link #renderOverShaderPack} */
	private IDhMissingLodFogRenderer shaderPackFrameRenderer = null;



	private MissingLodFogHandler() { }



	/** Called once per frame by the LOD renderer, after the far fade pass. */
	public void render(RenderParam renderParams, Color fogColor)
	{
		if (DelayedAccessors.IRIS != null
			&& DelayedAccessors.IRIS.isRenderingShadowPass())
		{
			// the fog only concerns what the camera sees,
			// and the shadow pass may run after the camera pass: keep that pass' frame
			return;
		}
		this.shaderPackFrameRenderer = null;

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

		boolean shaderPackInUse = false;
		if (DelayedAccessors.IRIS != null)
		{
			shaderPackInUse = DelayedAccessors.IRIS.isShaderPackInUse();
			if (shaderPackInUse
				&& !Config.Client.Advanced.Graphics.Fog.MissingLodFog.applyWithShaderPacks.get())
			{
				return;
			}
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
			long nowNs = System.nanoTime();
			double cameraX = renderParams.exactCameraPosition.x;
			double cameraZ = renderParams.exactCameraPosition.z;
			boolean targetsUpdated = this.coverageMap.update(
				renderParams.clientLevelWrapper,
				renderParams.renderBufferHandler.lodQuadTree,
				cameraX, cameraZ, nowNs);

			int texelWidth = this.coverageMap.getTexelWidthInBlocks();
			boolean teleported = Double.isNaN(this.lastCameraX)
				|| Math.abs(cameraX - this.lastCameraX) > texelWidth * 4
				|| Math.abs(cameraZ - this.lastCameraZ) > texelWidth * 4;
			this.lastCameraX = cameraX;
			this.lastCameraZ = cameraZ;
			if (this.coverageMap.consumeReset() || teleported)
			{
				this.edgeMap.snapNextUpdate();
			}

			// vanilla chunks are drawn over the LODs near the camera,
			// LODs still loading there must not put the edge right next to the player
			float startDistance = Math.max(0, (MC_RENDER.getRenderDistance() - 1) * LodUtil.CHUNK_WIDTH);
			float radiusInBlocks = Config.Client.Advanced.Graphics.Quality.lodChunkRenderDistanceRadius.get() * LodUtil.CHUNK_WIDTH;
			this.edgeMap.update(this.coverageMap, targetsUpdated, cameraX, cameraZ,
				startDistance, radiusInBlocks,
				Config.Client.Advanced.Graphics.Fog.MissingLodFog.transitionWidth.get(),
				Config.Client.Advanced.Graphics.Fog.MissingLodFog.fadeInSeconds.get(),
				nowNs);

			float intensity = Config.Client.Advanced.Graphics.Fog.MissingLodFog.intensity.get();
			if (!this.edgeMap.isAnyEdgeVisible()
				|| intensity <= 0.0f)
			{
				// nothing to hide, skip the GPU pass
				return;
			}

			IDhMissingLodFogRenderer renderer = ((IDhMissingLodFogRendererProvider) renderDefinition).getMissingLodFogRenderer();
			if (renderer == null)
			{
				return;
			}

			this.frame.set(renderParams, fogColor, MC_RENDER.getSkyColor(), intensity);
			if (shaderPackInUse)
			{
				// drawn later, over the shader pack's final image
				this.shaderPackFrameRenderer = renderer;
			}
			else
			{
				renderer.render(this.frame, this.coverageMap, this.edgeMap);
			}
		}
		catch (Exception e)
		{
			// never let the fog break LOD rendering
			LOGGER.error("Unexpected error rendering the missing LOD fog: ["+e.getMessage()+"].", e);
		}
	}

	/**
	 * Called by the loader on the render thread right after the level
	 * (and the shader pack's final pass) has been rendered. Does nothing without a shader pack.
	 *
	 * @param targetFramebufferId Minecraft's main framebuffer
	 * @param sceneDepthTextureId Minecraft's main depth texture
	 */
	public void renderOverShaderPack(int targetFramebufferId, int sceneDepthTextureId, int width, int height)
	{
		IDhMissingLodFogRenderer renderer = this.shaderPackFrameRenderer;
		this.shaderPackFrameRenderer = null;
		if (renderer == null)
		{
			return;
		}

		if (System.nanoTime() - this.frame.capturedNanos > MAX_SHADER_PACK_FRAME_AGE_NANOS
			|| DelayedAccessors.IRIS == null
			|| !DelayedAccessors.IRIS.isShaderPackInUse())
		{
			return;
		}

		try
		{
			renderer.renderOverShaderPack(this.frame, this.coverageMap, this.edgeMap, targetFramebufferId, sceneDepthTextureId, width, height);
		}
		catch (Exception e)
		{
			LOGGER.error("Unexpected error rendering the missing LOD fog over the shader pack: ["+e.getMessage()+"].", e);
		}
	}

}
