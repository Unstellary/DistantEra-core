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

package com.seibel.distanthorizons.core.config.eventHandlers.presets;

import com.seibel.distanthorizons.api.enums.config.*;
import com.seibel.distanthorizons.api.enums.config.quickOptions.EDhApiThreadPreset;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiTransparency;
import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.config.ConfigPresetOptions;
import com.seibel.distanthorizons.core.config.listeners.ConfigChangeListener;
import com.seibel.distanthorizons.core.config.types.AbstractConfigBase;
import com.seibel.distanthorizons.core.config.types.ConfigEntry;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;

/**
 * DistantEra: one preset for everything that matters (Perf / Low / Medium / High). <br><br>
 *
 * It replaces DH's separate quality and CPU presets in the UI and also drives the options added by DistantEra
 * (textured LODs, zoom quality, missing LOD fog). Medium matches the defaults.
 * Changing any of these options by hand switches the preset to {@link EDistantEraPreset#CUSTOM}. <br><br>
 *
 * Perf is meant for weak PCs, High for the best image on a high-end GPU.
 * The CPU load goes through DH's thread preset, which is relative to the CPU's core count.
 */
public class DistantEraPresetConfigEventHandler extends AbstractPresetConfigEventHandler<EDistantEraPreset>
{
	public static final DistantEraPresetConfigEventHandler INSTANCE = new DistantEraPresetConfigEventHandler();



	/** builds the value map in preset order: PERF, LOW, MEDIUM, HIGH */
	private <T> ConfigPresetOptions<EDistantEraPreset, T> option(ConfigEntry<T> entry, T perf, T low, T medium, T high)
	{
		HashMap<EDistantEraPreset, T> values = new HashMap<>();
		values.put(EDistantEraPreset.PERF, perf);
		values.put(EDistantEraPreset.LOW, low);
		values.put(EDistantEraPreset.MEDIUM, medium);
		values.put(EDistantEraPreset.HIGH, high);

		ConfigPresetOptions<EDistantEraPreset, T> option = new ConfigPresetOptions<>(entry, values);
		this.configList.add(option);
		return option;
	}



	//=============//
	// constructor //
	//=============//

	private DistantEraPresetConfigEventHandler()
	{
		// distance and LOD detail
		// High stays playable: EXTREME qualities and 512 chunks cost a lot of geometry and CPU for little visible gain
		this.option(Config.Client.Advanced.Graphics.Quality.lodChunkRenderDistanceRadius, 64, 128, 256, 384);
		this.option(Config.Client.Advanced.Graphics.Quality.horizontalQuality,
			EDhApiHorizontalQuality.LOWEST, EDhApiHorizontalQuality.LOW, EDhApiHorizontalQuality.MEDIUM, EDhApiHorizontalQuality.HIGH);
		this.option(Config.Client.Advanced.Graphics.Quality.verticalQuality,
			EDhApiVerticalQuality.LOW, EDhApiVerticalQuality.LOW, EDhApiVerticalQuality.MEDIUM, EDhApiVerticalQuality.HIGH);
		this.option(Config.Client.Advanced.Graphics.Quality.maxHorizontalResolution,
			EDhApiMaxHorizontalResolution.TWO_BLOCKS, EDhApiMaxHorizontalResolution.BLOCK, EDhApiMaxHorizontalResolution.BLOCK, EDhApiMaxHorizontalResolution.BLOCK);

		// CPU
		this.option(Config.Client.threadPresetSetting,
			EDhApiThreadPreset.MINIMAL_IMPACT, EDhApiThreadPreset.LOW_IMPACT, EDhApiThreadPreset.BALANCED, EDhApiThreadPreset.BALANCED);

		// textures and block shapes
		this.option(Config.Client.Advanced.Graphics.Texture.enableTexturedLods, false, true, true, true);
		this.option(Config.Client.Advanced.Graphics.Texture.maxTexturedLodDetailLevel, 0, 1, 2, 3);
		this.option(Config.Client.Advanced.Graphics.Model.enableBlockModels, false, false, true, true);
		this.option(Config.Client.Advanced.Graphics.Model.enableNonCollidingBlockModels, false, false, true, true);
		this.option(Config.Client.Advanced.Graphics.Quality.grassSideRendering,
			EDhApiGrassSideRendering.FADE_TO_DIRT, EDhApiGrassSideRendering.FADE_TO_DIRT, EDhApiGrassSideRendering.GRASS_TOP_BLOCK, EDhApiGrassSideRendering.GRASS_TOP_BLOCK);
		this.option(Config.Client.Advanced.Graphics.Quality.lodBiomeBlending, 0, 1, 3, 3);

		// zoom
		this.option(Config.Client.Advanced.Graphics.Quality.increaseQualityWhenZoomedIn, false, true, true, true);
		this.option(Config.Client.Advanced.Graphics.Quality.maxZoomQualityIncrease, 1, 2, 4, 6);
		this.option(Config.Client.Advanced.Graphics.Quality.zoomQualityCacheSizeInMb, 0, 32, 128, 512);

		// rendering
		this.option(Config.Client.Advanced.Graphics.Quality.transparency,
			EDhApiTransparency.DISABLED, EDhApiTransparency.DISABLED, EDhApiTransparency.COMPLETE, EDhApiTransparency.COMPLETE);
		this.option(Config.Client.Advanced.Graphics.enableSsao, false, false, true, true);
		this.option(Config.Client.Advanced.Graphics.enableAntiAliasing, false, true, true, true);
		this.option(Config.Client.Advanced.Graphics.Quality.vanillaFadeMode,
			EDhApiMcRenderingFadeMode.NONE, EDhApiMcRenderingFadeMode.SINGLE_PASS, EDhApiMcRenderingFadeMode.DOUBLE_PASS, EDhApiMcRenderingFadeMode.DOUBLE_PASS);
		this.option(Config.Client.Advanced.Graphics.Quality.ditherDhFade, false, true, true, true);
		this.option(Config.Client.Advanced.Graphics.Culling.enableCaveCulling, true, true, true, false);

		// fog over missing LODs
		this.option(Config.Client.Advanced.Graphics.Fog.MissingLodFog.enableMissingLodFog, true, true, true, true);
		this.option(Config.Client.Advanced.Graphics.Fog.MissingLodFog.transitionWidth, 64, 96, 128, 192);


		for (ConfigPresetOptions<EDistantEraPreset, ?> config : this.configList)
		{
			// ignore try-using, the listener should only ever be added once and should never be removed
			new ConfigChangeListener<>(config.configEntry, (ignored) -> { this.onConfigValueChanged(); });
		}
	}



	//==============//
	// enum getters //
	//==============//

	/** every option this preset controls, read only, for tests */
	public List<ConfigPresetOptions<EDistantEraPreset, ?>> getControlledOptions() { return java.util.Collections.unmodifiableList(this.configList); }
	
	@Override
	protected AbstractConfigBase<EDistantEraPreset> getPresetConfigEntry() { return Config.Client.distantEraPreset; }

	@Override
	protected List<EDistantEraPreset> getPresetEnumList() { return Arrays.asList(EDistantEraPreset.values()); }

	@Override
	protected EDistantEraPreset getCustomPresetEnum() { return EDistantEraPreset.CUSTOM; }

}
