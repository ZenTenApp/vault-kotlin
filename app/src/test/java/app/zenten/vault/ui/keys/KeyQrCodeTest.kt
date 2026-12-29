package app.zenten.vault.ui.keys

import app.zenten.vault.data.model.Key
import com.google.zxing.BinaryBitmap
import com.google.zxing.LuminanceSource
import com.google.zxing.common.BitMatrix
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

class KeyQrCodeTest {
    @Test
    fun notes_export_text_round_trips_through_the_qr_codes_unchanged() {
        val key = Key(
            createdAt = 1_700_000_000_000_000L,
            zenTenKey = goldenEncryptedKey(),
            // Outside Latin-1, including a surrogate pair: ZXing would replace these by default.
            keyName = "ذاتی key 🔑",
        )
        val payload = LocalKeyBackupShare.keyExportText(key)

        val assembler = KeyQrAssembler()
        val results = KeyQrParts.split(payload).shuffled(Random(1)).map { assembler.add(decode(KeyQrCode.encode(it))) }

        // The codes must carry exactly the export text, so scanning them yields the same content.
        assertEquals(KeyQrAssembler.Result.Complete(payload), results.last())
        assertTrue(results.dropLast(1).all { it is KeyQrAssembler.Result.Progress })
    }

    @Test
    fun each_code_of_a_real_key_stays_coarse_enough_to_scan() {
        val key = Key(createdAt = 1_700_000_000_000_000L, zenTenKey = goldenEncryptedKey(), keyName = "k")
        val widths = KeyQrParts.split(LocalKeyBackupShare.keyExportText(key)).map { KeyQrCode.encode(it).width }

        assertEquals(7, widths.size)
        // Version 20 is 97 modules, about 7 camera pixels per module at the requested frame height.
        assertTrue(widths.all { it <= 97 }, "widths: $widths")
        assertEquals(1, widths.distinct().size, "codes should not change size while cycling")
    }

    @Test
    fun matrix_is_square_and_has_no_margin_of_its_own() {
        val matrix = KeyQrCode.encode("Vault")

        assertEquals(matrix.width, matrix.height)
        // Version 1 is 21 modules; the 4-module quiet zone is drawn by the UI, not the matrix.
        assertEquals(21, matrix.width)
    }

    /** Renders the matrix with a quiet zone and reads it back with ZXing's reference decoder. */
    private fun decode(matrix: BitMatrix): String {
        val zone = KeyQrCode.QUIET_ZONE_MODULES
        val scale = 4
        val side = (matrix.width + zone * 2) * scale
        val luminance = IntArray(side * side) { index ->
            val px = index % side / scale - zone
            val py = index / side / scale - zone
            val dark = px in 0 until matrix.width && py in 0 until matrix.height && matrix.get(px, py)
            if (dark) 0x000000 else 0xFFFFFF
        }
        val source = object : LuminanceSource(side, side) {
            override fun getRow(y: Int, row: ByteArray?): ByteArray {
                val out = row?.takeIf { it.size >= width } ?: ByteArray(width)
                for (x in 0 until width) {
                    out[x] = (luminance[y * width + x] and 0xFF).toByte()
                }
                return out
            }

            override fun getMatrix(): ByteArray = ByteArray(width * height) { i ->
                (luminance[i] and 0xFF).toByte()
            }
        }
        return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text
    }

    /** Encrypted hybrid key from the golden crypto vectors, the same fixture the export tests use. */
    private fun goldenEncryptedKey(): String {
        val json = requireNotNull(javaClass.getResourceAsStream("/golden/crypto-vectors.json"))
            .bufferedReader()
            .use { it.readText() }
        return Regex("\\\"encryptedHybridPem\\\"\\s*:\\s*\\\"([^\\\"]+)\\\"")
            .find(json)!!
            .groupValues[1]
            .replace("\\n", "\n")
    }
}
