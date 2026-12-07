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

import com.seibel.distanthorizons.core.util.objects.SizeBoundedLruCache;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;

/** DistantEra: tests the memory bounded LRU cache used for zoomed LOD buffers. */
public class SizeBoundedLruCacheTest
{
	private static final long MAX_AGE_MS = 1_000;


	@Test
	public void evictsLeastRecentlyUsedBySize()
	{
		ArrayList<String> evicted = new ArrayList<>();
		SizeBoundedLruCache<String> cache = new SizeBoundedLruCache<>(100, MAX_AGE_MS, evicted::add);

		cache.put(1, "a", 40, 0);
		cache.put(2, "b", 40, 0);
		Assert.assertEquals(80, cache.getTotalSize());
		Assert.assertTrue(evicted.isEmpty());

		// touching "a" makes "b" the least recently used entry
		String a = cache.take(1, 0);
		Assert.assertEquals("a", a);
		cache.put(1, a, 40, 0);

		// over the limit, "b" is evicted
		cache.put(3, "c", 40, 0);
		Assert.assertEquals(Collections.singletonList("b"), evicted);
		Assert.assertEquals(80, cache.getTotalSize());
		Assert.assertEquals(2, cache.size());
		Assert.assertNull(cache.take(2, 0));
	}

	@Test
	public void takeTransfersOwnership()
	{
		ArrayList<String> evicted = new ArrayList<>();
		SizeBoundedLruCache<String> cache = new SizeBoundedLruCache<>(100, MAX_AGE_MS, evicted::add);

		cache.put(1, "a", 10, 0);
		Assert.assertEquals("a", cache.take(1, 10));
		Assert.assertEquals(0, cache.size());
		Assert.assertEquals(0, cache.getTotalSize());
		Assert.assertNull(cache.take(1, 10));

		// taken values are never passed to the eviction listener
		cache.clear();
		Assert.assertTrue(evicted.isEmpty());
	}

	@Test
	public void tooLargeOrDisabled()
	{
		ArrayList<String> evicted = new ArrayList<>();
		SizeBoundedLruCache<String> cache = new SizeBoundedLruCache<>(100, MAX_AGE_MS, evicted::add);

		// bigger than the whole cache, freed immediately
		cache.put(1, "big", 101, 0);
		Assert.assertEquals(Collections.singletonList("big"), evicted);
		Assert.assertEquals(0, cache.size());

		// a disabled cache frees everything immediately, including empty values
		evicted.clear();
		cache.put(2, "a", 50, 0);
		cache.setMaxTotalSize(0);
		Assert.assertEquals(Collections.singletonList("a"), evicted);
		cache.put(3, "empty", 0, 0);
		Assert.assertEquals(Arrays.asList("a", "empty"), evicted);
		Assert.assertEquals(0, cache.size());
	}

	@Test
	public void shrinkingEvictsOldest()
	{
		ArrayList<String> evicted = new ArrayList<>();
		SizeBoundedLruCache<String> cache = new SizeBoundedLruCache<>(100, MAX_AGE_MS, evicted::add);
		cache.put(1, "a", 30, 0);
		cache.put(2, "b", 30, 0);
		cache.put(3, "c", 30, 0);

		cache.setMaxTotalSize(50);
		Assert.assertEquals(Arrays.asList("a", "b"), evicted);
		Assert.assertEquals(30, cache.getTotalSize());
	}

	@Test
	public void replacingAKeyFreesTheOldValue()
	{
		ArrayList<String> evicted = new ArrayList<>();
		SizeBoundedLruCache<String> cache = new SizeBoundedLruCache<>(100, MAX_AGE_MS, evicted::add);
		cache.put(1, "old", 30, 0);
		cache.put(1, "new", 20, 0);

		Assert.assertEquals(Collections.singletonList("old"), evicted);
		Assert.assertEquals(20, cache.getTotalSize());
		Assert.assertEquals("new", cache.take(1, 0));
	}

	@Test
	public void invalidation()
	{
		ArrayList<String> evicted = new ArrayList<>();
		SizeBoundedLruCache<String> cache = new SizeBoundedLruCache<>(100, MAX_AGE_MS, evicted::add);
		cache.put(1, "a", 10, 0);
		cache.put(2, "b", 10, 0);
		cache.put(3, "c", 10, 0);
		cache.put(4, "d", 10, 0);

		cache.invalidate(2);
		cache.invalidate(42); // not present, nothing happens
		Assert.assertEquals(Collections.singletonList("b"), evicted);

		cache.invalidateIf((long key) -> key % 2 == 1);
		Assert.assertEquals(Arrays.asList("b", "a", "c"), evicted);
		Assert.assertEquals(1, cache.size());
		Assert.assertEquals(10, cache.getTotalSize());

		cache.clear();
		Assert.assertEquals(Arrays.asList("b", "a", "c", "d"), evicted);
		Assert.assertEquals(0, cache.getTotalSize());
	}

	@Test
	public void expiration()
	{
		ArrayList<String> evicted = new ArrayList<>();
		SizeBoundedLruCache<String> cache = new SizeBoundedLruCache<>(100, MAX_AGE_MS, evicted::add);
		cache.put(1, "a", 10, 0);
		cache.put(2, "b", 10, 500);

		// expired values aren't returned and are freed
		Assert.assertNull(cache.take(1, 1_000));
		Assert.assertEquals(Collections.singletonList("a"), evicted);

		cache.evictExpired(1_499);
		Assert.assertEquals(1, cache.size());
		cache.evictExpired(1_500);
		Assert.assertEquals(Arrays.asList("a", "b"), evicted);
		Assert.assertEquals(0, cache.getTotalSize());
	}

}
