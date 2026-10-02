package eu.threedns.meshup.ui.nav

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import eu.threedns.meshup.AppContainer
import kotlinx.serialization.Serializable

@Serializable
data object Onboarding : NavKey

@Serializable
data object Home : NavKey

@Serializable
data class Chat(val conversationId: String) : NavKey

@Serializable
data class ContactInfo(val key: String) : NavKey

@Serializable
data class GroupInfo(val groupId: String) : NavKey

/** Kontaktauswahl für neuen Chat bzw. Anruf. */
@Serializable
data class NewChat(val forCall: Boolean = false) : NavKey

/** Mitglieder wählen: neue Gruppe oder [addToGroup] erweitern. */
@Serializable
data class SelectMembers(val addToGroup: String? = null) : NavKey

/** „Kontakt hinzufügen": Mein Code / Scannen. [verifyKey] = Schlüssel per Scan bestätigen. */
@Serializable
data class AddContact(val scan: Boolean = false, val verifyKey: String? = null) : NavKey

@Serializable
data object Settings : NavKey

@Serializable
data object EditProfile : NavKey

@Serializable
data class ImageViewer(val path: String, val title: String) : NavKey

@Serializable
data class VideoPlayer(val fileId: String, val title: String) : NavKey

class Navigator(val backStack: NavBackStack<NavKey>) {
    fun open(key: NavKey) {
        backStack.add(key)
    }

    fun back() {
        if (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
    }

    /** Ersetzt den obersten Eintrag (z. B. Kontaktauswahl → Chat). */
    fun replace(key: NavKey) {
        if (backStack.isNotEmpty()) backStack.removeAt(backStack.lastIndex)
        backStack.add(key)
    }

    fun resetTo(key: NavKey) {
        backStack.clear()
        backStack.add(key)
    }

    /** Zum Chat springen: alles über der Startseite verwerfen. */
    fun openChat(conversationId: String) {
        while (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
        backStack.add(Chat(conversationId))
    }
}

val LocalContainer = staticCompositionLocalOf<AppContainer> { error("Kein AppContainer") }
val LocalNavigator = staticCompositionLocalOf<Navigator> { error("Kein Navigator") }
