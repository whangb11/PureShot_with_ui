package io.kazutoiris.pure.shot.ui.settings

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Fixed-size catalog used by the macrobenchmark build.
 *
 * By default entries have no declared icon so the benchmark exercises list composition, row
 * measurement and the generated-avatar path without depending on the device's installed packages
 * or on `PackageManager` timing. Pass `hasIcon = true` to exercise the loader path with a
 * synthetic (and therefore cache-missing) catalog. Real icon loading is covered by a separate
 * on-device run.
 */
class SyntheticAppCatalog(
    private val count: Int = DEFAULT_COUNT,
    private val hasIcon: Boolean = false,
) : AppCatalog {

    override suspend fun loadApps(): List<AppEntry> = withContext(Dispatchers.Default) {
        List(count) { index ->
            val number = (index + 1).toString().padStart(3, '0')
            AppEntry(
                packageName = "bench.synthetic.app$number",
                label = "Synthetic App $number",
                isSystem = false,
                isUpdatedSystem = false,
                hasLauncher = true,
                enabled = true,
                hasIcon = hasIcon,
            )
        }
    }

    private companion object {
        const val DEFAULT_COUNT = 500
    }
}
