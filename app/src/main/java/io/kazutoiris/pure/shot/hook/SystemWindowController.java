package io.kazutoiris.pure.shot.hook;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.SurfaceControl;
import android.view.WindowManager;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import io.github.libxposed.api.XposedInterface;

/**
 * Owns the registry of system window surfaces and applies {@code SKIP_SCREENSHOT} dynamically.
 *
 * <p>Window creation hooks only register the surface; every cross-process SurfaceFlinger call is
 * posted to the system_server main looper and coalesced. Unlike the legacy constructor flags, a
 * transaction can be applied and reverted at any time, which is what makes per-app and live
 * toggling possible.
 */
public final class SystemWindowController {

	private static final String TAG = "PureShot";

	/** Coalesces a burst of window registrations into one apply pass. */
	private static final long WINDOW_REGISTER_DEBOUNCE_MS = 50L;

	private final XposedInterface xposed;
	private final PolicyStore policyStore;
	private final ForegroundAppTracker foregroundTracker;
	private final Handler handler = new Handler(Looper.getMainLooper());
	private final Map<SurfaceControl, Entry> registry = new WeakHashMap<>();
	private final Set<String> loggedFailures = ConcurrentHashMap.newKeySet();
	private final Method setSkipScreenshot;
	private final Runnable applyRunnable = this::applyNow;
	private final AtomicLong registryGeneration = new AtomicLong();
	private final boolean[] lastDesired = new boolean[Feature.values().length];

	private volatile boolean stopped;
	private volatile boolean moduleEnabled = true;
	private volatile boolean revertPending;
	private boolean applyScheduled;
	private long lastAppliedGeneration = -1L;
	private boolean hasLastPolicy;
	private String lastPackage = ForegroundAppTracker.FALLBACK_PACKAGE;

	public SystemWindowController(XposedInterface xposed, ClassLoader classLoader,
			PolicyStore policyStore, ForegroundAppTracker foregroundTracker) {
		this.xposed = xposed;
		this.policyStore = policyStore;
		this.foregroundTracker = foregroundTracker;
		// Seed the gate from the real master switch so a user who disabled the module does not get
		// one default apply pass from boot-time window registration.
		this.moduleEnabled = policyStore == null || policyStore.isModuleEnabled();
		Class<?> transactionClass = Reflect.findClass(
				"android.view.SurfaceControl$Transaction", classLoader);
		this.setSkipScreenshot = Reflect.findMethod(transactionClass, "setSkipScreenshot",
				SurfaceControl.class, boolean.class);
		if (setSkipScreenshot == null) {
			logOnce(Log.WARN, "SurfaceControl.Transaction#setSkipScreenshot unavailable", null);
		}
	}

	/**
	 * Registers a system window surface. Safe to call from WMS/ATMS threads; applying the policy
	 * itself always hops to the main looper.
	 */
	public void register(SurfaceControl surfaceControl, int windowType) {
		if (stopped || surfaceControl == null || setSkipScreenshot == null) {
			return;
		}
		Feature feature = WindowTypeFeatureMapper.map(windowType);
		if (feature == Feature.NONE) {
			return;
		}
		synchronized (registry) {
			Entry entry = registry.get(surfaceControl);
			if (entry == null) {
				registry.put(surfaceControl, new Entry(feature));
			} else {
				entry.feature = feature;
			}
		}
		registryGeneration.incrementAndGet();
		requestApplyDebounced();
	}

	/**
	 * Coalesces policy/foreground changes into a single main-thread pass. An already queued delayed
	 * pass is promoted to run immediately.
	 */
	public void requestApply() {
		if (stopped || setSkipScreenshot == null) {
			return;
		}
		if (!moduleEnabled && !revertPending) {
			return;
		}
		synchronized (this) {
			handler.removeCallbacks(applyRunnable);
			applyScheduled = true;
		}
		handler.post(applyRunnable);
	}

	/**
	 * Throttles window-registration bursts: the first registration schedules a pass after a short
	 * delay and later registrations only merge into it, so a stream of new windows cannot postpone
	 * the pass forever.
	 */
	private void requestApplyDebounced() {
		if (stopped || setSkipScreenshot == null || !moduleEnabled) {
			return;
		}
		synchronized (this) {
			if (applyScheduled) {
				return;
			}
			applyScheduled = true;
		}
		handler.postDelayed(applyRunnable, WINDOW_REGISTER_DEBOUNCE_MS);
	}

	/**
	 * Re-registers windows that already existed when the hooks were installed (boot-time windows,
	 * and all windows after a hot reload).
	 */
	public void rehydrateExistingWindows() {
		if (stopped) {
			return;
		}
		handler.post(this::rehydrateNow);
	}

	public void shutdown() {
		stopped = true;
		handler.removeCallbacksAndMessages(null);
		synchronized (this) {
			applyScheduled = false;
		}
		synchronized (registry) {
			registry.clear();
		}
		moduleEnabled = false;
		revertPending = false;
		lastAppliedGeneration = -1L;
		hasLastPolicy = false;
		// Intentionally do not clear SKIP_SCREENSHOT here: during hot reload the old generation
		// stays in place until the new one re-applies, avoiding a visible flash of system bars.
	}

	/**
	 * Gates the controller on the global master switch. Called from the policy callback, so it must
	 * be safe from any thread; the actual state change and revert pass run on the main looper.
	 */
	public void setModuleEnabled(boolean enabled) {
		if (moduleEnabled == enabled) {
			return;
		}
		moduleEnabled = enabled;
		handler.post(() -> {
			if (stopped) {
				return;
			}
			hasLastPolicy = false;      // force a full pass in both directions
			revertPending = !enabled;   // disabling must run one revert pass
			requestApply();
		});
	}

	private void applyNow() {
		if (stopped) {
			return;
		}
		synchronized (this) {
			applyScheduled = false;
		}

		boolean enabled = moduleEnabled;
		if (!enabled && !revertPending) {
			return;
		}

		long generation = registryGeneration.get();
		String packageName = enabled && foregroundTracker != null
				? foregroundTracker.packageForPolicy()
				: ForegroundAppTracker.FALLBACK_PACKAGE;

		// Resolve the policy vector once per pass instead of once per window.
		boolean[] desired = new boolean[Feature.values().length];
		if (enabled && policyStore != null) {
			PolicyStore.Snapshot snapshot = policyStore.get();
			for (Feature feature : Feature.configurable()) {
				desired[feature.ordinal()] = snapshot.isEnabled(feature, packageName);
			}
		}

		// Same effective policy and no new window registration: nothing to do.
		if (enabled && !revertPending
				&& generation == lastAppliedGeneration
				&& hasLastPolicy
				&& Arrays.equals(desired, lastDesired)) {
			lastPackage = packageName;
			xposed.log(Log.DEBUG, TAG, "apply skipped (unchanged), foreground=" + lastPackage);
			return;
		}

		// Collect under the registry lock; validity checks and SurfaceFlinger calls stay outside.
		List<Target> targets = new ArrayList<>();
		synchronized (registry) {
			Iterator<Map.Entry<SurfaceControl, Entry>> iterator = registry.entrySet().iterator();
			while (iterator.hasNext()) {
				Map.Entry<SurfaceControl, Entry> item = iterator.next();
				SurfaceControl surface = item.getKey();
				Entry entry = item.getValue();
				if (surface == null || entry == null) {
					iterator.remove();
					continue;
				}
				boolean want = enabled && desired[entry.feature.ordinal()];
				if (entry.appliedSkip != null && entry.appliedSkip == want) {
					continue;
				}
				targets.add(new Target(surface, entry, want));
			}
		}
		for (Iterator<Target> iterator = targets.iterator(); iterator.hasNext(); ) {
			Target target = iterator.next();
			if (!isValid(target.surface)) {
				remove(target.surface);
				iterator.remove();
			}
		}

		// One transaction for every window in this pass; the batch is committed exactly once.
		boolean appliedAll = true;
		List<Target> applied = new ArrayList<>(targets.size());
		if (!targets.isEmpty()) {
			SurfaceControl.Transaction transaction = new SurfaceControl.Transaction();
			try {
				for (Target target : targets) {
					try {
						setSkipScreenshot.invoke(transaction, target.surface, target.desired);
						applied.add(target);
					} catch (Throwable t) {
						logOnce(Log.WARN, "failed to queue SKIP_SCREENSHOT=" + target.desired, t);
						remove(target.surface);
					}
				}
				if (!applied.isEmpty()) {
					transaction.apply();
				}
			} catch (Throwable t) {
				appliedAll = false;
				logOnce(Log.WARN, "failed to apply SKIP_SCREENSHOT batch", t);
			} finally {
				try {
					transaction.close();
				} catch (Throwable ignored) {
					// Nothing useful to do here.
				}
			}

			if (appliedAll) {
				synchronized (registry) {
					for (Target target : applied) {
						if (registry.get(target.surface) == target.entry) {
							target.entry.appliedSkip = target.desired;
						}
					}
				}
			}
		}

		// Only a fully successful pass updates the "already applied" state; failures retry.
		if (appliedAll) {
			System.arraycopy(desired, 0, lastDesired, 0, desired.length);
			lastPackage = packageName;
			hasLastPolicy = true;
			lastAppliedGeneration = generation;
			revertPending = false;
			if (!applied.isEmpty()) {
				xposed.log(Log.DEBUG, TAG, "applied SKIP_SCREENSHOT to " + applied.size()
						+ " window(s), foreground=" + packageName);
			}
		}
	}

	private boolean isValid(SurfaceControl surfaceControl) {
		try {
			return surfaceControl.isValid();
		} catch (Throwable t) {
			return false;
		}
	}

	private void remove(SurfaceControl surfaceControl) {
		synchronized (registry) {
			registry.remove(surfaceControl);
		}
	}

	private void rehydrateNow() {
		if (stopped) {
			return;
		}
		try {
			Object wms = lookupService("window");
			if (wms == null) {
				logOnce(Log.WARN, "WindowManagerService unavailable for rehydrate", null);
				return;
			}
			Class<?> wmsClass = wms.getClass();
			Field windowMapField = Reflect.findField(wmsClass, "mWindowMap");
			Object windowMap = Reflect.get(windowMapField, wms);
			if (!(windowMap instanceof Map)) {
				logOnce(Log.WARN, "WindowManagerService#mWindowMap unavailable", null);
				return;
			}

			Field globalLockField = Reflect.findField(wmsClass, "mGlobalLock");
			Object globalLock = Reflect.get(globalLockField, wms);
			Object guard = globalLock != null ? globalLock : wms;

			List<WindowSurface> windows = new ArrayList<>();
			Field attrsField = null;
			Field surfaceField = null;
			// Copy field values under the WMS lock, but never call into SurfaceFlinger there.
			synchronized (guard) {
				for (Object windowState : ((Map<?, ?>) windowMap).values()) {
					if (windowState == null) {
						continue;
					}
					if (attrsField == null) {
						attrsField = Reflect.findField(windowState.getClass(), "mAttrs");
						surfaceField = Reflect.findField(windowState.getClass(), "mSurfaceControl");
					}
					Object attrs = Reflect.get(attrsField, windowState);
					Object surface = Reflect.get(surfaceField, windowState);
					if (attrs instanceof WindowManager.LayoutParams
							&& surface instanceof SurfaceControl) {
						windows.add(new WindowSurface(
								(SurfaceControl) surface,
								((WindowManager.LayoutParams) attrs).type));
					}
				}
			}

			for (WindowSurface window : windows) {
				register(window.surfaceControl, window.windowType);
			}
			xposed.log(Log.INFO, TAG, "rehydrated " + windows.size() + " existing window(s)");
		} catch (Throwable t) {
			logOnce(Log.WARN, "failed to rehydrate existing windows", t);
		}
	}

	private static Object lookupService(String name) {
		Class<?> serviceManager = Reflect.findClass(
				"android.os.ServiceManager", SystemWindowController.class.getClassLoader());
		Method getService = Reflect.findMethod(serviceManager, "getService", String.class);
		return Reflect.call(getService, null, name);
	}

	private void logOnce(int priority, String message, Throwable t) {
		if (!loggedFailures.add(message)) {
			return;
		}
		if (t == null) {
			xposed.log(priority, TAG, message);
		} else {
			xposed.log(priority, TAG, message, t);
		}
	}

	private static final class Entry {
		Feature feature;
		Boolean appliedSkip;

		Entry(Feature feature) {
			this.feature = feature;
		}
	}

	private static final class Target {
		final SurfaceControl surface;
		final Entry entry;
		final boolean desired;

		Target(SurfaceControl surface, Entry entry, boolean desired) {
			this.surface = surface;
			this.entry = entry;
			this.desired = desired;
		}
	}

	private static final class WindowSurface {
		final SurfaceControl surfaceControl;
		final int windowType;

		WindowSurface(SurfaceControl surfaceControl, int windowType) {
			this.surfaceControl = surfaceControl;
			this.windowType = windowType;
		}
	}
}
