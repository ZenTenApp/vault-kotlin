package app.zenten.vault.ui.onboarding.createvaultkey

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VaultKeyPassphrasePolicyTest {
    private fun evaluate(passphrase: String) = VaultKeyPassphrasePolicy.evaluate(passphrase)

    @Test
    fun accepts_a_passphrase_exactly_at_the_length_floor() {
        assertTrue(VaultKeyPassphrasePolicy.isValid("abcdef1!"))
    }

    @Test
    fun reports_each_broken_rule_independently() {
        assertEquals(VaultKeyPassphraseRequirements(false, true, true), evaluate("abcde1!"))
        assertEquals(VaultKeyPassphraseRequirements(true, false, true), evaluate("abcdefg!"))
        assertEquals(VaultKeyPassphraseRequirements(true, true, false), evaluate("abcdefg1"))
        assertEquals(VaultKeyPassphraseRequirements(false, false, false), evaluate(""))
        assertFalse(VaultKeyPassphrasePolicy.isValid("abcdefg1"))
    }

    @Test
    fun counts_code_points_rather_than_utf16_units() {
        // U+1F600 is one code point but two Chars, so this is 7 code points in 8 Chars.
        val sevenCodePoints = "abcde1\uD83D\uDE00"

        assertEquals(8, sevenCodePoints.length)
        assertFalse(evaluate(sevenCodePoints).hasMinimumLength)
        assertTrue(VaultKeyPassphrasePolicy.isValid("f$sevenCodePoints"))
    }

    @Test
    fun only_ascii_digits_satisfy_the_number_rule() {
        // Arabic-Indic three: neither a number for this rule nor a special character.
        val requirements = evaluate("abcdefg\u0663")

        assertTrue(requirements.hasMinimumLength)
        assertFalse(requirements.hasNumber)
        assertFalse(requirements.hasSpecialCharacter)
    }

    @Test
    fun symbols_and_punctuation_in_any_script_are_special() {
        // Euro sign, Arabic question mark, and an emoji alongside common ASCII symbols.
        listOf("!", "_", "-", "^", "`", "$", "\"", "\u20AC", "\u061F", "\uD83D\uDE00").forEach {
            assertTrue(evaluate(it).hasSpecialCharacter, it)
        }
    }

    @Test
    fun letters_accents_and_invisible_characters_are_not_special() {
        val notSpecial = mapOf(
            "precomposed e-acute" to "\u00E9",
            "e followed by a combining accent" to "e\u0301",
            "Arabic letter" to "\u0634",
            "space" to " ",
            "non-breaking space" to "\u00A0",
            "tab" to "\t",
            "zero-width joiner" to "\u200D",
            "unpaired surrogate" to "\uD83D",
        )

        notSpecial.forEach { (name, text) -> assertFalse(evaluate(text).hasSpecialCharacter, name) }
    }

    @Test
    fun spaces_count_toward_length() {
        assertTrue(VaultKeyPassphrasePolicy.isValid("ab cd 1!"))
        assertFalse(VaultKeyPassphrasePolicy.isValid("my vault 1"))
    }

    @Test
    fun has_no_maximum_length() {
        assertTrue(VaultKeyPassphrasePolicy.isValid("a".repeat(5_000) + "1!"))
    }
}
