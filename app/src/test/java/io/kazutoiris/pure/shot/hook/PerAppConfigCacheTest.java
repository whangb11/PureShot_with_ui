package io.kazutoiris.pure.shot.hook;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;

public class PerAppConfigCacheTest {

	private static final String APP = "com.example.app";
	private static final String OFF_JSON =
			"{\"version\":1,\"apps\":{\"" + APP + "\":{\"master\":\"off\"}}}";
	private static final String ON_JSON =
			"{\"version\":1,\"apps\":{\"" + APP + "\":{\"master\":\"on\"}}}";

	@Test
	public void sameJsonDecodesOnce() {
		PerAppConfigCache cache = new PerAppConfigCache();

		PerAppConfig first = cache.decode(new String(OFF_JSON), message -> { });
		PerAppConfig second = cache.decode(new String(OFF_JSON), message -> { });

		assertSame(first, second);
		assertEquals(Override.OFF, second.get(APP).getMaster());
	}

	@Test
	public void changedJsonIsDecodedAgain() {
		PerAppConfigCache cache = new PerAppConfigCache();

		PerAppConfig off = cache.decode(OFF_JSON, null);
		PerAppConfig on = cache.decode(ON_JSON, null);

		assertNotSame(off, on);
		assertEquals(Override.OFF, off.get(APP).getMaster());
		assertEquals(Override.ON, on.get(APP).getMaster());
	}

	@Test
	public void cacheHitDoesNotRepeatWarnings() {
		PerAppConfigCache cache = new PerAppConfigCache();
		String json = "{\"version\":1,\"apps\":{\"" + APP
				+ "\":{\"features\":{\"made_up\":true}}}}";
		AtomicInteger warnings = new AtomicInteger();

		cache.decode(json, message -> warnings.incrementAndGet());
		cache.decode(new String(json), message -> warnings.incrementAndGet());

		assertEquals(1, warnings.get());
	}

	@Test
	public void nullAndEmptyJsonAreSafe() {
		PerAppConfigCache cache = new PerAppConfigCache();

		assertSame(PerAppConfig.EMPTY, cache.decode(null, null));
		assertSame(PerAppConfig.EMPTY, cache.decode("", null));
		assertTrue(cache.decode("   ", null).isEmpty());
	}

	@Test
	public void onlyMostRecentJsonIsKept() {
		PerAppConfigCache cache = new PerAppConfigCache();

		PerAppConfig first = cache.decode(OFF_JSON, null);
		cache.decode(ON_JSON, null);
		PerAppConfig again = cache.decode(OFF_JSON, null);

		assertNotSame(first, again);
		assertEquals(Override.OFF, again.get(APP).getMaster());
	}
}
