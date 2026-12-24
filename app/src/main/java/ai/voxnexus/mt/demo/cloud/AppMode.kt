package ai.voxnexus.mt.demo.cloud

import android.content.Context

/**
 * WP-08 app-wide mode state (P-12, F1/F2 ratified 2026-12-24).
 * Local is the default; switching is explicit user action only,
 * never automatic on error, config change, or restart. Persisted
 * across process death. No dispatch exists in WP-08.
 */
enum class AppMode { LOCAL, CLOUD }

interface AppModeStore {
    fun load(): AppMode
    fun save(mode: AppMode)
}

class SharedPreferencesAppModeStore(context: Context) : AppModeStore {
    private val prefs = context.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE,
    )

    override fun load(): AppMode =
        if (prefs.getString(KEY_MODE, null) == AppMode.CLOUD.name) {
            AppMode.CLOUD
        } else {
            AppMode.LOCAL
        }

    override fun save(mode: AppMode) {
        prefs.edit().putString(KEY_MODE, mode.name).apply()
    }

    private companion object {
        const val PREFS_NAME = "skimlingo_app_mode"
        const val KEY_MODE = "mode"
    }
}

/** Cloud setup completeness for the WP-08 setup/error state. */
enum class CloudSetupState { NOT_CONFIGURED, MISSING_KEY, READY }

object CloudSetup {
    fun state(
        configLoad: CloudConfigLoad,
        credentialState: CredentialState,
    ): CloudSetupState = when {
        configLoad !is CloudConfigLoad.Loaded ->
            CloudSetupState.NOT_CONFIGURED
        credentialState != CredentialState.ACTIVE ->
            CloudSetupState.MISSING_KEY
        else -> CloudSetupState.READY
    }

    /** Cloud destinations are reachable only in Cloud Mode (F2). */
    fun cloudSettingsReachable(mode: AppMode): Boolean =
        mode == AppMode.CLOUD
}
