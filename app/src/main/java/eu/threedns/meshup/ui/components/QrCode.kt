package eu.threedns.meshup.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import eu.threedns.meshup.R
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

fun qrBitmap(content: String, foreground: Int, background: Int, correction: ErrorCorrectionLevel = ErrorCorrectionLevel.H): ImageBitmap {
    // Hohe Fehlerkorrektur, damit das Profilbild in der Mitte nicht stört.
    val hints = mapOf(EncodeHintType.ERROR_CORRECTION to correction, EncodeHintType.MARGIN to 1)
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints)
    val bitmap = Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
    for (y in 0 until matrix.height) {
        for (x in 0 until matrix.width) bitmap.setPixel(x, y, if (matrix[x, y]) foreground else background)
    }
    return bitmap.asImageBitmap()
}

/** QR-Code mit Profilbild in der Mitte, wie „Mein Code" bei WhatsApp. */
@Composable
fun QrCodeWithAvatar(content: String, avatarPath: String?, size: Dp, color: Color = Color(0xFF111B21)) {
    val fg = color.toArgb()
    val image = remember(content, fg) { qrBitmap(content, fg, android.graphics.Color.WHITE) }
    Box(
        Modifier
            .size(size)
            .background(Color.White)
            .padding(8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Image(image, contentDescription = stringResource(R.string.components_qr_code), filterQuality = FilterQuality.None, modifier = Modifier.fillMaxSize())
        Avatar(
            avatarPath,
            size * 0.2f,
            Modifier.border(3.dp, Color.White, CircleShape),
        )
    }
}
