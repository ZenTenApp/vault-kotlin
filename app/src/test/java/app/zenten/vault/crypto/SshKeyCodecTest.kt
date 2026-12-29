package app.zenten.vault.crypto

import com.vitorpamplona.quartz.nip06KeyDerivation.Bip39Mnemonics
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.time.Instant
import java.util.Base64

class SshKeyCodecTest {
    private val json = Json

    @Test
    fun extracts_ed25519_seed_fingerprint_and_mnemonic_from_encrypted_golden_key() {
        val vector = vector(HYBRID)
        val pem = pem("encryptedHybridPem")
        val passphrase = "phase1-test-passphrase".toCharArray()
        val parsed = SshKeyCodec.parse(pem, passphrase)

        assertTrue(parsed.encrypted)
        assertEquals("1766900000000000", parsed.comment)
        assertEquals(value(vector, "seedHex"), parsed.seed.hex())
        assertEquals(value(vector, "sshPublicKeyLine"), SshKeyCodec.publicKeyLine(parsed.publicKey, ""))
        assertEquals(value(vector, "sshFingerprint"), SshKeyCodec.fingerprint(parsed.publicKey))
        assertArrayEquals(parsed.publicKey, SshKeyCodec.publicKeyFromEncryptedPrivateKey(pem))
        assertEquals(value(vector, "mnemonic24"), Seedify.toMnemonic(parsed.seed))
        assertEquals(value(vector, "mnemonic24"), Seedify.fromSshKey(pem, passphrase))
        val nostr = NostrKeyDerivation.fromKeySeed(parsed.seed)
        assertEquals(vector["nostrNip06"]!!.jsonObject["npub"]!!.jsonPrimitive.content, nostr.npub)
    }

    @Test
    fun recovery_root_is_the_ed25519_half_and_never_the_mldsa_half() {
        // Both halves are 32 bytes, so taking the wrong one fails no size check anywhere: it would
        // only show up as recovery words that cannot find any backup.
        val vector = vector(HYBRID)
        val seed = SshKeyCodec.parse(pem("encryptedHybridPem"), "phase1-test-passphrase".toCharArray()).seed

        assertNotEquals(value(vector, "mldsaSeedHex"), seed.hex())
        assertNotEquals(value(vector, "wrongHalfMnemonic24"), Seedify.toMnemonic(seed))
    }

    @Test
    fun derives_the_public_key_published_in_the_ietf_draft() {
        val draft = root()["draftHybridKey"]!!.jsonObject
        val publicKey = SshKeyCodec.publicKeyOf(
            value(draft, "mldsaSeedHex").unhex(),
            value(draft, "ed25519SeedHex").unhex(),
        )

        // The draft publishes the hash as hex; an OpenSSH fingerprint is the same hash in Base64.
        val expected = Base64.getEncoder().withoutPadding().encodeToString(value(draft, "publicKeySha256Hex").unhex())
        assertEquals("SHA256:$expected", SshKeyCodec.fingerprint(publicKey))
    }

    @Test
    fun rejects_other_ssh_key_types_with_a_typed_error() {
        val ed25519 = pem("encryptedEd25519Pem")

        val error = assertThrows(SshKeyCodec.UnsupportedKeyTypeException::class.java) {
            SshKeyCodec.validateAndNormalizeEncryptedPrivateKey(ed25519)
        }
        assertEquals("ssh-ed25519", error.declaredType)
        assertThrows(SshKeyCodec.UnsupportedKeyTypeException::class.java) {
            SshKeyCodec.parse(ed25519, "phase1-test-passphrase".toCharArray())
        }
        assertThrows(SshKeyCodec.UnsupportedKeyTypeException::class.java) {
            SshKeyCodec.publicKeyFromEncryptedPrivateKey(ed25519)
        }

        // The outer header is unencrypted, so a type rewritten only inside must be caught as well.
        val innerType = patchPrivateCiphertextByte(goldenContainer(), INNER_TYPE_PLAINTEXT_OFFSET, 0x01)
        assertThrows(SshKeyCodec.UnsupportedKeyTypeException::class.java) {
            SshKeyCodec.parse(innerType, "phase1-test-passphrase".toCharArray())
        }
    }

    @Test
    fun generated_keys_use_fresh_independent_seeds() {
        val passphrase = "vaultKey-passphrase".toCharArray()
        val keys = List(2) { SshKeyCodec.parse(SshKeyCodec.generateEncrypted(1L, passphrase).privateKeyPem, passphrase) }

        assertFalse(keys[0].seed.contentEquals(keys[1].seed))
        // The ML-DSA half must differ too, not only the Ed25519 tail.
        assertFalse(keys[0].publicKey.copyOf(1312).contentEquals(keys[1].publicKey.copyOf(1312)))
        // Same seed for both algorithms would tie the halves together.
        keys.forEach { key ->
            assertFalse(SshKeyCodec.publicKeyOf(key.seed, key.seed).contentEquals(key.publicKey))
        }
    }

    @Test
    fun rejects_oversized_key_input_before_decoding() {
        val oversized = "A".repeat(SshKeyCodec.MAX_SERIALIZED_KEY_CHARS + 1)

        assertThrows(IllegalArgumentException::class.java) {
            SshKeyCodec.validateAndNormalizeEncryptedPrivateKey(oversized)
        }
    }

    @Test
    fun derives_public_key_and_fingerprint_from_encrypted_key_without_passphrase() {
        val vector = vector(HYBRID)
        val pem = pem("encryptedHybridPem")

        val publicKey = SshKeyCodec.publicKeyFromEncryptedPrivateKey(pem)
        assertEquals(1344, publicKey.size)
        assertEquals(value(vector, "sshPublicKeyLine"), SshKeyCodec.publicKeyLine(publicKey, ""))
        assertEquals(value(vector, "sshFingerprint"), SshKeyCodec.fingerprintFromEncryptedPrivateKey(pem))
        assertTrue(SshKeyCodec.publicKeyLine(publicKey, "a comment").startsWith("ssh-mldsa44-ed25519 "))
        // A blank comment leaves a valid two-field line with no trailing space.
        assertTrue(SshKeyCodec.publicKeyLine(publicKey, "").matches(Regex("ssh-mldsa44-ed25519 \\S+")))

        assertThrows(IllegalArgumentException::class.java) {
            SshKeyCodec.publicKeyFromEncryptedPrivateKey("not an SSH key")
        }
        assertThrows(IllegalArgumentException::class.java) {
            SshKeyCodec.fingerprintFromEncryptedPrivateKey(pem("unencryptedHybridPem"))
        }
    }

    @Test
    fun generates_brave_sync_code_from_vault_key_backup_associated_key_and_daily_word() {
        // The derivation depends only on the 32-byte Ed25519 seed, so this vector predates the hybrid
        // key type and must keep passing unchanged.
        val seed = value(vector("unencrypted-ed25519"), "seedHex").unhex()

        val code = Seedify.toBraveSyncCode(seed, Instant.parse("2026-01-01T00:00:00Z"))
        assertEquals(
            code.split(" ").take(24).joinToString(" "),
            Seedify.toVaultKeyBackupMnemonic(seed),
        )
        assertEquals(
            code.split(" ").take(24),
            Seedify.toVaultKeyBackupWordIndices(seed).map { Bip39Mnemonics.englishWordlist[it - 1] },
        )

        assertEquals(
            "story solid net hybrid cupboard mistake glance juice large harvest very license maid miss acoustic bracket bargain point marriage sister arctic acquire cattle tourist pledge",
            code,
        )
        assertEquals(25, code.split(" ").size)
    }

    @Test
    fun normalizes_pem_raw_base64_and_json_key_input_to_single_line_base64() {
        val pem = pem("encryptedHybridPem")
        val canonical = SshKeyCodec.normalizeToSingleLineBase64(pem)
        assertFalse(canonical.contains('\n'))
        assertEquals(canonical, SshKeyCodec.normalizeToSingleLineBase64(canonical))
        assertEquals(canonical, SshKeyCodec.normalizeToSingleLineBase64("{\"OPENSSH PRIVATE KEY\":\"$canonical\"}"))
        assertEquals(canonical, SshKeyCodec.normalizeToSingleLineBase64("  $canonical\n"))
    }

    @Test
    fun validates_supported_encrypted_key_formats_without_a_passphrase() {
        val pem = pem("encryptedHybridPem")
        val canonical = SshKeyCodec.normalizeToSingleLineBase64(pem)

        assertEquals(canonical, SshKeyCodec.validateAndNormalizeEncryptedPrivateKey(pem))
        assertEquals(canonical, SshKeyCodec.validateAndNormalizeEncryptedPrivateKey(canonical))
        assertEquals(canonical, SshKeyCodec.validateAndNormalizeEncryptedPrivateKey("{\"OPENSSH PRIVATE KEY\":\"$canonical\"}"))
    }

    @Test
    fun ignores_public_metadata_appended_to_a_pem_export() {
        val pem = pem("encryptedHybridPem")
        val canonical = SshKeyCodec.normalizeToSingleLineBase64(pem)
        val selfDescribing = "-----BEGIN OPENSSH PRIVATE KEY-----\n$canonical\n" +
            "-----END OPENSSH PRIVATE KEY-----\nunixTimestamp:1700000000000000\nlabel:VaultKey\ncreatedAt:Wednesday, Nov 15, 2023 2:06 AM"

        assertEquals(canonical, SshKeyCodec.validateAndNormalizeEncryptedPrivateKey(selfDescribing))
        assertEquals(canonical, SshKeyCodec.normalizeToSingleLineBase64(selfDescribing))
    }

    @Test
    fun reads_bcrypt_kdf_rounds_without_a_passphrase() {
        val pem = pem("encryptedHybridPem")

        assertEquals(SshKeyCodec.MIN_BCRYPT_PBKDF_ROUNDS, SshKeyCodec.bcryptKdfRounds(pem))
    }

    @Test
    fun prevalidation_rejects_invalid_and_unencrypted_private_keys() {
        assertThrows(IllegalArgumentException::class.java) {
            SshKeyCodec.validateAndNormalizeEncryptedPrivateKey("not an SSH key")
        }
        assertThrows(IllegalArgumentException::class.java) {
            SshKeyCodec.validateAndNormalizeEncryptedPrivateKey(pem("unencryptedHybridPem"))
        }
    }

    @Test
    fun formats_canonical_key_as_open_ssh_pem_for_export() {
        val pem = pem("encryptedHybridPem")

        assertEquals(
            SshKeyCodec.normalizeToSingleLineBase64(pem),
            SshKeyCodec.normalizeToSingleLineBase64(SshKeyCodec.formatAsPem(SshKeyCodec.normalizeToSingleLineBase64(pem))),
        )
    }

    @Test
    fun decrypts_bcrypt_aes_ctr_key_and_rejects_wrong_passphrase() {
        val pem = pem("encryptedHybridPem")
        // Fixture generated by OpenSSH with aes256-ctr, bcrypt_pbkdf, and the 128-round floor.
        val parsed = SshKeyCodec.parse(pem, "phase1-test-passphrase".toCharArray())

        assertTrue(parsed.encrypted)
        assertEquals(value(vector(HYBRID), "seedHex"), parsed.seed.hex())
        assertThrows(IllegalArgumentException::class.java) { SshKeyCodec.parse(pem, "wrong".toCharArray()) }
        assertThrows(IllegalArgumentException::class.java) { SshKeyCodec.parse(pem, CharArray(0)) }
    }

    @Test
    fun rejects_unencrypted_keys_and_generates_passphrase_encrypted_associated_keys() {
        assertThrows(IllegalArgumentException::class.java) {
            SshKeyCodec.parse(pem("unencryptedHybridPem"), "any-passphrase".toCharArray())
        }

        val createdAt = 1_700_000_000_123_456L
        val passphrase = "vaultKey-passphrase".toCharArray()
        val generated = SshKeyCodec.generateEncrypted(createdAt, passphrase)
        val parsed = SshKeyCodec.parse(generated.privateKeyPem, passphrase)

        assertTrue(parsed.encrypted)
        assertEquals(createdAt.toString(), parsed.comment)
        assertArrayEquals(parsed.publicKey, SshKeyCodec.publicKeyFromEncryptedPrivateKey(generated.privateKeyPem))
        assertEquals(SshKeyCodec.fingerprint(parsed.publicKey), SshKeyCodec.fingerprintFromEncryptedPrivateKey(generated.privateKeyPem))
        assertEquals(SshKeyCodec.DEFAULT_BCRYPT_PBKDF_ROUNDS, SshKeyCodec.bcryptKdfRounds(generated.privateKeyPem))
        assertArrayEquals(parsed.publicKey, SshKeyCodec.parse(generated.privateKeyPem, passphrase).publicKey)
        assertThrows(IllegalArgumentException::class.java) { SshKeyCodec.parse(generated.privateKeyPem, CharArray(0)) }
        assertThrows(IllegalArgumentException::class.java) { SshKeyCodec.parse(generated.privateKeyPem, "wrong".toCharArray()) }
    }

    @Test
    fun generation_accepts_only_rounds_inside_the_supported_band() {
        val passphrase = "vaultKey-passphrase".toCharArray()
        val generated = SshKeyCodec.generateEncrypted(123L, passphrase, rounds = 256)

        assertEquals(256, SshKeyCodec.bcryptKdfRounds(generated.privateKeyPem))
        // Below the floor: a weak container is cheap to attack offline once exported, so neither
        // generation nor parsing may produce or accept one.
        assertThrows(IllegalArgumentException::class.java) {
            SshKeyCodec.generateEncrypted(124L, passphrase, rounds = 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SshKeyCodec.generateEncrypted(125L, passphrase, rounds = 64)
        }
        // Above the ceiling, and a non-power-of-two that only the band check can reject.
        assertThrows(IllegalArgumentException::class.java) {
            SshKeyCodec.generateEncrypted(126L, passphrase, rounds = 16_384)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SshKeyCodec.generateEncrypted(127L, passphrase, rounds = 200)
        }
    }

    @Test
    fun offers_a_contiguous_power_of_two_band_for_generation() {
        val offered = SshKeyCodec.SUPPORTED_BCRYPT_PBKDF_ROUNDS

        assertEquals(SshKeyCodec.MIN_BCRYPT_PBKDF_ROUNDS, offered.first())
        assertEquals(SshKeyCodec.MAX_BCRYPT_PBKDF_ROUNDS, offered.last())
        assertEquals(listOf(128, 256, 512, 1024, 2048, 4096, 8192), offered)
        // No 1-round key can be created or selected: the weakest offered value must already be
        // expensive enough to slow an offline attack on an exported key.
        assertFalse(offered.contains(1))
        assertTrue(offered.all { it == 1 shl Integer.numberOfTrailingZeros(it) })
        // The default must stay selectable, or the Settings dropdown could not show its value.
        assertTrue(offered.contains(SshKeyCodec.DEFAULT_BCRYPT_PBKDF_ROUNDS))
    }

    @Test
    fun parsing_accepts_any_declared_factor_inside_the_accepted_band() {
        // Parsing is a range check, not a menu lookup: a foreign key may declare a value between
        // the powers of two without being rejected.
        val rounds = 200
        val pem = Base64.getEncoder().encodeToString(goldenContainer().withRounds(rounds))

        assertEquals(rounds, SshKeyCodec.bcryptKdfRounds(pem))
        // The declared factor is now wrong for the ciphertext, so decryption fails on the check
        // integers — but that failure is proof the parser ran the KDF instead of rejecting it.
        assertThrows(IllegalArgumentException::class.java) {
            SshKeyCodec.parse(pem, "phase1-test-passphrase".toCharArray())
        }
    }

    @Test
    fun reports_the_declared_work_factor_when_a_container_is_out_of_band() {
        val container = Base64.getEncoder().encodeToString(goldenContainer().withRounds(16))

        // Paste screens distinguish this from a malformed key, so the exception must be typed and
        // carry the declared count; the count is public header metadata.
        val error = assertThrows(SshKeyCodec.UnsupportedKdfRoundsException::class.java) {
            SshKeyCodec.validateAndNormalizeEncryptedPrivateKey(container)
        }

        assertEquals(16L, error.declaredRounds)
        assertTrue(error.message!!.contains("16"))
    }

    @Test
    fun rejects_a_container_declaring_a_work_factor_outside_the_accepted_band() {
        val bytes = goldenContainer()

        // The work factor sits in a four-byte big-endian field inside the plaintext KDF options,
        // so it can be rewritten without touching any encrypted bytes or the passphrase.
        fun containerWithRounds(rounds: Int): String = Base64.getEncoder().encodeToString(bytes.withRounds(rounds))

        // Metadata-only paths must reject it, so an out-of-band key never even reaches the
        // passphrase step. 2_147_483_647 is the value the audit reproduced as accepted.
        (listOf(
            Int.MAX_VALUE,
            SshKeyCodec.MAX_BCRYPT_PBKDF_ROUNDS + 1,
            1,
            SshKeyCodec.MIN_BCRYPT_PBKDF_ROUNDS - 1,
            0,
        )).forEach { rounds ->
            assertThrows(IllegalArgumentException::class.java) {
                SshKeyCodec.validateAndNormalizeEncryptedPrivateKey(containerWithRounds(rounds))
            }
            assertThrows(IllegalArgumentException::class.java) {
                SshKeyCodec.bcryptKdfRounds(containerWithRounds(rounds))
            }
            // The full parse must fail just as fast, before running bcrypt at all.
            assertThrows(IllegalArgumentException::class.java) {
                SshKeyCodec.parse(containerWithRounds(rounds), "phase1-test-passphrase".toCharArray())
            }
            // Public-key metadata does not need the KDF, but it is read through the same
            // container reader, so Key Details cannot report an out-of-band key either.
            assertThrows(IllegalArgumentException::class.java) {
                SshKeyCodec.publicKeyFromEncryptedPrivateKey(containerWithRounds(rounds))
            }
        }
        // Positive controls: both ends of the band are still accepted, so the test fails for the
        // right reason rather than because the tampering broke the container.
        listOf(SshKeyCodec.MIN_BCRYPT_PBKDF_ROUNDS, SshKeyCodec.MAX_BCRYPT_PBKDF_ROUNDS).forEach { rounds ->
            assertEquals(rounds, SshKeyCodec.bcryptKdfRounds(containerWithRounds(rounds)))
        }
    }

    @Test
    fun app_owned_nostr_adapters_match_golden_and_self_encrypt() {
        val vector = vector("unencrypted-ed25519")
        val keys = NostrKeyDerivation.derive(value(vector, "mnemonic24"))
        val expected = vector["nostrNip06"]!!.jsonObject
        assertEquals(expected["privkey"]!!.jsonPrimitive.content, keys.privateKey.hex())
        assertEquals(expected["pubkey"]!!.jsonPrimitive.content, keys.publicKey.hex())
        assertEquals(expected["npub"]!!.jsonPrimitive.content, keys.npub)
        assertEquals(expected["nsec"]!!.jsonPrimitive.content, keys.nsec)

        val encrypted = Nip44.encryptSelf("backup", keys.privateKey, keys.publicKey)
        assertEquals("backup", Nip44.decryptSelf(encrypted, keys.privateKey, keys.publicKey))
    }

    @Test
    fun rejects_an_openssh_key_whose_seeds_do_not_match_its_public_key() {
        // Corrupting one seed byte leaves every structural check intact: the check integers, the
        // two public-key copies, the private-field layout and the padding all still agree. Only
        // re-deriving the public key from the seeds detects that the SSH identity (public key) and
        // the recovery identity (seed -> mnemonic) have diverged. Each half is checked on its own,
        // because verifying only one would accept a key that fails at login or at recovery.
        listOf(MLDSA_SEED_PLAINTEXT_OFFSET, ED25519_SEED_PLAINTEXT_OFFSET).forEach { offset ->
            val corrupted = patchPrivateCiphertextByte(goldenContainer(), offset, 0x01)

            val error = assertThrows(IllegalArgumentException::class.java) {
                SshKeyCodec.parse(corrupted, "phase1-test-passphrase".toCharArray())
            }
            assertEquals("OpenSSH private key does not match its public key", error.message)
        }
    }

    @Test
    fun rejects_swapped_seed_halves() {
        val vector = vector(HYBRID)
        val mldsa = value(vector, "mldsaSeedHex").unhex()
        val ed25519 = value(vector, "seedHex").unhex()
        // XOR both halves with (ML-DSA seed xor Ed25519 seed), which exchanges them in place.
        var container = goldenContainer()
        repeat(32) { i ->
            val difference = mldsa[i].toInt() xor ed25519[i].toInt()
            listOf(MLDSA_SEED_PLAINTEXT_OFFSET, ED25519_SEED_PLAINTEXT_OFFSET).forEach { offset ->
                container = Base64.getDecoder().decode(patchPrivateCiphertextByte(container, offset + i, difference))
            }
        }

        val error = assertThrows(IllegalArgumentException::class.java) {
            SshKeyCodec.parse(Base64.getEncoder().encodeToString(container), "phase1-test-passphrase".toCharArray())
        }
        assertEquals("OpenSSH private key does not match its public key", error.message)
    }

    @Test
    fun rejects_mutated_check_integers_and_padding() {
        val container = goldenContainer()

        // The two check integers must be equal; the second one starts at plaintext offset 4.
        assertThrows(IllegalArgumentException::class.java) {
            SshKeyCodec.parse(patchPrivateCiphertextByte(container, CHECK_INTEGER_2_OFFSET, 0x01), "phase1-test-passphrase".toCharArray())
        }

        // The last plaintext byte is the final padding byte, which must equal the padding index.
        // Flipping its high bit always breaks that equality because indices never exceed 16.
        val badPadding = container.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0x80).toByte() }
        assertThrows(IllegalArgumentException::class.java) {
            SshKeyCodec.parse(Base64.getEncoder().encodeToString(badPadding), "phase1-test-passphrase".toCharArray())
        }
    }

    @Test
    fun rejects_a_private_section_that_is_not_a_whole_number_of_aes_blocks() {
        // A truncated or spliced container must be rejected on sight rather than decrypted into
        // shifted garbage. Appending bytes and widening the stored length keeps the container
        // self-consistent apart from the block alignment.
        val misaligned = appendPrivateCiphertextBytes(goldenContainer(), extra = 5)

        assertThrows(IllegalArgumentException::class.java) {
            SshKeyCodec.parse(misaligned, "phase1-test-passphrase".toCharArray())
        }
    }

    // --- helpers for building hostile variants of the golden key -----------------------------

    private fun goldenContainer() =
        Base64.getDecoder().decode(SshKeyCodec.normalizeToSingleLineBase64(pem("encryptedHybridPem")))

    /**
     * Returns a copy of this container that declares a different bcrypt work factor.
     *
     * Only the four plaintext bytes of the KDF options change, so the result stays a structurally
     * valid container whose declared cost no longer matches its ciphertext.
     */
    private fun ByteArray.withRounds(rounds: Int): ByteArray =
        copyOf().also { ByteBuffer.wrap(it).putInt(roundsFieldOffset(it), rounds) }

    /** Offsets of the encrypted private section's length prefix and payload inside the container. */
    private fun privateSectionOffsets(container: ByteArray): Pair<Int, Int> {
        var offset = MAGIC.size
        repeat(3) { offset += 4 + readUInt(container, offset) } // cipher name, KDF name, KDF options
        offset += 4 // key count
        offset += 4 + readUInt(container, offset) // outer public-key blob
        return offset to (offset + 4)
    }

    /**
     * XOR-flips one byte of the *decrypted* private blob. AES-CTR is a stream cipher, so flipping a
     * ciphertext byte flips exactly the plaintext byte at the same offset — no re-encryption needed.
     */
    private fun patchPrivateCiphertextByte(container: ByteArray, plaintextOffset: Int, xorByte: Int): String {
        val (_, privateStart) = privateSectionOffsets(container)
        val mutated = container.copyOf()
        val index = privateStart + plaintextOffset
        mutated[index] = (mutated[index].toInt() xor xorByte).toByte()
        return Base64.getEncoder().encodeToString(mutated)
    }

    private fun appendPrivateCiphertextBytes(container: ByteArray, extra: Int): String {
        val (lengthPrefix, privateStart) = privateSectionOffsets(container)
        val widened = ByteArray(4).also { ByteBuffer.wrap(it).putInt(readUInt(container, lengthPrefix) + extra) }
        return Base64.getEncoder().encodeToString(
            container.copyOfRange(0, lengthPrefix) + widened + container.copyOfRange(privateStart, container.size) + ByteArray(extra),
        )
    }

    private fun readUInt(bytes: ByteArray, at: Int): Int = ByteBuffer.wrap(bytes, at, 4).int

    /**
     * Offset of the bcrypt work-factor field inside the container. The KDF options are
     * `[salt length][salt][rounds]`, and the options block follows the magic, cipher name, and KDF
     * name. Walking the lengths keeps this correct if the fixture's salt size ever changes.
     */
    private fun roundsFieldOffset(container: ByteArray): Int {
        var offset = MAGIC.size
        repeat(2) { offset += 4 + readUInt(container, offset) } // cipher name, KDF name
        val optionsStart = offset + 4
        return optionsStart + 4 + readUInt(container, optionsStart) // skip the salt string
    }

    private fun pem(name: String) = value(root()["keys"]!!.jsonObject, name)
    private fun root() = json.parseToJsonElement(load("/golden/crypto-vectors.json")).jsonObject
    private fun vector(label: String) = root()["vectors"]!!.jsonArray.map { it.jsonObject }.first { value(it, "label") == label }
    private fun value(object_: kotlinx.serialization.json.JsonObject, name: String) = object_[name]!!.jsonPrimitive.content
    private fun load(path: String) = requireNotNull(javaClass.getResourceAsStream(path)).bufferedReader().use { it.readText() }
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
    private fun String.unhex() = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private companion object {
        const val HYBRID = "ssh-mldsa44-ed25519"

        /** First byte of the key type inside the decrypted blob: after two check integers and a length. */
        const val INNER_TYPE_PLAINTEXT_OFFSET = 4 + 4 + 4

        /**
         * Offsets of the two 32-byte seeds inside the decrypted private blob. The blob is laid out as
         * [check1][check2][algorithm string][public key string][private field string][comment][padding],
         * and the private field is the ML-DSA seed followed by the Ed25519 seed.
         */
        const val MLDSA_SEED_PLAINTEXT_OFFSET = 4 + 4 + (4 + 19) + (4 + 1344) + 4
        const val ED25519_SEED_PLAINTEXT_OFFSET = MLDSA_SEED_PLAINTEXT_OFFSET + 32

        /** The second of the two duplicated check integers must equal the first. */
        const val CHECK_INTEGER_2_OFFSET = 4

        /** OpenSSH-v1 magic prefix that precedes the container fields. */
        val MAGIC = "openssh-key-v1\u0000".toByteArray(Charsets.US_ASCII)
    }
}
