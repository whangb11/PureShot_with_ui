package io.kazutoiris.pure.shot.ui.settings

import android.content.Context
import io.kazutoiris.pure.shot.BuildConfig

/**
 * Source of the installed-application catalog.
 *
 * The interface exists so benchmark builds can inject a stable synthetic catalog instead of
 * depending on whatever happens to be installed on the test device.
 */
interface AppCatalog {
    suspend fun loadApps(): List<AppEntry>
}

/** Chooses the real `PackageManager` catalog, or the synthetic one in benchmark builds. */
object AppCatalogProvider {

    fun create(context: Context): AppCatalog =
        if (BuildConfig.BENCHMARK_SYNTHETIC_CATALOG) {
            SyntheticAppCatalog()
        } else {
            AppCatalogRepository(context)
        }
}
