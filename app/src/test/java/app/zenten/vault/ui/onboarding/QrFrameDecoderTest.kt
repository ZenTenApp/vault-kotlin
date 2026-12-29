package app.zenten.vault.ui.onboarding

import app.zenten.vault.ui.keys.KeyQrCode
import app.zenten.vault.ui.keys.KeyQrParts
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class QrFrameDecoderTest {
    /** Renders the QR as an 8-bit luminance frame (dark = 0, light = 255) with a quiet zone. */
    private fun frameOf(text: String, scale: Int = 6): Triple<ByteArray, Int, Int> {
        val matrix = KeyQrCode.encode(text)
        val quiet = KeyQrCode.QUIET_ZONE_MODULES
        val size = (matrix.width + 2 * quiet) * scale
        val bytes = ByteArray(size * size) { 0xFF.toByte() }
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
            if (!matrix[x, y]) continue
            for (dy in 0 until scale) for (dx in 0 until scale) {
                bytes[((y + quiet) * scale + dy) * size + (x + quiet) * scale + dx] = 0
            }
        }
        return Triple(bytes, size, size)
    }

    @Test
    fun decodes_a_generated_qr_frame() {
        val payload = "VaultKey payload\nline two"
        val (bytes, w, h) = frameOf(payload)
        assertEquals(payload, QrFrameDecoder.decode(bytes, w, w, h))
    }

    @Test
    fun decodes_a_full_size_key_part_that_fills_only_part_of_the_camera_frame() {
        // The largest part Vault shows, held at 60% of a 1280x720 frame: modules then cover about
        // four pixels and do not line up with the pixel grid, as with a real camera.
        val payload = "VKQR1:0123456789abcdef:1/7:" + "aB3+".repeat(KeyQrParts.MAX_CHUNK_BYTES / 4)
        val matrix = KeyQrCode.encode(payload)
        val (width, height) = 1280 to 720
        val side = height * 0.6
        val pixelsPerModule = side / (matrix.width + 2 * KeyQrCode.QUIET_ZONE_MODULES)
        val left = (width - side) / 2
        val top = (height - side) / 2
        val frame = ByteArray(width * height) { i ->
            val x = Math.floor((i % width - left) / pixelsPerModule).toInt() - KeyQrCode.QUIET_ZONE_MODULES
            val y = Math.floor((i / width - top) / pixelsPerModule).toInt() - KeyQrCode.QUIET_ZONE_MODULES
            val dark = x in 0 until matrix.width && y in 0 until matrix.height && matrix[x, y]
            // Grey levels rather than pure black and white, as a photographed screen gives.
            (if (dark) 60 else 200).toByte()
        }

        assertEquals(payload, QrFrameDecoder.decode(frame, width, width, height))
    }

    @Test
    fun blank_frame_yields_null() {
        assertNull(QrFrameDecoder.decode(ByteArray(64 * 64) { 0x80.toByte() }, 64, 64, 64))
    }
}
