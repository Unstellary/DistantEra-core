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

import com.seibel.distanthorizons.api.enums.config.DisallowSelectingViaConfigGui;

/**
 * DistantEra: the single preset shown at the top of the config screen,
 * see {@link DistantEraPresetConfigEventHandler} for what each one sets.
 */
public enum EDistantEraPreset
{
	/** set automatically when any controlled option is changed by hand */
	@DisallowSelectingViaConfigGui
	CUSTOM,

	PERF,
	LOW,
	MEDIUM,
	HIGH;

}
