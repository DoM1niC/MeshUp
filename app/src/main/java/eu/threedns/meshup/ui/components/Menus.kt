package eu.threedns.meshup.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.DropdownMenuPopupPositionProvider
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** Ecken der Popup-Menüs — rund wie im aktuellen Material 3 (Expressive) und bei WhatsApp. */
val MenuShape = RoundedCornerShape(16.dp)

/** Popup-Menü im Stil der App: abgerundet, auf einer leicht abgehobenen Fläche mit Schatten. */
@Composable
fun MeshDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        offset = offset,
        shape = MenuShape,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 0.dp,
        shadowElevation = 8.dp,
        content = content,
    )
}

/**
 * ⋮-Menü einer schwebenden Leiste unten (HorizontalFloatingToolbar): aussehen wie [MeshDropdownMenu], aber direkt über dem
 * Knopf und bündig mit seinem Ende. DropdownMenu hält 48 dp Abstand zum unteren Rand des sichtbaren Fensters – die Leiste sitzt
 * tiefer, das Menü schwebte dann weit über ihr.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MeshToolbarMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    val position = remember(density) { AboveAnchor(gap = with(density) { 4.dp.roundToPx() }, margin = with(density) { 8.dp.roundToPx() }) }
    DropdownMenuPopup(expanded = expanded, onDismissRequest = onDismissRequest, popupPositionProvider = position) {
        Surface(shape = MenuShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 8.dp) {
            Column(
                Modifier
                    .padding(vertical = 8.dp)
                    .width(IntrinsicSize.Max)
                    .verticalScroll(rememberScrollState()),
                content = content,
            )
        }
    }
}

/** Menü über dem Anker ([gap] Luft), Ende an Ende; [margin] Abstand zum Fensterrand. Es wächst aus dem Anker heraus auf. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private class AboveAnchor(private val gap: Int, private val margin: Int) : DropdownMenuPopupPositionProvider {
    override var transformOrigin by mutableStateOf(TransformOrigin.Center)
        private set

    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val aligned = if (layoutDirection == LayoutDirection.Ltr) anchorBounds.right - popupContentSize.width else anchorBounds.left
        val x = aligned.coerceIn(margin, (windowSize.width - popupContentSize.width - margin).coerceAtLeast(margin))
        val y = (anchorBounds.top - gap - popupContentSize.height).coerceAtLeast(margin)
        transformOrigin = TransformOrigin(
            ((anchorBounds.center.x - x).toFloat() / popupContentSize.width.coerceAtLeast(1)).coerceIn(0f, 1f),
            ((anchorBounds.top - y).toFloat() / popupContentSize.height.coerceAtLeast(1)).coerceIn(0f, 1f),
        )
        return IntOffset(x, y)
    }
}
