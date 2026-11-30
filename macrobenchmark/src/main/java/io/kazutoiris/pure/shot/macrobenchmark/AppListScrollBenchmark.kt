package io.kazutoiris.pure.shot.macrobenchmark

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Scrolls the Apps list against the synthetic 500-app catalog injected by the `benchmark` build.
 *
 * The synthetic entries deliberately have no declared icon, so this journey isolates list
 * composition, row measurement and selector cost. Icon loading is measured separately on a device
 * with a real installed-app catalog.
 */
@RunWith(AndroidJUnit4::class)
class AppListScrollBenchmark {

    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    @Test
    fun scrollAppList() = benchmarkRule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.Partial(),
        iterations = ITERATIONS,
        startupMode = StartupMode.WARM,
        setupBlock = {
            pressHome()
            startApp()
            openAppsTab()
            waitForList()
        },
    ) {
        repeat(FLINGS) { flingUp() }
        repeat(FLINGS) { flingDown() }
    }

    private fun MacrobenchmarkScope.openAppsTab() {
        device.wait(Until.hasObject(By.res(TARGET_PACKAGE, "settings_tab_apps")), LOAD_TIMEOUT_MS)
        val tab = device.findObject(By.res(TARGET_PACKAGE, "settings_tab_apps"))
            ?: device.findObject(By.text("Apps"))
        check(tab != null) { "Apps tab was not found" }
        tab.click()
        device.waitForIdle()
    }

    private fun MacrobenchmarkScope.startApp() {
        // Macrobenchmark 1.3.4 passes an intent URI to `am start`; Android 17 rejects it
        // with "No intent supplied". Start the explicit component instead.
        device.executeShellCommand("am start -W -n $TARGET_PACKAGE/.ui.MainActivity")
        device.waitForIdle()
    }

    private fun MacrobenchmarkScope.waitForList() {
        check(
            device.wait(Until.hasObject(By.textStartsWith("Synthetic App")), LOAD_TIMEOUT_MS),
        ) { "Synthetic app list did not appear" }
        device.waitForIdle()
    }

    private fun MacrobenchmarkScope.flingUp() {
        device.swipe(
            device.displayWidth / 2,
            (device.displayHeight * 0.8f).toInt(),
            device.displayWidth / 2,
            (device.displayHeight * 0.2f).toInt(),
            SWIPE_STEPS,
        )
    }

    private fun MacrobenchmarkScope.flingDown() {
        device.swipe(
            device.displayWidth / 2,
            (device.displayHeight * 0.2f).toInt(),
            device.displayWidth / 2,
            (device.displayHeight * 0.8f).toInt(),
            SWIPE_STEPS,
        )
    }

    private companion object {
        const val TARGET_PACKAGE = "io.kazutoiris.pure.shot"
        const val ITERATIONS = 5
        const val FLINGS = 8
        const val SWIPE_STEPS = 12
        const val LOAD_TIMEOUT_MS = 5_000L
    }
}
