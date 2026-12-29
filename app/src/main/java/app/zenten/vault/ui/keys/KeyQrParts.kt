package app.zenten.vault.ui.keys

import app.zenten.vault.crypto.SshKeyCodec
import java.security.MessageDigest

/**
 * Splits a key export into several QR codes, because an `ssh-mldsa44-ed25519` key does not fit in
 * one, and describes the text format the scanner reads back.
 *
 * Each code carries `VKQR1:<id>:<part>/<total>:<chunk>`. The id is the start of the SHA-256 of the
 * whole text. It tells sets apart and catches accidental corruption or mixing. It does not prove
 * who made the codes: the reassembled key still goes through the same checks as a pasted one.
 */
internal object KeyQrParts {
    /** Format marker. A changed format needs a new number so old scanners do not misread it. */
    const val PREFIX = "VKQR1"

    /**
     * Largest chunk in UTF-8 bytes. A code can hold about four times this, but its modules would be
     * too small for a phone camera to read reliably from another phone's screen.
     */
    const val MAX_CHUNK_BYTES = 600

    /** Most parts a set may declare; bounds what the scanner stores for untrusted codes. */
    const val MAX_PARTS = 32

    private const val ID_HEX_CHARS = 16
    private val partPattern = Regex(
        "$PREFIX:([0-9a-f]{$ID_HEX_CHARS}):(\\d{1,2})/(\\d{1,2}):(.+)",
        RegexOption.DOT_MATCHES_ALL, // the export text contains line breaks
    )

    /** One scanned code. [index] is zero-based; the number shown and encoded starts at 1. */
    data class Part(val id: String, val index: Int, val total: Int, val chunk: String)

    /** Returns the text of each QR code, in order. */
    fun split(text: String): List<String> {
        require(text.isNotEmpty()) { "Nothing to encode" }
        val bytes = text.toByteArray().size
        // Spread the text evenly instead of leaving a short last part, so every code has about the
        // same density and the picture does not change size while the codes cycle.
        val count = (bytes + MAX_CHUNK_BYTES - 1) / MAX_CHUNK_BYTES
        val chunks = chunk(text, (bytes + count - 1) / count)
        require(chunks.size <= MAX_PARTS) { "Text needs more than $MAX_PARTS QR codes" }
        val id = idOf(text)
        return chunks.mapIndexed { index, chunk -> "$PREFIX:$id:${index + 1}/${chunks.size}:$chunk" }
    }

    /** Reads one scanned code, or returns null when it is not a well-formed part. */
    fun parse(scanned: String): Part? {
        val (id, number, total, chunk) = partPattern.matchEntire(scanned)?.destructured ?: return null
        val count = total.toInt()
        val index = number.toInt() - 1
        if (count !in 1..MAX_PARTS || index !in 0 until count) return null
        if (chunk.length > MAX_CHUNK_BYTES) return null
        return Part(id, index, count, chunk)
    }

    fun idOf(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray())
        .joinToString("") { "%02x".format(it) }
        .take(ID_HEX_CHARS)

    /**
     * Cuts [text] into pieces of at most [maxBytes] UTF-8 bytes. It steps by whole code points,
     * because a key's label may contain an emoji and half of one cannot be encoded.
     */
    private fun chunk(text: String, maxBytes: Int): List<String> {
        val chunks = mutableListOf<String>()
        val current = StringBuilder()
        var currentBytes = 0
        var offset = 0
        while (offset < text.length) {
            val codePoint = text.codePointAt(offset)
            val piece = String(Character.toChars(codePoint))
            val pieceBytes = piece.toByteArray().size
            if (currentBytes + pieceBytes > maxBytes && currentBytes > 0) {
                chunks += current.toString()
                current.clear()
                currentBytes = 0
            }
            current.append(piece)
            currentBytes += pieceBytes
            offset += piece.length
        }
        if (current.isNotEmpty()) chunks += current.toString()
        return chunks
    }
}

/**
 * Collects scanned QR parts, in any order, until the whole text is present.
 *
 * Holds one set at a time. Everything passed in is untrusted, so sizes are bounded and the joined
 * text is released only when it matches the id its parts carry. Not thread-safe: use it from the
 * main thread, where the scanner delivers its results.
 */
internal class KeyQrAssembler {
    sealed interface Result {
        /** Not one of Vault's parts; the caller decides what the text means. */
        data object NotAPart : Result

        /** Belongs to a set that was already completed, so there is nothing new to report. */
        data object AlreadyCompleted : Result

        data class Progress(val received: Int, val total: Int) : Result
        data class Complete(val text: String) : Result

        /** All parts arrived but do not form the original text. Collection starts over. */
        data object Corrupt : Result
    }

    private var id: String? = null
    private var chunks: Array<String?> = emptyArray()

    // A display keeps cycling after its last part was read. Remembering the finished set stops
    // those repeats from starting it again, which would wipe an error the user is still reading.
    private var completedId: String? = null

    fun add(scanned: String): Result {
        val part = KeyQrParts.parse(scanned) ?: return Result.NotAPart
        if (part.id == completedId) return Result.AlreadyCompleted
        // A new id means the user pointed the camera at another key; parts must never be mixed.
        if (part.id != id || part.total != chunks.size) {
            id = part.id
            chunks = arrayOfNulls(part.total)
        }
        chunks[part.index] = part.chunk

        val received = chunks.count { it != null }
        if (received < chunks.size) return Result.Progress(received, chunks.size)

        val text = chunks.joinToString("")
        id = null
        chunks = emptyArray()
        if (text.length > SshKeyCodec.MAX_SERIALIZED_KEY_CHARS || KeyQrParts.idOf(text) != part.id) {
            return Result.Corrupt
        }
        completedId = part.id
        return Result.Complete(text)
    }
}
