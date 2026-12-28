package eu.threedns.meshup.ui.lock

import eu.threedns.meshup.ui.components.CenteredScrollColumn
import androidx.compose.foundation.layout.PaddingValues
import eu.threedns.meshup.ui.components.safeBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import eu.threedns.meshup.R
import eu.threedns.meshup.lock.AppLock
import eu.threedns.meshup.lock.LockPrompt

/**
 * Inhalt der App unter der Sperre. Solange gesperrt, gilt er nur als „erstellt“: Ein offener Chat markiert
 * nichts als gelesen, Videos halten an, die Zurück-Taste wirkt nicht darunter, und Bedienhilfen lesen
 * nichts vor.
 */
@Composable
fun LockableContent(locked: Boolean, content: @Composable () -> Unit) {
    val parent = LocalLifecycleOwner.current
    // Schon beim ersten Zeichnen richtig begrenzen – sonst wäre ein wiederhergestellter Chat kurz „sichtbar“.
    val owner = remember(parent) { CappedLifecycleOwner(parent, maxState(locked)) }
    DisposableEffect(owner) { onDispose { owner.dispose() } }
    SideEffect { owner.max = maxState(locked) }
    // Unter der Sperre hält nichts die Tastatur: Sonst ginge sie hinter dem Sperrfenster zu und nach dem
    // Entsperren ungefragt wieder auf – und ihr Abstand bliebe womöglich stehen, obwohl sie zu ist.
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(locked) {
        if (locked) {
            keyboard?.hide()
            focus.clearFocus(force = true)
        }
    }
    CompositionLocalProvider(LocalLifecycleOwner provides owner) {
        Box(if (locked) Modifier.clearAndSetSemantics { } else Modifier) { content() }
    }
}

private fun maxState(locked: Boolean) = if (locked) Lifecycle.State.CREATED else Lifecycle.State.RESUMED

/** Lebenszyklus von [parent], aber höchstens [max]. */
private class CappedLifecycleOwner(private val parent: LifecycleOwner, max: Lifecycle.State) : LifecycleOwner {
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry

    var max: Lifecycle.State = max
        set(value) {
            if (field == value) return
            field = value
            sync()
        }

    private val observer = LifecycleEventObserver { _, _ -> sync() }

    init {
        parent.lifecycle.addObserver(observer)
    }

    private fun sync() {
        val current = parent.lifecycle.currentState
        val target = if (current == Lifecycle.State.DESTROYED) current else minOf(current, max)
        // Aus INITIALIZED geht es nicht direkt nach DESTROYED.
        if (target == Lifecycle.State.DESTROYED && registry.currentState == Lifecycle.State.INITIALIZED) return
        registry.currentState = target
    }

    fun dispose() {
        parent.lifecycle.removeObserver(observer)
    }
}

/**
 * Sperrbildschirm über der ganzen App: Logo, Hinweis, „Entsperren“. Fragt beim Erscheinen gleich selbst
 * nach Fingerabdruck bzw. PIN – nach einem Abbrechen aber erst wieder, wenn man die App verlassen hat.
 * Ein eigenes Vollbild-Fenster, damit auch offene Dialoge und Menüs der App darunter verschwinden. [onBack]: was die
 * Zurück-Taste tut, wenn sie nicht die App weglegen soll.
 */
@Composable
fun LockScreen(lock: AppLock, onBack: (() -> Unit)? = null) {
    val activity = LocalActivity.current ?: return
    val title = stringResource(R.string.applock_prompt_title)
    var error by remember { mutableStateOf<String?>(null) }
    var asked by rememberSaveable { mutableStateOf(false) }

    fun ask() {
        if (!lock.deviceSecure()) {
            lock.unlockWithoutDeviceLock()
            return
        }
        error = null
        LockPrompt.show(activity, lock, title) { ok, message ->
            if (!ok) error = message?.toString()
        }
    }

    LifecycleStartEffect(Unit) { onStopOrDispose { asked = false } }
    LifecycleResumeEffect(Unit) {
        if (!asked && !lock.authenticating) {
            asked = true
            ask()
        }
        onPauseOrDispose { }
    }
    Dialog(
        // Zurück legt die App weg, statt unter der Sperre zu blättern.
        onDismissRequest = { if (onBack != null) onBack() else activity.moveTaskToBack(true) },
        properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        LockContent(error) { ask() }
    }
}

@Composable
private fun LockContent(error: String?, onUnlock: () -> Unit) {
    // Eigenes Fenster: Symbole der Systemleisten passend zum Hintergrund einfärben.
    val view = LocalView.current
    val light = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    SideEffect {
        (view.parent as? DialogWindowProvider)?.window?.let { window ->
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = light
                isAppearanceLightNavigationBars = light
            }
        }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        // Scrollbar und seitlich sicher: Im Querformat ist der Bildschirm niedriger als Bild, Text und Knopf.
        CenteredScrollColumn(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeBars),
            contentPadding = PaddingValues(32.dp),
        ) {
            Box(contentAlignment = Alignment.BottomEnd) {
                Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.size(160.dp))
                Icon(
                    Icons.Outlined.Lock,
                    null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(end = 28.dp, bottom = 28.dp)
                        .size(32.dp),
                )
            }
            Text(
                stringResource(R.string.applock_locked_title),
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.applock_locked_text),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            error?.let {
                Spacer(Modifier.height(16.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
            }
            Spacer(Modifier.height(32.dp))
            Button(onClick = onUnlock) {
                Icon(Icons.Filled.Fingerprint, null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.applock_unlock))
            }
        }
    }
}
