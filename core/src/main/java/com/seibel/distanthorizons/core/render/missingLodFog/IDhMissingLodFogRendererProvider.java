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

/**
 * DistantEra: implemented by render definitions (OpenGL, Blaze3D, ...)
 * that support the missing LOD fog. Definitions that don't implement it
 * simply don't get the fog.
 */
public interface IDhMissingLodFogRendererProvider
{
	IDhMissingLodFogRenderer getMissingLodFogRenderer();
}
