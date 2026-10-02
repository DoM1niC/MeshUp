package eu.threedns.meshup.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Ob die App gerade geöffnet ist und wann sie es zuletzt war — daraus wird „online“ und
 * „zuletzt online“ bei anderen. Der Zeitpunkt überlebt einen Neustart des Prozesses.
 */
class AppPresence(private val settings: SettingsRepository, private val scope: CoroutineScope) {
    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    @Volatile
    var lastActive: Long = 0L
        private set

    init {
        scope.launch {
            val stored = settings.lastActive()
            if (stored > lastActive) lastActive = stored
        }
    }

    /** true, wenn sich etwas geändert hat. */
    fun set(active: Boolean): Boolean {
        if (_active.value == active) return false
        val now = System.currentTimeMillis()
        lastActive = now
        _active.value = active
        scope.launch { settings.setLastActive(now) }
        return true
    }
}
