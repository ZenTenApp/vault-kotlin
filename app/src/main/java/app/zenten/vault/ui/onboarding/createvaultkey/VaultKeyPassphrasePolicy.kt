package app.zenten.vault.ui.onboarding.createvaultkey

/** The independently displayable results of the VaultKey passphrase rules. */
internal data class VaultKeyPassphraseRequirements(
    val hasMinimumLength: Boolean,
    val hasNumber: Boolean,
    val hasSpecialCharacter: Boolean,
) {
    val allSatisfied: Boolean
        get() = hasMinimumLength && hasNumber && hasSpecialCharacter
}

/**
 * Rules for the passphrase of a created, imported, or recovered VaultKey.
 *
 * These are fixed composition rules, not a strength estimate: a predictable passphrase such as
 * `Password1!` satisfies them. That trade-off is recorded in `docs/technical/security-model.md`.
 */
internal object VaultKeyPassphrasePolicy {
    /** Length floor, counted in Unicode code points (see [evaluate]). */
    const val MINIMUM_LENGTH = 8

    /**
     * Checks every rule. Cheap enough to run on each keystroke.
     *
     * Works on code points rather than `Char`s because Kotlin stores most emoji as two `Char`s
     * (a surrogate pair), which would otherwise count as two characters.
     */
    fun evaluate(passphrase: CharSequence): VaultKeyPassphraseRequirements {
        var length = 0
        var hasNumber = false
        var hasSpecialCharacter = false
        var index = 0
        while (index < passphrase.length) {
            val codePoint = Character.codePointAt(passphrase, index)
            length++
            // ASCII only: digits from other scripts are allowed but do not satisfy this rule.
            if (codePoint in '0'.code..'9'.code) hasNumber = true
            if (isSpecialCharacter(codePoint)) hasSpecialCharacter = true
            index += Character.charCount(codePoint)
        }
        return VaultKeyPassphraseRequirements(
            hasMinimumLength = length >= MINIMUM_LENGTH,
            hasNumber = hasNumber,
            hasSpecialCharacter = hasSpecialCharacter,
        )
    }

    fun isValid(passphrase: CharSequence): Boolean = evaluate(passphrase).allSatisfied

    /**
     * True for punctuation, symbols, and emoji in any script.
     *
     * Written as an exclusion list so that an emoji newer than the device's Unicode tables, which
     * Android reports as `UNASSIGNED`, still counts. Otherwise a passphrase accepted on a new
     * phone could be refused when recovering the same VaultKey on an older one.
     */
    private fun isSpecialCharacter(codePoint: Int): Boolean = when (Character.getType(codePoint).toByte()) {
        Character.UPPERCASE_LETTER,
        Character.LOWERCASE_LETTER,
        Character.TITLECASE_LETTER,
        Character.MODIFIER_LETTER,
        Character.OTHER_LETTER,
        // Numbers in any script, including forms such as "½".
        Character.DECIMAL_DIGIT_NUMBER,
        Character.LETTER_NUMBER,
        Character.OTHER_NUMBER,
        // Accents can be stored separately from their letter, so "é" may arrive as "e" + a mark.
        // Counting the mark would make an ordinary accented letter look special.
        Character.NON_SPACING_MARK,
        Character.COMBINING_SPACING_MARK,
        Character.ENCLOSING_MARK,
        // Whitespace and invisible characters.
        Character.SPACE_SEPARATOR,
        Character.LINE_SEPARATOR,
        Character.PARAGRAPH_SEPARATOR,
        Character.CONTROL,
        Character.FORMAT,
        // Half of a broken surrogate pair, not a real character.
        Character.SURROGATE,
        -> false
        else -> true
    }
}
