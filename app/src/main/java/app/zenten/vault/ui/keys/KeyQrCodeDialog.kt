package app.zenten.vault.ui.keys

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.zenten.vault.R
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.WriterException
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.delay

/**
 * Encodes one part of a key's text (see [KeyQrParts]) as a QR code matrix.
 *
 * Error correction is medium: a phone camera reading a screen needs some tolerance for glare and
 * moiré, and each part is short enough that the extra redundancy still fits in a version a phone
 * scans reliably.
 */
internal object KeyQrCode {
    /** Quiet-zone width in modules. The QR spec asks for 4; scanners fail without it. */
    const val QUIET_ZONE_MODULES = 4

    /** Returns the raw module matrix with no margin; the UI draws the quiet zone itself. */
    @Throws(WriterException::class)
    fun encode(text: String): BitMatrix = QRCodeWriter().encode(
        text,
        BarcodeFormat.QR_CODE,
        0,
        0,
        mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 0,
            // ZXing otherwise uses Latin-1 and silently replaces other characters in a key's label
            // with "?", which would make the reassembled text fail its integrity check.
            EncodeHintType.CHARACTER_SET to "UTF-8",
        ),
    )
}

/** How long each code stays up: long enough for several camera frames, short enough not to drag. */
private const val PartDurationMillis = 800L

/**
 * Dialog that shows [text] as a repeating sequence of QR codes. It appears only after the user taps a button and
 * passes the passphrase check, and is removed as soon as it is dismissed.
 *
 * The codes advance on their own because the scanner accepts them in any order. Pause and Next let
 * the user hold or step to a part the other device is missing.
 *
 * Each code is drawn black on a white square regardless of theme, because scanners expect
 * dark modules on a light background even in dark mode.
 *
 * @param title heading that names the key being shown.
 * @param text the text the scanner ends up with, the same as the notes and clipboard exports.
 * @param onDismiss invoked by Close and by scrim taps; the caller drops [text] here.
 */
@Composable
internal fun KeyQrCodeDialog(
    title: String,
    text: String,
    onDismiss: () -> Unit,
) {
    // Encoded once up front, so advancing to the next part never stalls or re-encodes. Null when
    // the text cannot be shown, for example because it needs too many codes.
    val matrices = remember(text) { runCatching { KeyQrParts.split(text).map(KeyQrCode::encode) }.getOrNull() }
    var current by remember(text) { mutableIntStateOf(0) }
    var paused by remember(text) { mutableStateOf(false) }
    val partCount = matrices?.size ?: 0
    // Keyed on the current part too, so pressing Next gives the new part its full time on screen.
    LaunchedEffect(text, current, paused) {
        if (paused || partCount < 2) return@LaunchedEffect
        delay(PartDurationMillis)
        current = (current + 1) % partCount
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (matrices == null) {
                    Text(stringResource(R.string.key_qr_too_large_error), color = MaterialTheme.colorScheme.error)
                } else {
                    QrCodeImage(matrices[current])
                    if (partCount > 1) {
                        Text(
                            text = stringResource(R.string.key_qr_part_counter, current + 1, partCount),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { paused = !paused }) {
                                Text(stringResource(if (paused) R.string.key_qr_resume_action else R.string.key_qr_pause_action))
                            }
                            TextButton(onClick = { current = (current + 1) % partCount }) {
                                Text(stringResource(R.string.key_qr_next_action))
                            }
                        }
                    }
                }
                Text(
                    text = stringResource(R.string.key_qr_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}

/**
 * Draws a QR matrix as one vector path, scaled to fill a square. Vector drawing keeps the
 * modules sharp at any density; a bitmap would blur at fractional scales.
 */
@Composable
private fun QrCodeImage(matrix: BitMatrix) {
    // Build the path once per matrix. Each dark module becomes a 1x1 square in module units,
    // and the transform below scales those units to the available pixels.
    val path = remember(matrix) {
        Path().apply {
            for (y in 0 until matrix.height) {
                for (x in 0 until matrix.width) {
                    if (matrix.get(x, y)) {
                        addRect(Rect(x.toFloat(), y.toFloat(), x + 1f, y + 1f))
                    }
                }
            }
        }
    }
    val quietZone = KeyQrCode.QUIET_ZONE_MODULES
    val totalModules = matrix.width + quietZone * 2
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .background(Color.White),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            // Scale first, then shift by the quiet zone in module units, so the margin scales too.
            val scaleFactor = size.minDimension / totalModules
            scale(scaleFactor, pivot = Offset.Zero) {
                translate(left = quietZone.toFloat(), top = quietZone.toFloat()) {
                    drawPath(path, Color.Black)
                }
            }
        }
    }
}
