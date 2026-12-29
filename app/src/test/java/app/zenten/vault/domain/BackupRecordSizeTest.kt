package app.zenten.vault.domain

import app.zenten.vault.bravesync.BravePasswordService
import app.zenten.vault.bravesync.crypto.NigoriCrypto
import app.zenten.vault.bravesync.password.PasswordEntityCodec
import app.zenten.vault.bravesync.proto.ProtoWire
import app.zenten.vault.crypto.NostrKeyDerivation
import app.zenten.vault.crypto.Seedify
import app.zenten.vault.crypto.SshKeyCodec
import app.zenten.vault.data.model.Key
import app.zenten.vault.network.nostr.NostrEventCodec.toQuartzEvent
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Keeps backup records inside the size limits configured on the default backup servers.
 *
 * A server that finds a record too large rejects it, and setup cannot finish without a backup, so a
 * change that makes records grow (a new key type, field, or longer label) would lock out every new
 * user. If a test here fails, raise the limit on the servers **before** releasing, then update the
 * constant. The limits live in the server configuration, not in this repository.
 */
class BackupRecordSizeTest {
    @Test
    fun relay_events_fit_the_relay_limit() {
        val backupService = BackupService(mockk())
        val seed = SshKeyCodec.parse(VAULT_KEY.zenTenKey, PASSPHRASE).seed

        val vaultKeyEvent = backupService.buildBackupEvent(
            VAULT_KEY,
            VAULT_KEY,
            BackupService.VAULT_KEY_D_TAG,
            BackupService.VAULT_KEY_BACKUP_KIND,
            NostrKeyDerivation.fromVaultKeyBackupSeed(seed),
        )
        val associatedKeyEvent = backupService.buildBackupEvent(
            VAULT_KEY,
            LARGEST_ASSOCIATED_KEY,
            LARGEST_ASSOCIATED_KEY.createdAt.toString(),
            BackupService.ASSOCIATED_KEY_BACKUP_KIND,
            NostrKeyDerivation.fromKeySeed(seed),
        )

        listOf(vaultKeyEvent, associatedKeyEvent).forEach { event ->
            // One relay measures the event and the other also measures the message around it, so
            // the larger of the two is what has to fit.
            val message = """["EVENT",${event.toQuartzEvent().toJson()}]"""
            assertFits("kind ${event.kind}", message.toByteArray().size, RELAY_EVENT_LIMIT_BYTES)
        }
    }

    @Test
    fun brave_sync_records_fit_the_litesync_limit() = runTest {
        assertFits("vault key", braveSpecificsSize { backupVaultKey(VAULT_KEY, PASSPHRASE) }, LITESYNC_PASSWORD_LIMIT_BYTES)
        assertFits(
            "associated key",
            braveSpecificsSize { backupAssociatedKey(VAULT_KEY, LARGEST_ASSOCIATED_KEY, PASSPHRASE) },
            LITESYNC_PASSWORD_LIMIT_BYTES,
        )
    }

    /** Runs a real backup, encodes the record it would commit, and measures what litesync measures. */
    private suspend fun braveSpecificsSize(backup: suspend BraveSyncBackupService.() -> Result<Unit>): Int {
        val syncCode = Seedify.toBraveSyncCode(SshKeyCodec.parse(VAULT_KEY.zenTenKey, PASSPHRASE).seed)
        lateinit var record: PasswordEntityCodec.NewPassword
        val passwordService = mockk<BravePasswordService>()
        coEvery { passwordService.createKnownMissing(any(), any(), any(), any(), matchNullable<String> { true }) } answers {
            record = PasswordEntityCodec.NewPassword(
                url = secondArg(),
                username = thirdArg(),
                password = arg(3),
                note = arg<String?>(4)?.let(PasswordEntityCodec::PasswordNote),
            )
        }
        BraveSyncBackupService(passwordService, syncCode).backup().getOrThrow()

        val entity = PasswordEntityCodec.create(record, NigoriCrypto.derivePbkdf2Keys(syncCode))
        // The limit applies to the entity's Specifics (field 21), not to the fields around it.
        return ProtoWire.fields(entity).single { it.number == 21 }.bytes!!.size
    }

    private fun assertFits(what: String, size: Int, limit: Int) {
        assertTrue(size <= limit, "$what backup record is $size bytes; the servers accept $limit")
    }

    private companion object {
        /** kbckp1 `max_event_size` and kbckp2 `max_size`, for kinds 37801 and 37802. */
        const val RELAY_EVENT_LIMIT_BYTES = 8_192

        /** `LITESYNC_MAX_PASSWORD_SIZE` on litesync1 and litesync2. */
        const val LITESYNC_PASSWORD_LIMIT_BYTES = 16_384

        val PASSPHRASE = "pass".toCharArray()

        val VAULT_KEY = key(1_766_900_000_000_001L, name = null)

        /**
         * The longest name in its largest encoding. The limit counts UTF-16 units, and characters
         * like this one take three UTF-8 bytes each. An emoji takes four, but uses up two units.
         */
        val LARGEST_ASSOCIATED_KEY = key(1_766_900_000_000_002L, name = "鍵".repeat(KeyService.MAX_KEY_NAME_LENGTH))

        fun key(createdAt: Long, name: String?) = Key(
            createdAt = createdAt,
            zenTenKey = SshKeyCodec.normalizeToSingleLineBase64(
                SshKeyCodec.generateEncrypted(createdAt, PASSPHRASE).privateKeyPem,
            ),
            keyName = name,
        )
    }
}
