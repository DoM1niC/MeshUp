package eu.threedns.meshup.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * Platz eines Reiters bzw. einer Seite, solange ihre Daten noch laden: der Ladeindikator aus M3 Expressive, mittig – statt des
 * Leer-Hinweises („Noch keine …“), der sonst kurz aufblitzt, bevor die Datenbank geantwortet hat. Er erscheint erst nach
 * [SHOW_AFTER_MS]: Meist ist die Antwort schneller da, und ein Indikator für einen Wimpernschlag flackerte genauso.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LoadingPlaceholder(modifier: Modifier = Modifier) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(SHOW_AFTER_MS)
        visible = true
    }
    Box(modifier.fillMaxWidth().padding(vertical = 96.dp), contentAlignment = Alignment.Center) {
        if (visible) LoadingIndicator()
    }
}

private const val SHOW_AFTER_MS = 150L
