package app.zenten.vault.crypto

import org.apache.sshd.common.config.keys.loader.openssh.kdf.BCrypt
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.pqc.crypto.mldsa.MLDSAKeyGenerationParameters
import org.bouncycastle.pqc.crypto.mldsa.MLDSAKeyPairGenerator
import org.bouncycastle.pqc.crypto.mldsa.MLDSAParameters
import org.bouncycastle.pqc.crypto.mldsa.MLDSAPublicKeyParameters
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * OpenSSH-v1 codec for the post-quantum hybrid key type `ssh-mldsa44-ed25519`.
 *
 * A hybrid key is two independent key pairs, ML-DSA-44 and Ed25519, stored side by side (IETF
 * draft-ietf-sshm-composite-sigs). The codec exposes the Ed25519 seed, which JCA key APIs hide,
 * because Vault derives the recovery words and backup identities from it.
 */
object SshKeyCodec {
    private val magic = "openssh-key-v1\u0000".toByteArray(StandardCharsets.US_ASCII)

    /** The only SSH key type Vault generates or accepts. */
    const val KEY_TYPE = "ssh-mldsa44-ed25519"
    private const val MLDSA44_PUBLIC_KEY_BYTES = 1312
    private const val ED25519_PUBLIC_KEY_BYTES = 32

    /** Both algorithms expand their private key from a seed of this size. */
    private const val SEED_BYTES = 32

    /** ML-DSA-44 public key followed by the Ed25519 public key. */
    private const val PUBLIC_KEY_BYTES = MLDSA44_PUBLIC_KEY_BYTES + ED25519_PUBLIC_KEY_BYTES
    private const val Aes256Ctr = "aes256-ctr"
    private const val Bcrypt = "bcrypt"

    /** AES block size in bytes; the CTR-mode private section is always a whole number of blocks. */
    private const val AES_BLOCK_BYTES = 16

    /**
     * Lowest work factor Vault accepts anywhere: generation, the Settings menu, and parsing.
     *
     * Each bcrypt_pbkdf round costs a full Blowfish key schedule — roughly 8 ms of deliberate work
     * on a desktop CPU — so 256 rounds is about two seconds, and anything below it would leave a
     * container that leaves the device (Notes export, clipboard, sibling-app KeyHive reads) cheap
     * to attack offline.
     *
     * Parsing used to accept weaker foreign keys for `ssh-keygen` compatibility (its default is
     * 16 rounds). That carve-out is gone because Vault is still pre-release and holds no older
     * keys: every container it can encounter was either generated inside this band or must be
     * rejected at intake, before it is stored, unlocked, or re-exported.
     */
    const val MIN_BCRYPT_PBKDF_ROUNDS = 256

    /**
     * Highest work factor accepted anywhere, for the same three paths.
     *
     * It is also a hostile-input bound: the declared value is attacker-controlled metadata, and
     * bcrypt_pbkdf cost grows linearly with it, so a container claiming
     * `rounds = 2_147_483_647` would otherwise pass metadata validation and then block every
     * unlock and recovery attempt inside the KDF. Both ends are checked while only metadata has
     * been read, so bcrypt never runs for an out-of-band container.
     */
    const val MAX_BCRYPT_PBKDF_ROUNDS = 8192

    /**
     * Work factors Vault offers for *newly generated* keys, as powers of two inside the accepted
     * band. Kept as a list because the Settings dropdown renders it directly. Parsing is more
     * permissive inside the same band: a container may declare any count in
     * [MIN_BCRYPT_PBKDF_ROUNDS]..[MAX_BCRYPT_PBKDF_ROUNDS], not only these values.
     */
    val SUPPORTED_BCRYPT_PBKDF_ROUNDS: List<Int> =
        generateSequence(MIN_BCRYPT_PBKDF_ROUNDS) { previous -> (previous * 2).takeIf { it <= MAX_BCRYPT_PBKDF_ROUNDS } }
            .toList()

    /** Work factor used when the user has not chosen one. Tied to the floor so it stays selectable. */
    const val DEFAULT_BCRYPT_PBKDF_ROUNDS = MIN_BCRYPT_PBKDF_ROUNDS

    /**
     * Upper bound on accepted serialized-key text. A real encrypted OpenSSH key and the
     * self-describing export that wraps it span only a few kilobytes, so rejecting oversized
     * input keeps clipboard- or file-sourced strings from driving unbounded regex/Base64 work
     * (and the stack/heat it causes) before the format is even checked.
     */
    const val MAX_SERIALIZED_KEY_CHARS = 16 * 1024

    /**
     * Signals a container whose declared bcrypt work factor is outside the accepted band.
     *
     * Kept as its own [IllegalArgumentException] so screens can explain the actual problem
     * instead of falling back to "not a supported key", which reads as a malformed paste. The
     * declared count is non-secret header metadata and is safe to show.
     */
    class UnsupportedKdfRoundsException(val declaredRounds: Long) : IllegalArgumentException(
        "OpenSSH key uses $declaredRounds bcrypt KDF rounds; Vault accepts keys with " +
            "$MIN_BCRYPT_PBKDF_ROUNDS to $MAX_BCRYPT_PBKDF_ROUNDS rounds",
    )

    /**
     * Signals an SSH key of a type other than [KEY_TYPE], such as `ssh-ed25519`.
     *
     * Screens show it as the general "not a supported key" error. It is its own type so callers and
     * tests can tell a well-formed key of another type from malformed input. The declared name is untrusted header text, so it is not in the message.
     */
    class UnsupportedKeyTypeException(val declaredType: String) :
        IllegalArgumentException("Only $KEY_TYPE keys are supported")

    /**
     * A decrypted key.
     *
     * @property seed the **Ed25519** seed, the root of the recovery words and backup identities.
     *   The ML-DSA seed is deliberately not exposed: it is used only for the SSH key itself, and
     *   deriving anything from it would produce recovery words that match no backup.
     * @property publicKey the ML-DSA-44 public key followed by the Ed25519 public key.
     */
    data class ParsedKey(
        val seed: ByteArray,
        val publicKey: ByteArray,
        val comment: String,
        val encrypted: Boolean,
    )

    data class GeneratedKey(
        val privateKeyPem: String,
        val createdAt: Long,
    )

    private data class EncryptedContainer(
        val bytes: ByteArray,
        val publicKey: ByteArray,
        val encryptedPrivate: ByteArray,
        val salt: ByteArray,
        val rounds: Int,
    )

    /** Parses only passphrase-protected OpenSSH-v1 [KEY_TYPE] private keys. */
    fun parse(privateKeyPem: String, passphrase: CharArray): ParsedKey {
        val container = readEncryptedContainer(privateKeyPem)
        val privateBlob = cryptBcrypt(Cipher.DECRYPT_MODE, container.encryptedPrivate, container.salt, container.rounds, passphrase)
        return try {
            parsePrivateBlob(privateBlob, container.publicKey, encrypted = true)
        } finally {
            // The blob holds both seeds in the clear; the caller gets its own copy of the one it needs.
            privateBlob.fill(0)
        }
    }

    /** Converts PEM, raw base64, or {"OPENSSH PRIVATE KEY":"..."} input to canonical single-line base64. */
    fun normalizeToSingleLineBase64(input: String): String = Base64.getEncoder().encodeToString(decodePem(input))

    /** Validates the encrypted OpenSSH-v1 [KEY_TYPE] container without requiring its passphrase. */
    fun validateAndNormalizeEncryptedPrivateKey(input: String): String {
        val container = readEncryptedContainer(input)
        return Base64.getEncoder().encodeToString(container.bytes)
    }

    /** Reads the bcrypt work factor stored in the unencrypted OpenSSH container metadata. */
    fun bcryptKdfRounds(input: String): Int = readEncryptedContainer(input).rounds

    /** Formats a stored canonical key for OpenSSH-compatible export. */
    fun formatAsPem(input: String): String = pemEncode(decodePem(input))

    /**
     * Formats the authorized-keys line for a public key.
     *
     * A blank comment omits the trailing comment field entirely instead of leaving a trailing
     * space, so a copied line stays a valid two-field entry.
     */
    fun publicKeyLine(publicKey: ByteArray, comment: String): String {
        val keyLine = "$KEY_TYPE ${Base64.getEncoder().encodeToString(publicKeyBlob(publicKey))}"
        return if (comment.isBlank()) keyLine else "$keyLine $comment"
    }

    /** Fingerprint the SSH public-key wire blob, as ssh-keygen -E sha256 does. */
    fun fingerprint(publicKey: ByteArray): String =
        "SHA256:" + Base64.getEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(publicKeyBlob(publicKey)))

    /** SSH wire encoding of a public key: the type name, then the combined raw public key. */
    private fun publicKeyBlob(publicKey: ByteArray): ByteArray {
        require(publicKey.size == PUBLIC_KEY_BYTES) { "$KEY_TYPE public key must be $PUBLIC_KEY_BYTES bytes" }
        return sshString(KEY_TYPE.toByteArray(StandardCharsets.US_ASCII)) + sshString(publicKey)
    }

    /** Extracts the combined public key from an encrypted OpenSSH-v1 key's unencrypted header. */
    fun publicKeyFromEncryptedPrivateKey(input: String): ByteArray =
        readEncryptedContainer(input).publicKey

    /** Fingerprints an encrypted private key without requiring its passphrase. */
    fun fingerprintFromEncryptedPrivateKey(input: String): String =
        fingerprint(publicKeyFromEncryptedPrivateKey(input))

    /** Generates an OpenSSH-v1 [KEY_TYPE] key encrypted with aes256-ctr and bcrypt_pbkdf. */
    fun generateEncrypted(
        createdAt: Long,
        passphrase: CharArray,
        rounds: Int = DEFAULT_BCRYPT_PBKDF_ROUNDS,
        random: SecureRandom = SecureRandom(),
    ): GeneratedKey {
        require(passphrase.isNotEmpty()) { "A passphrase is required to encrypt an SSH key" }
        // Generation writes the same band the parser accepts, so a key this app creates can never
        // be one it would later refuse to open.
        require(rounds in SUPPORTED_BCRYPT_PBKDF_ROUNDS) {
            "bcrypt KDF round count must be between $MIN_BCRYPT_PBKDF_ROUNDS and $MAX_BCRYPT_PBKDF_ROUNDS: $rounds"
        }
        // Two fresh, independent seeds. The specification forbids reusing a component key, so a
        // hybrid must never be built around an existing Ed25519 seed.
        val mldsaSeed = ByteArray(SEED_BYTES).also(random::nextBytes)
        val ed25519Seed = ByteArray(SEED_BYTES).also(random::nextBytes)
        val salt = ByteArray(16).also(random::nextBytes)
        val comment = createdAt.toString()
        val publicBlob: ByteArray
        val encryptedPrivate: ByteArray
        try {
            publicBlob = publicKeyBlob(publicKeyOf(mldsaSeed, ed25519Seed))
            val check = ByteArray(4).also(random::nextBytes)
            val privateSection = paddedPrivateSection(check, publicBlob, mldsaSeed, ed25519Seed, comment)
            try {
                encryptedPrivate = encryptBcrypt(privateSection, salt, rounds, passphrase)
            } finally {
                // Like the blob in [parse], this holds both seeds in the clear.
                privateSection.fill(0)
            }
        } finally {
            mldsaSeed.fill(0)
            ed25519Seed.fill(0)
        }
        val options = sshString(salt) + uint(rounds)
        val containerFields = OpenSshEncryption(
            Aes256Ctr.toByteArray(),
            Bcrypt.toByteArray(),
            options,
            encryptedPrivate,
        )
        val container = magic + sshString(containerFields.cipherName) + sshString(containerFields.kdfName) + sshString(containerFields.kdfOptions) +
            uint(1) + sshString(publicBlob) + sshString(containerFields.privateSection)
        return GeneratedKey(pemEncode(container), createdAt)
    }

    private data class OpenSshEncryption(
        val cipherName: ByteArray,
        val kdfName: ByteArray,
        val kdfOptions: ByteArray,
        val privateSection: ByteArray,
    )

    private fun encryptBcrypt(plaintext: ByteArray, salt: ByteArray, rounds: Int, passphrase: CharArray): ByteArray =
        cryptBcrypt(Cipher.ENCRYPT_MODE, plaintext, salt, rounds, passphrase)

    private fun cryptBcrypt(mode: Int, input: ByteArray, salt: ByteArray, rounds: Int, passphrase: CharArray): ByteArray {
        val derived = ByteArray(48)
        BCrypt().pbkdf(String(passphrase).toByteArray(StandardCharsets.UTF_8), salt, rounds, derived)
        try {
            val cipher = Cipher.getInstance("AES/CTR/NoPadding")
            cipher.init(mode, SecretKeySpec(derived.copyOfRange(0, 32), "AES"), IvParameterSpec(derived.copyOfRange(32, 48)))
            return cipher.doFinal(input)
        } finally {
            derived.fill(0)
        }
    }

    private fun parsePrivateBlob(blob: ByteArray, outerPublic: ByteArray, encrypted: Boolean): ParsedKey {
        val reader = SshReader(blob)
        val check1 = reader.uInt()
        require(check1 == reader.uInt()) { "Incorrect passphrase or corrupt OpenSSH key" }
        requireSupportedType(reader.stringAscii())
        val public = reader.bytes()
        require(public.size == PUBLIC_KEY_BYTES && public.contentEquals(outerPublic)) { "OpenSSH public-key mismatch" }
        val seeds = reader.bytes()
        require(seeds.size == 2 * SEED_BYTES) { "Invalid $KEY_TYPE private key" }
        val comment = reader.stringUtf8()
        verifyPadding(reader.remaining())
        // The private field is `ML-DSA seed || Ed25519 seed`. An ssh-ed25519 private field is also
        // 64 bytes but starts with the Ed25519 seed, so the order here must not be "simplified":
        // returning the first half would silently produce the wrong recovery words.
        val mldsaSeed = seeds.copyOfRange(0, SEED_BYTES)
        val ed25519Seed = seeds.copyOfRange(SEED_BYTES, seeds.size)
        // The seeds and the public key are two views of one identity: the SSH key shown/exported to
        // the user comes from the public field, while the recovery words come from the Ed25519 seed.
        // AES-CTR authenticates nothing, so every check above can pass on a corrupt or crafted blob
        // whose seeds belong to a different key. Re-derive both public keys from the seeds and
        // require the identities to agree, otherwise the user could receive a key no server accepts
        // or recover under an identity they never had.
        try {
            require(publicKeyOf(mldsaSeed, ed25519Seed).contentEquals(public)) {
                "OpenSSH private key does not match its public key"
            }
        } finally {
            mldsaSeed.fill(0)
            seeds.fill(0)
        }
        return ParsedKey(ed25519Seed, public, comment, encrypted)
    }

    private fun requireSupportedType(declaredType: String) {
        if (declaredType != KEY_TYPE) throw UnsupportedKeyTypeException(declaredType)
    }

    /**
     * Derives the combined public key that belongs to the two seeds.
     *
     * Generation and parsing share this function, so a key Vault creates always passes the check
     * Vault applies when reading it. Internal so tests can run published key vectors through it.
     */
    internal fun publicKeyOf(mldsaSeed: ByteArray, ed25519Seed: ByteArray): ByteArray {
        require(mldsaSeed.size == SEED_BYTES && ed25519Seed.size == SEED_BYTES) { "Seeds must be $SEED_BYTES bytes" }
        // Bouncy Castle 1.79 has no public "ML-DSA key from seed" constructor, but its generator
        // takes the seed as one 32-byte read from its random source, so the seed is supplied there.
        val generator = MLDSAKeyPairGenerator().apply {
            init(MLDSAKeyGenerationParameters(SingleSeedRandom(mldsaSeed), MLDSAParameters.ml_dsa_44))
        }
        val mldsaPublic = (generator.generateKeyPair().public as MLDSAPublicKeyParameters).encoded
        return mldsaPublic + Ed25519PrivateKeyParameters(ed25519Seed, 0).generatePublicKey().encoded
    }

    /**
     * Hands [seed] to a key generator as its only "random" read.
     *
     * Fails on any other request, so a library update that reads randomness differently breaks
     * loudly instead of deriving a different key from the same seed.
     */
    private class SingleSeedRandom(private val seed: ByteArray) : SecureRandom() {
        private var used = false

        override fun nextBytes(bytes: ByteArray) {
            check(!used && bytes.size == seed.size) { "Unexpected randomness request during ML-DSA key derivation" }
            used = true
            seed.copyInto(bytes)
        }
    }

    private fun readPublicBlob(blob: ByteArray): ByteArray {
        val reader = SshReader(blob)
        requireSupportedType(reader.stringAscii())
        val public = reader.bytes()
        require(public.size == PUBLIC_KEY_BYTES && reader.atEnd()) { "Invalid $KEY_TYPE public key" }
        return public
    }

    private fun readEncryptedContainer(input: String): EncryptedContainer {
        val bytes = decodePem(input)
        require(bytes.take(magic.size).toByteArray().contentEquals(magic)) { "Not an OpenSSH v1 private key" }
        val reader = SshReader(bytes, magic.size)
        val cipherName = reader.stringAscii()
        val kdfName = reader.stringAscii()
        val kdfOptions = reader.bytes()
        require(reader.uInt() == 1L) { "Only one OpenSSH key is supported" }
        val publicKey = readPublicBlob(reader.bytes())
        val encryptedPrivate = reader.bytes()
        require(encryptedPrivate.isNotEmpty() && reader.atEnd()) { "Invalid OpenSSH private-key container" }
        // AES-CTR cannot be fed a partial block, and a truncated or spliced container would
        // otherwise decrypt to shifted garbage instead of being rejected outright.
        require(encryptedPrivate.size % AES_BLOCK_BYTES == 0) { "Invalid OpenSSH private-key length" }
        require(cipherName == Aes256Ctr) { "Unencrypted OpenSSH private keys are not supported" }
        require(kdfName == Bcrypt) { "Unsupported OpenSSH KDF: $kdfName" }
        val optionsReader = SshReader(kdfOptions)
        val salt = optionsReader.bytes()
        // Read the work factor as an unsigned 32-bit value before narrowing it. This field is
        // attacker-controlled: a crafted container can declare any value, and bcrypt_pbkdf cost
        // grows linearly with it, so an unchecked value turns one pasted key into a hang that
        // repeats on every unlock and recovery attempt. Reject it here, while only metadata has
        // been read, rather than after the KDF has already been asked to run.
        val declaredRounds = optionsReader.uInt()
        require(salt.isNotEmpty() && optionsReader.atEnd()) { "Invalid bcrypt KDF options" }
        // Every intake path — paste, recovery, restore, and the subsequent unlock and export —
        // runs through this reader, so one range check here is what keeps an out-of-band key from
        // ever being stored or used. The lower bound is a strength policy: below it a container is
        // cheap to attack offline. The upper bound is both a policy ceiling and a denial-of-service
        // control, since the declared value is trusted before any passphrase is checked.
        // Thrown rather than returned as a plain message because the paste screens distinguish
        // "weak or excessive work factor" from "not a supported key" when explaining the refusal.
        if (declaredRounds !in MIN_BCRYPT_PBKDF_ROUNDS.toLong()..MAX_BCRYPT_PBKDF_ROUNDS.toLong()) {
            throw UnsupportedKdfRoundsException(declaredRounds)
        }
        return EncryptedContainer(bytes, publicKey, encryptedPrivate, salt, declaredRounds.toInt())
    }

    private fun verifyPadding(padding: ByteArray) {
        padding.forEachIndexed { index, byte -> require(byte.toInt() and 0xff == index + 1) { "Invalid OpenSSH private-key padding" } }
    }

    /**
     * Serializes the private section that gets encrypted, including its 1, 2, 3… padding.
     *
     * Everything is written straight into one array of the final size. Joining arrays with `+`
     * would leave a copy of the seeds in memory at every step, and the caller could not wipe them.
     */
    private fun paddedPrivateSection(
        check: ByteArray,
        publicBlob: ByteArray,
        mldsaSeed: ByteArray,
        ed25519Seed: ByteArray,
        comment: String,
    ): ByteArray {
        val commentField = sshString(comment.toByteArray(StandardCharsets.UTF_8))
        val size = 2 * check.size + publicBlob.size + Int.SIZE_BYTES + 2 * SEED_BYTES + commentField.size
        val paddingSize = AES_BLOCK_BYTES - size % AES_BLOCK_BYTES
        val buffer = ByteBuffer.allocate(size + paddingSize)
        // The check value is stored twice so a reader can detect a wrong passphrase.
        buffer.put(check).put(check).put(publicBlob)
        buffer.putInt(2 * SEED_BYTES).put(mldsaSeed).put(ed25519Seed)
        buffer.put(commentField)
        repeat(paddingSize) { buffer.put((it + 1).toByte()) }
        return buffer.array()
    }

    private fun decodePem(input: String): ByteArray {
        require(input.length <= MAX_SERIALIZED_KEY_CHARS) { "OpenSSH key input exceeds the supported size" }
        val trimmed = input.trim()
        val jsonValue = if (trimmed.startsWith("{")) {
            Regex("\\\"OPENSSH PRIVATE KEY\\\"\\s*:\\s*\\\"([^\\\"]+)\\\"").find(trimmed)?.groupValues?.get(1)
                ?: throw IllegalArgumentException("Invalid OpenSSH key JSON")
        } else trimmed
        // Self-describing exports wrap a one-line Base64 body in OpenSSH PEM markers and then
        // append public metadata (npub, creation ID, display name, date) on later lines. When the
        // markers are present, take only the text between them so that metadata is ignored on paste.
        val markerBody = Regex(
            "-----BEGIN OPENSSH PRIVATE KEY-----([\\s\\S]*?)-----END OPENSSH PRIVATE KEY-----",
        ).find(jsonValue)?.groupValues?.get(1) ?: jsonValue
        val body = markerBody.lineSequence().filterNot { it.startsWith("-----") }.joinToString("").trim()
        require(body.isNotEmpty()) { "Empty OpenSSH private key" }
        return try { Base64.getDecoder().decode(body) } catch (e: IllegalArgumentException) { throw IllegalArgumentException("Invalid OpenSSH PEM encoding", e) }
    }

    private fun pemEncode(bytes: ByteArray): String {
        val body = Base64.getMimeEncoder(70, "\n".toByteArray()).encodeToString(bytes)
        return "-----BEGIN OPENSSH PRIVATE KEY-----\n$body\n-----END OPENSSH PRIVATE KEY-----"
    }

    private fun uint(value: Int): ByteArray = ByteBuffer.allocate(4).putInt(value).array()
    private fun sshString(value: ByteArray): ByteArray = uint(value.size) + value

    private class SshReader(private val data: ByteArray, initialOffset: Int = 0) {
        private var offset = initialOffset
        fun uInt(): Long {
            require(offset + 4 <= data.size) { "Truncated OpenSSH data" }
            val result = ((data[offset].toLong() and 0xff) shl 24) or ((data[offset + 1].toLong() and 0xff) shl 16) or
                ((data[offset + 2].toLong() and 0xff) shl 8) or (data[offset + 3].toLong() and 0xff)
            offset += 4
            return result
        }
        fun bytes(): ByteArray {
            val size = uInt().toInt()
            require(size >= 0 && offset + size <= data.size) { "Truncated OpenSSH string" }
            return data.copyOfRange(offset, offset + size).also { offset += size }
        }
        fun stringAscii(): String = bytes().toString(StandardCharsets.US_ASCII)
        fun stringUtf8(): String = bytes().toString(StandardCharsets.UTF_8)
        fun remaining(): ByteArray = data.copyOfRange(offset, data.size).also { offset = data.size }
        fun atEnd(): Boolean = offset == data.size
    }
}
