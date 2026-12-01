package io.kazutoiris.pure.shot.hook;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * Decodes a per-app JSON payload at most once per distinct raw string.
 *
 * <p>{@code SharedPreferences#getString} may hand back a fresh {@link String} instance on every
 * read, so hits are matched with {@link Objects#equals} instead of identity. The configuration has
 * a single key, so keeping only the most recent payload is enough; no map or LRU is needed.
 *
 * <p>Callers are expected to hold their own lock if they need atomicity with other state. A cache
 * hit never re-runs the warning callback, so decode warnings are emitted once per distinct payload.
 */
final class PerAppConfigCache {

	private String rawJson;
	private PerAppConfig value;

	synchronized PerAppConfig decode(String json, Consumer<String> warning) {
		if (value != null && Objects.equals(rawJson, json)) {
			return value;
		}
		PerAppConfig decoded = PerAppConfig.decode(json, warning);
		rawJson = json;
		value = decoded;
		return decoded;
	}
}
