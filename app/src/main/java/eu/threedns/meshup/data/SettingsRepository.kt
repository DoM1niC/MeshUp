package eu.threedns.meshup.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

data class MyProfile(
    val name: String = "",
    val about: String = "",
    val avatarPath: String? = null,
    val avatarHash: String? = null,
    val bannerPath: String? = null,
    val bannerHash: String? = null,
    /** Steigt bei jeder Änderung; Kontakte bekommen das Profil, wenn ihre Version älter ist. */
    val version: Long = 0,
)

object ThemeMode {
    const val SYSTEM = 0
    const val LIGHT = 1
    const val DARK = 2
}

data class AppSettings(
    val onboarded: Boolean = false,
    val readReceipts: Boolean = true,
    val relayEnabled: Boolean = true,
    val relayLimitMb: Int = 64,
    val lanEnabled: Boolean = true,
    val bluetoothEnabled: Boolean = true,
    val runInBackground: Boolean = true,
    val notifications: Boolean = true,
    val theme: Int = ThemeMode.SYSTEM,
    val enterToSend: Boolean = false,
    /** Feste Gegenstellen als "host:port" — z. B. über VPN erreichbare Geräte. */
    val manualPeers: Set<String> = emptySet(),
    /** Vorauswahl der Medienqualität beim Senden (Ordinal von MediaQuality). */
    val mediaQuality: Int = 1,
)

class SettingsRepository(context: Context, scope: CoroutineScope) {
    private val store = context.dataStore

    private object Keys {
        val name = stringPreferencesKey("profile_name")
        val about = stringPreferencesKey("profile_about")
        val avatarPath = stringPreferencesKey("profile_avatar_path")
        val avatarHash = stringPreferencesKey("profile_avatar_hash")
        val bannerPath = stringPreferencesKey("profile_banner_path")
        val bannerHash = stringPreferencesKey("profile_banner_hash")
        val version = longPreferencesKey("profile_version")
        val onboarded = booleanPreferencesKey("onboarded")
        val readReceipts = booleanPreferencesKey("read_receipts")
        val relay = booleanPreferencesKey("relay_enabled")
        val relayLimit = intPreferencesKey("relay_limit_mb")
        val lan = booleanPreferencesKey("lan_enabled")
        val bluetooth = booleanPreferencesKey("bluetooth_enabled")
        val background = booleanPreferencesKey("run_in_background")
        val notifications = booleanPreferencesKey("notifications")
        val theme = intPreferencesKey("theme")
        val enterToSend = booleanPreferencesKey("enter_to_send")
        val manualPeers = stringSetPreferencesKey("manual_peers")
        val mediaQuality = intPreferencesKey("media_quality")
    }

    private fun Preferences.toProfile() = MyProfile(
        name = this[Keys.name] ?: "",
        about = this[Keys.about] ?: "",
        avatarPath = this[Keys.avatarPath],
        avatarHash = this[Keys.avatarHash],
        bannerPath = this[Keys.bannerPath],
        bannerHash = this[Keys.bannerHash],
        version = this[Keys.version] ?: 0,
    )

    private fun Preferences.toSettings() = AppSettings(
        onboarded = this[Keys.onboarded] ?: false,
        readReceipts = this[Keys.readReceipts] ?: true,
        relayEnabled = this[Keys.relay] ?: true,
        relayLimitMb = this[Keys.relayLimit] ?: 64,
        lanEnabled = this[Keys.lan] ?: true,
        bluetoothEnabled = this[Keys.bluetooth] ?: true,
        runInBackground = this[Keys.background] ?: true,
        notifications = this[Keys.notifications] ?: true,
        theme = this[Keys.theme] ?: ThemeMode.SYSTEM,
        enterToSend = this[Keys.enterToSend] ?: false,
        manualPeers = this[Keys.manualPeers] ?: emptySet(),
        mediaQuality = this[Keys.mediaQuality] ?: 1,
    )

    // Einmal synchron laden, damit Start-Entscheidungen (Onboarding, Theme) nicht flackern.
    private val initial: Preferences = runBlocking { store.data.first() }

    val profile: StateFlow<MyProfile> =
        store.data.map { it.toProfile() }.stateIn(scope, SharingStarted.Eagerly, initial.toProfile())

    val settings: StateFlow<AppSettings> =
        store.data.map { it.toSettings() }.stateIn(scope, SharingStarted.Eagerly, initial.toSettings())

    private suspend fun edit(block: (MutablePreferences) -> Unit) {
        store.edit { block(it) }
    }

    suspend fun updateProfile(profile: MyProfile) = edit {
        it[Keys.name] = profile.name
        it[Keys.about] = profile.about
        setOrRemove(it, Keys.avatarPath, profile.avatarPath)
        setOrRemove(it, Keys.avatarHash, profile.avatarHash)
        setOrRemove(it, Keys.bannerPath, profile.bannerPath)
        setOrRemove(it, Keys.bannerHash, profile.bannerHash)
        it[Keys.version] = maxOf(System.currentTimeMillis(), profile.version + 1)
    }

    private fun setOrRemove(prefs: MutablePreferences, key: Preferences.Key<String>, value: String?) {
        if (value != null) prefs[key] = value else prefs.remove(key)
    }

    suspend fun setOnboarded() = edit { it[Keys.onboarded] = true }
    suspend fun setReadReceipts(v: Boolean) = edit { it[Keys.readReceipts] = v }
    suspend fun setRelayEnabled(v: Boolean) = edit { it[Keys.relay] = v }
    suspend fun setRelayLimitMb(v: Int) = edit { it[Keys.relayLimit] = v }
    suspend fun setLanEnabled(v: Boolean) = edit { it[Keys.lan] = v }
    suspend fun setBluetoothEnabled(v: Boolean) = edit { it[Keys.bluetooth] = v }
    suspend fun setRunInBackground(v: Boolean) = edit { it[Keys.background] = v }
    suspend fun setNotifications(v: Boolean) = edit { it[Keys.notifications] = v }
    suspend fun setTheme(v: Int) = edit { it[Keys.theme] = v }
    suspend fun setEnterToSend(v: Boolean) = edit { it[Keys.enterToSend] = v }
    suspend fun setMediaQuality(v: Int) = edit { it[Keys.mediaQuality] = v }

    suspend fun addManualPeer(address: String) = edit {
        it[Keys.manualPeers] = (it[Keys.manualPeers] ?: emptySet()) + address
    }

    suspend fun removeManualPeer(address: String) = edit {
        it[Keys.manualPeers] = (it[Keys.manualPeers] ?: emptySet()) - address
    }
}
