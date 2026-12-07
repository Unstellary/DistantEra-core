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

package com.seibel.distanthorizons.core.util.objects;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongPredicate;

/**
 * A thread safe, least recently used cache keyed by long positions,
 * bounded by the total "size" of its values (IE bytes)
 * and optionally by how long values can stay in the cache. <br><br>
 *
 * Values are owned by the cache while they're in it.
 * Whenever a value leaves the cache without being {@link #take taken}
 * (eviction, invalidation, replacement, clearing, expiration),
 * the {@link IEvictionListener} is called so the value can be freed. <br>
 * The listener is always called outside the cache's lock.
 *
 * @param <V> the value type
 */
public class SizeBoundedLruCache<V>
{
	private final LinkedHashMap<Long, Entry<V>> entryByKey = new LinkedHashMap<>(16, 0.75f, /*accessOrder*/ true);
	private final IEvictionListener<V> evictionListener;
	/** values older than this are dropped, 0 or less means values never expire */
	private final long maxAgeMs;

	private long maxTotalSize;
	private long totalSize = 0;

	/** allows quickly checking if the cache is empty without locking */
	private volatile int entryCount = 0;



	//=============//
	// constructor //
	//=============//
	//region

	/**
	 * @param maxTotalSize the max combined size of all values, 0 or less disables the cache
	 * @param maxAgeMs how long values can stay in the cache, 0 or less means values never expire
	 */
	public SizeBoundedLruCache(long maxTotalSize, long maxAgeMs, IEvictionListener<V> evictionListener)
	{
		this.maxTotalSize = maxTotalSize;
		this.maxAgeMs = maxAgeMs;
		this.evictionListener = evictionListener;
	}

	//endregion



	//=========//
	// methods //
	//=========//
	//region

	/**
	 * Adds the value to the cache, evicting the least recently used values if the cache is too big. <br>
	 * If the value is larger than the whole cache it's evicted immediately. <br>
	 * Any value already present for the key is evicted.
	 */
	public void put(long key, V value, long size, long nowMs)
	{
		ArrayList<V> evicted = new ArrayList<>();
		synchronized (this)
		{
			Entry<V> oldEntry = this.entryByKey.remove(key);
			if (oldEntry != null)
			{
				this.totalSize -= oldEntry.size;
				if (oldEntry.value != value)
				{
					evicted.add(oldEntry.value);
				}
			}

			if (size < 0
				|| this.maxTotalSize <= 0
				|| size > this.maxTotalSize)
			{
				// can't fit
				evicted.add(value);
			}
			else
			{
				this.entryByKey.put(key, new Entry<>(value, size, nowMs));
				this.totalSize += size;
				this.trimToSize(this.maxTotalSize, evicted);
			}

			this.entryCount = this.entryByKey.size();
		}
		this.notifyEvicted(evicted);
	}

	/**
	 * Removes the value from the cache and returns it,
	 * the caller becomes responsible for freeing it. <br>
	 * Returns null if nothing is cached for the key or the value expired.
	 */
	@Nullable
	public V take(long key, long nowMs)
	{
		if (this.entryCount == 0)
		{
			// quick check to avoid locking
			return null;
		}

		V expiredValue = null;
		synchronized (this)
		{
			Entry<V> entry = this.entryByKey.remove(key);
			if (entry == null)
			{
				return null;
			}

			this.totalSize -= entry.size;
			this.entryCount = this.entryByKey.size();

			if (!this.isExpired(entry, nowMs))
			{
				return entry.value;
			}
			expiredValue = entry.value;
		}

		this.evictionListener.onEvicted(expiredValue);
		return null;
	}

	/** @return true if a value is cached for this key (doesn't change the LRU order) */
	public synchronized boolean containsKey(long key) { return this.entryByKey.containsKey(key); }

	/** Evicts the value for the given key if present. */
	public void invalidate(long key)
	{
		if (this.entryCount == 0)
		{
			return;
		}

		V removedValue;
		synchronized (this)
		{
			Entry<V> entry = this.entryByKey.remove(key);
			if (entry == null)
			{
				return;
			}

			this.totalSize -= entry.size;
			this.entryCount = this.entryByKey.size();
			removedValue = entry.value;
		}
		this.evictionListener.onEvicted(removedValue);
	}

	/** Evicts every value whose key matches the predicate. */
	public void invalidateIf(LongPredicate keyPredicate)
	{
		if (this.entryCount == 0)
		{
			return;
		}

		ArrayList<V> evicted = new ArrayList<>();
		synchronized (this)
		{
			Iterator<Map.Entry<Long, Entry<V>>> iterator = this.entryByKey.entrySet().iterator();
			while (iterator.hasNext())
			{
				Map.Entry<Long, Entry<V>> mapEntry = iterator.next();
				if (keyPredicate.test(mapEntry.getKey()))
				{
					iterator.remove();
					this.totalSize -= mapEntry.getValue().size;
					evicted.add(mapEntry.getValue().value);
				}
			}
			this.entryCount = this.entryByKey.size();
		}
		this.notifyEvicted(evicted);
	}

	/** Evicts every value that has been in the cache for too long. */
	public void evictExpired(long nowMs)
	{
		if (this.entryCount == 0
			|| this.maxAgeMs <= 0)
		{
			return;
		}

		ArrayList<V> evicted = new ArrayList<>();
		synchronized (this)
		{
			Iterator<Map.Entry<Long, Entry<V>>> iterator = this.entryByKey.entrySet().iterator();
			while (iterator.hasNext())
			{
				Map.Entry<Long, Entry<V>> mapEntry = iterator.next();
				if (this.isExpired(mapEntry.getValue(), nowMs))
				{
					iterator.remove();
					this.totalSize -= mapEntry.getValue().size;
					evicted.add(mapEntry.getValue().value);
				}
			}
			this.entryCount = this.entryByKey.size();
		}
		this.notifyEvicted(evicted);
	}

	/** Changes the max size, evicting the least recently used values if needed. */
	public void setMaxTotalSize(long maxTotalSize)
	{
		ArrayList<V> evicted = new ArrayList<>();
		synchronized (this)
		{
			if (this.maxTotalSize == maxTotalSize)
			{
				return;
			}

			this.maxTotalSize = maxTotalSize;
			this.trimToSize(maxTotalSize, evicted);
			this.entryCount = this.entryByKey.size();
		}
		this.notifyEvicted(evicted);
	}

	/** Evicts everything. */
	public void clear()
	{
		ArrayList<V> evicted = new ArrayList<>();
		synchronized (this)
		{
			for (Entry<V> entry : this.entryByKey.values())
			{
				evicted.add(entry.value);
			}
			this.entryByKey.clear();
			this.totalSize = 0;
			this.entryCount = 0;
		}
		this.notifyEvicted(evicted);
	}

	public synchronized long getTotalSize() { return this.totalSize; }
	public synchronized long getMaxTotalSize() { return this.maxTotalSize; }
	public int size() { return this.entryCount; }

	//endregion



	//================//
	// helper methods //
	//================//
	//region

	/** must be called while synchronized */
	private void trimToSize(long maxSize, ArrayList<V> evicted)
	{
		Iterator<Entry<V>> iterator = this.entryByKey.values().iterator();
		while (this.totalSize > maxSize
			&& iterator.hasNext())
		{
			// access ordered, so the first entry is the least recently used one
			Entry<V> entry = iterator.next();
			iterator.remove();
			this.totalSize -= entry.size;
			evicted.add(entry.value);
		}
	}

	private boolean isExpired(Entry<V> entry, long nowMs) { return this.maxAgeMs > 0 && (nowMs - entry.addedTimeMs) >= this.maxAgeMs; }

	private void notifyEvicted(ArrayList<V> evicted)
	{
		for (int i = 0; i < evicted.size(); i++)
		{
			this.evictionListener.onEvicted(evicted.get(i));
		}
	}

	//endregion



	//================//
	// helper classes //
	//================//
	//region

	private static class Entry<V>
	{
		public final V value;
		public final long size;
		public final long addedTimeMs;

		public Entry(V value, long size, long addedTimeMs)
		{
			this.value = value;
			this.size = size;
			this.addedTimeMs = addedTimeMs;
		}
	}

	@FunctionalInterface
	public interface IEvictionListener<V>
	{
		/** called when a value leaves the cache without being taken, the value should be freed */
		void onEvicted(V value);
	}

	//endregion



}
