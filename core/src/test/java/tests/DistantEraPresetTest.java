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

import com.seibel.distanthorizons.core.config.ConfigPresetOptions;
import com.seibel.distanthorizons.core.config.eventHandlers.presets.DistantEraPresetConfigEventHandler;
import com.seibel.distanthorizons.core.config.eventHandlers.presets.EDistantEraPreset;
import org.junit.Assert;
import org.junit.Test;

import java.util.HashSet;

/** DistantEra: the single config preset. */
public class DistantEraPresetTest
{
	@Test
	public void mediumIsTheDefault()
	{
		// a fresh config must show "Medium", not "Custom"
		for (ConfigPresetOptions<EDistantEraPreset, ?> option : DistantEraPresetConfigEventHandler.INSTANCE.getControlledOptions())
		{
			Assert.assertNotNull(option.configEntry);
			HashSet<EDistantEraPreset> possible = option.getPossibleQualitiesFromCurrentOptionValue();
			Assert.assertTrue(option.configEntry.getName() + " default [" + option.configEntry.getTrueValue() + "] isn't the Medium value",
				possible.contains(EDistantEraPreset.MEDIUM));
		}
		Assert.assertEquals(EDistantEraPreset.MEDIUM, DistantEraPresetConfigEventHandler.INSTANCE.getCurrentPreset());
	}

	@Test
	public void everyPresetIsDistinct()
	{
		// if two presets set the same values the preset shown after a restart would be ambiguous
		for (EDistantEraPreset a : EDistantEraPreset.values())
		{
			for (EDistantEraPreset b : EDistantEraPreset.values())
			{
				if (a == b || a == EDistantEraPreset.CUSTOM || b == EDistantEraPreset.CUSTOM)
				{
					continue;
				}

				boolean anyDifference = false;
				for (ConfigPresetOptions<EDistantEraPreset, ?> option : DistantEraPresetConfigEventHandler.INSTANCE.getControlledOptions())
				{
					anyDifference |= !java.util.Objects.equals(option.getValue(a), option.getValue(b));
				}
				Assert.assertTrue(a + " and " + b + " are identical", anyDifference);
			}
		}
	}

}
