package app.zenten.vault.ui.keys

import app.zenten.vault.crypto.SshKeyCodec
import app.zenten.vault.ui.keys.KeyQrAssembler.Result
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KeyQrPartsTest {
    private val text = (1..200).joinToString("\n") { "line $it" }
    private val id = "0123456789abcdef"

    @Test
    fun parts_are_bounded_and_rebuild_the_text_in_any_order() {
        val parts = KeyQrParts.split(text)
        assertTrue(parts.size > 1)
        assertTrue(parts.all { KeyQrParts.parse(it)!!.chunk.toByteArray().size <= KeyQrParts.MAX_CHUNK_BYTES })

        val assembler = KeyQrAssembler()
        val results = parts.reversed().map(assembler::add)
        assertEquals(Result.Progress(1, parts.size), results.first())
        assertEquals(Result.Complete(text), results.last())
    }

    @Test
    fun characters_are_never_cut_in_half() {
        // Four UTF-8 bytes and two chars each, offset by one so boundaries fall inside a character.
        val emoji = "x" + "🔑".repeat(700)
        val parts = KeyQrParts.split(emoji)
        assertTrue(parts.none { Character.isHighSurrogate(it.last()) })

        val assembler = KeyQrAssembler()
        assertEquals(Result.Complete(emoji), parts.map(assembler::add).last())
    }

    @Test
    fun short_text_is_a_single_part() {
        val parts = KeyQrParts.split("short")
        assertEquals(1, parts.size)
        assertEquals(Result.Complete("short"), KeyQrAssembler().add(parts.single()))
    }

    @Test
    fun a_repeated_part_does_not_count_twice() {
        val parts = KeyQrParts.split(text)
        val assembler = KeyQrAssembler()
        assembler.add(parts[0])
        assertEquals(Result.Progress(1, parts.size), assembler.add(parts[0]))
    }

    @Test
    fun parts_of_two_keys_are_never_mixed() {
        val first = KeyQrParts.split(text)
        val second = KeyQrParts.split(text.replace("line", "word"))
        val assembler = KeyQrAssembler()
        first.dropLast(1).forEach(assembler::add)

        // Switching to another key starts over instead of filling the gap in the first one.
        assertEquals(Result.Progress(1, second.size), assembler.add(second.last()))
        assertEquals(Result.Progress(1, first.size), assembler.add(first.last()))
    }

    @Test
    fun parts_repeated_after_completion_are_ignored_but_another_key_is_not() {
        val parts = KeyQrParts.split(text)
        val assembler = KeyQrAssembler()
        parts.forEach(assembler::add)

        assertEquals(Result.AlreadyCompleted, assembler.add(parts[0]))
        assertEquals(Result.Complete("other"), assembler.add(KeyQrParts.split("other").single()))
    }

    @Test
    fun altered_parts_are_reported_and_can_be_scanned_again() {
        val parts = KeyQrParts.split(text)
        val assembler = KeyQrAssembler()
        parts.dropLast(1).forEach(assembler::add)
        assertEquals(Result.Corrupt, assembler.add(parts.last() + "x"))

        assertEquals(Result.Complete(text), parts.map(assembler::add).last())
    }

    @Test
    fun malformed_or_oversized_parts_are_not_parts() {
        listOf(
            "https://example.com",
            "VKQR2:$id:1/2:a",
            "VKQR1:$id:0/2:a",
            "VKQR1:$id:3/2:a",
            "VKQR1:$id:1/0:a",
            "VKQR1:$id:1/${KeyQrParts.MAX_PARTS + 1}:a",
            "VKQR1:$id:1/2:",
            "VKQR1:xyz:1/2:a",
            "VKQR1:$id:1/2:" + "a".repeat(KeyQrParts.MAX_CHUNK_BYTES + 1),
        ).forEach {
            assertNull(KeyQrParts.parse(it), it.take(40))
            assertEquals(Result.NotAPart, KeyQrAssembler().add(it))
        }
        assertNotNull(KeyQrParts.parse("VKQR1:$id:1/2:a"))
    }

    @Test
    fun the_largest_accepted_key_text_still_fits_the_part_limit() {
        val largest = "A".repeat(SshKeyCodec.MAX_SERIALIZED_KEY_CHARS)
        val assembler = KeyQrAssembler()
        assertEquals(Result.Complete(largest), KeyQrParts.split(largest).map(assembler::add).last())
        assertThrows(IllegalArgumentException::class.java) { KeyQrParts.split("A".repeat(20_000)) }
    }
}
