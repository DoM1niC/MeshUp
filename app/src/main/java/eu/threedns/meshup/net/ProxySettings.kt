package eu.threedns.meshup.net

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Eigene Datei (`datastore/proxy.preferences_pb`), nicht `settings`: Die geht ins Backup und beim Umzug mit – der Proxy
 * samt Passwort gehört aber zu diesem Gerät und seinem Netz.
 */
private val Context.proxyStore: DataStore<Preferences> by preferencesDataStore(name = "proxy")

/** Proxy-Einstellungen, wie sie auf der Seite stehen; wirksam ist nur [active]. */
data class ProxyPrefs(
    val enabled: Boolean = false,
    val type: ProxyType = ProxyType.SOCKS5,
    val host: String = "",
    val port: Int = 0,
    val user: String = "",
    val password: String = "",
) {
    /** Vollständig genug, um eingeschaltet zu werden. */
    val complete: Boolean get() =
        ProxyConfig.validHost(host) && port in 1..65535 && ProxyConfig.validCredential(user) && ProxyConfig.validCredential(password)

    /**
     * Der Proxy, über den alles geht – null = direkt. Eingeschaltet, aber unvollständig (sollte die Seite nie speichern) heißt
     * trotzdem Proxy: Die Verbindungen scheitern dann, statt still direkt zu gehen.
     */
    val active: ProxyConfig? get() = if (enabled) ProxyConfig(type, host, port, user, password) else null

    /** Die eingetragenen Werte als Proxy, auch ausgeschaltet (zum Testen vor dem Einschalten). */
    val config: ProxyConfig? get() = if (complete) ProxyConfig(type, host, port, user, password) else null
}

/**
 * Proxy dieses Geräts ([NetProxy]): beim Start synchron geladen – bevor irgendetwas ins Internet geht –, danach folgt
 * [NetProxy] jeder Änderung. Kein Abgleich mit den eigenen anderen Geräten (anderes Netz, andere Wege).
 */
class ProxySettings(context: Context, scope: CoroutineScope) {
    private val store = context.proxyStore

    private object Keys {
        val enabled = booleanPreferencesKey("enabled")
        val type = stringPreferencesKey("type")
        val host = stringPreferencesKey("host")
        val port = intPreferencesKey("port")
        val user = stringPreferencesKey("user")
        val password = stringPreferencesKey("password")
    }

    private fun Preferences.toPrefs() = ProxyPrefs(
        enabled = this[Keys.enabled] ?: false,
        type = if (this[Keys.type] == ProxyType.HTTP.scheme) ProxyType.HTTP else ProxyType.SOCKS5,
        host = this[Keys.host].orEmpty(),
        port = this[Keys.port] ?: 0,
        user = this[Keys.user].orEmpty(),
        password = this[Keys.password].orEmpty(),
    )

    private val initial: ProxyPrefs = runBlocking { store.data.first() }.toPrefs()

    val prefs: StateFlow<ProxyPrefs> = store.data.map { it.toPrefs() }.stateIn(scope, SharingStarted.Eagerly, initial)

    init {
        NetProxy.update(initial.active)
        scope.launch { prefs.collect { NetProxy.update(it.active) } }
    }

    /** Alles auf einmal speichern (die Seite prüft vorher: eingeschaltet nur mit [ProxyPrefs.complete]). */
    suspend fun save(p: ProxyPrefs) {
        store.edit {
            it[Keys.enabled] = p.enabled && p.complete
            it[Keys.type] = p.type.scheme
            it[Keys.host] = p.host.trim()
            it[Keys.port] = p.port
            it[Keys.user] = p.user
            it[Keys.password] = p.password
        }
    }

    suspend fun setEnabled(enabled: Boolean) {
        store.edit { it[Keys.enabled] = enabled && it.toPrefs().complete }
    }
}
