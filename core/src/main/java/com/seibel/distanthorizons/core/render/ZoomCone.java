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

/**
 * Immutable description of the area of the world that is visible
 * through a zoomed in camera, and how much it is magnified. <br><br>
 *
 * All checks are done in 2D on the XZ plane, relative to an origin
 * (normally the position the LOD quad tree is centered on). <br><br>
 *
 * Instances are shared between the render thread and the quad tree thread
 * and must never be modified after construction.
 *
 * @see CameraZoom
 */
public final class ZoomCone
{
	/**
	 * The quantized zoom step this cone was created with (always 1 or more).
	 * @see ZoomStateMachine#STEPS_PER_DETAIL_LEVEL
	 */
	public final int step;
	/** how many times larger objects appear on screen compared to the player's FOV setting */
	public final double magnification;
	/**
	 * The tangent of half the cone's horizontal angle. <br>
	 * The cone is slightly wider than the zoomed camera's FOV so LODs
	 * just off screen can start loading before the camera pans over them.
	 */
	public final double coneTanHalfAngle;
	/** the camera's look direction projected onto the XZ plane, normalized */
	public final double lookDirectionX;
	/** the camera's look direction projected onto the XZ plane, normalized */
	public final double lookDirectionZ;



	//=============//
	// constructor //
	//=============//
	//region

	public ZoomCone(int step, double magnification, double coneTanHalfAngle, double lookDirectionX, double lookDirectionZ)
	{
		this.step = step;
		this.magnification = magnification;
		this.coneTanHalfAngle = coneTanHalfAngle;
		this.lookDirectionX = lookDirectionX;
		this.lookDirectionZ = lookDirectionZ;
	}

	//endregion



	//==============//
	// intersection //
	//==============//
	//region

	/** Returns true if any part of the given circle is inside this cone. */
	public boolean intersectsCircle(
		double coneOriginX, double coneOriginZ,
		double circleCenterX, double circleCenterZ, double circleRadius)
	{
		double offsetX = circleCenterX - coneOriginX;
		double offsetZ = circleCenterZ - coneOriginZ;

		double distanceAlongLook = (offsetX * this.lookDirectionX) + (offsetZ * this.lookDirectionZ);
		if (distanceAlongLook < -circleRadius)
		{
			// entirely behind the camera
			return false;
		}

		// 2D cross product, how far the circle's center is from the camera's look line
		double distanceAcrossLook = Math.abs((offsetX * this.lookDirectionZ) - (offsetZ * this.lookDirectionX));
		return distanceAcrossLook <= (distanceAlongLook * this.coneTanHalfAngle) + circleRadius;
	}

	/**
	 * How far the given point is from the center of the view,
	 * relative to the cone's half angle. <br>
	 * 0 = straight ahead, 1 = on the cone's edge, values above 1 are outside the cone. <br>
	 * Points behind or at the origin return 0 when they are inside the circle check
	 * so callers should only use this after {@link #intersectsCircle}.
	 */
	public double angularOffsetFraction(
		double coneOriginX, double coneOriginZ,
		double pointX, double pointZ)
	{
		double offsetX = pointX - coneOriginX;
		double offsetZ = pointZ - coneOriginZ;

		double distanceAlongLook = (offsetX * this.lookDirectionX) + (offsetZ * this.lookDirectionZ);
		if (distanceAlongLook <= 0.0)
		{
			// the point is beside or behind the camera,
			// this only happens for sections the camera is standing in (or right next to)
			return 0.0;
		}

		double distanceAcrossLook = Math.abs((offsetX * this.lookDirectionZ) - (offsetZ * this.lookDirectionX));
		return distanceAcrossLook / (distanceAlongLook * this.coneTanHalfAngle);
	}

	//endregion



	//================//
	// helper methods //
	//================//
	//region

	/** @return true if both cones would produce the same results */
	public boolean sameAs(ZoomCone other)
	{
		return other != null
			&& this.step == other.step
			&& this.magnification == other.magnification
			&& this.coneTanHalfAngle == other.coneTanHalfAngle
			&& this.lookDirectionX == other.lookDirectionX
			&& this.lookDirectionZ == other.lookDirectionZ;
	}

	/** @return true if this cone has at least the other cone's magnification and looks in (almost) the same direction */
	public boolean covers(ZoomCone other)
	{
		if (other == null)
		{
			return true;
		}

		double dot = (this.lookDirectionX * other.lookDirectionX) + (this.lookDirectionZ * other.lookDirectionZ);
		return this.step >= other.step
			&& this.coneTanHalfAngle >= other.coneTanHalfAngle
			// within ~2.5 degrees
			&& dot >= 0.999;
	}

	@Override
	public String toString()
	{
		return "step=[" + this.step + "] magnification=[" + this.magnification + "] " +
			"coneTanHalfAngle=[" + this.coneTanHalfAngle + "] " +
			"look=[" + this.lookDirectionX + ", " + this.lookDirectionZ + "]";
	}

	//endregion



}
