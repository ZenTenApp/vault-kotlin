# SSH key requirements

The rules an SSH key must meet to be created, imported, or restored by ZenTen Vault. They are the same for the **Vault Key** and for **associated keys** unless a row says otherwise.

This page is the quick reference. For the reasons and the derivation details, see [SSH key generation and recovery-seed derivation](ssh-key-seed-derivation.md) and [Use of `ssh-mldsa44-ed25519` keys](ssh-mldsa44-ed25519.md).

## Summary

| Item | Requirement |
| --- | --- |
| Key type | `ssh-mldsa44-ed25519` only |
| File format | OpenSSH private key (`openssh-key-v1`) holding exactly one key |
| Passphrase | Required. 12 to 256 characters, with a strength score of at least 3 out of 4 |
| Encryption | `aes256-ctr` |
| Key derivation (KDF) | `bcrypt` |
| KDF rounds | Minimum 256, maximum 8192, default 256 |
| Comment | The key's creation ID, for example `1766900000000001`. Not checked on imported keys |
| Largest accepted input | 16,384 characters |
| Server support | OpenSSH 10.6 or later, or a service that accepts this key type |

## Key type

- `ssh-mldsa44-ed25519` is a post-quantum hybrid: an ML-DSA-44 key and an Ed25519 key used together.
- Every other type is rejected, including `ssh-ed25519`, RSA, and ECDSA.
- The two halves must be new and independent. Never build a hybrid key around an existing Ed25519 key.

| Part | Size |
| --- | ---: |
| Public key: ML-DSA-44, then Ed25519 | 1,312 + 32 = 1,344 bytes |
| Private key: ML-DSA-44 seed, then Ed25519 seed | 32 + 32 = 64 bytes |

The order matters. Vault derives the recovery words and backup identities from the **second** 32 bytes, the Ed25519 seed.

## Passphrase

A key without a passphrase is always rejected.

| Rule | Value |
| --- | --- |
| Minimum length | 12 characters |
| Maximum length | 256 characters. Longer ones cannot be scored, so they count as too weak |
| Strength | A [zxcvbn](https://github.com/dropbox/zxcvbn) score of 3 or 4 (the scale is 0 to 4). `zenten`, `vault`, and `vaultkey` count as easy-to-guess words |
| Character types | No rule. Uppercase letters, digits, and symbols are not required |
| Spaces | Allowed, and they count. Vault does not trim the passphrase |

- Length is counted the way Kotlin counts it, so most emoji count as 2 characters.
- The length and strength rules apply when the user **creates**, **pastes or scans**, or **recovers** a Vault Key. An imported key with a weaker passphrase is refused even if the passphrase is correct.
- A new associated key is encrypted with the Vault Key's passphrase, so it has no separate one.
- The passphrase is never stored on the device or in a backup. It is held in memory while the session is unlocked.

## Encryption and KDF rounds

| Setting | Requirement |
| --- | --- |
| Cipher | `aes256-ctr` only |
| KDF | `bcrypt` only (OpenSSH's `bcrypt_pbkdf`) |
| Salt | 16 random bytes in keys Vault creates. An imported key's salt must not be empty |
| Rounds for new keys | 256 (default), 512, 1024, 2048, 4096, or 8192, chosen in **Settings** |
| Rounds for imported and restored keys | Any whole number from 256 to 8192 |

- More rounds make guessing the passphrase slower, and make every unlock slower by the same factor.
- Changing the setting affects new keys only. Existing keys keep their rounds.
- `ssh-keygen` uses fewer rounds by default, so a key made outside Vault needs `-a 256` or higher.

## Comment

OpenSSH private keys have a comment field, which often holds something like `user@host`. Vault uses it as follows:

| Case | Comment |
| --- | --- |
| Key created by Vault | The key's creation ID, digits only, for example `1766900000000001` |
| Key imported or restored | Kept exactly as it was. It can hold any text or be empty, and Vault does not check or use it |
| Public key shown or copied in **Key Details** | None. The line is only the key type and the key |

- The comment is inside the encrypted part of the file, so it cannot be read without the passphrase.
- The key name, email address, Nostr identity, and device name are **never** put in the comment.

### Creation ID

- It is the creation time in milliseconds, multiplied by 1,000, plus a random number from 1 to 999.
- It identifies the key in Vault and its backups, and sorts the key list. Treat it as an ID, not as an exact time.
- An imported or recovered **Vault Key** gets a new ID in Vault, so its ID can differ from the comment in the file.

## Key name

The name is stored next to the key, not inside the SSH key file.

| Rule | Associated key | Vault Key |
| --- | --- | --- |
| Required | Yes, when creating one | It has no name. Exports use the label `VaultKey` |
| Length | 3 to 128 characters, after removing spaces at both ends | Not applicable |
| Reserved word | Must not contain "vault" in any form, such as `Vault-Key` or `v a u l t` | Not applicable |

- The name is **not secret**. It is readable in Nostr backup records and is shared with sibling apps, so it must not contain private information.
- A restored key keeps the name in its backup, which may be missing. The length and reserved-word rules are not applied again.

## Number of keys

- One Vault Key.
- Up to 99 associated keys. Restored keys are not blocked by this limit.

## Importing a key

Vault accepts the key by paste or QR code, in any of these forms:

- a standard OpenSSH private key file (PEM);
- the same content as Base64 without the `BEGIN` and `END` lines;
- JSON in the form `{"OPENSSH PRIVATE KEY":"<Base64>"}`;
- a Vault export, which is the key followed by `unixTimestamp:`, `label:`, and `createdAt:` lines. An associated key's export is refused as a Vault Key.

To make a compatible key outside Vault, use OpenSSH 10.6 or later:

```bash
ssh-keygen -t mldsa44-ed25519 -a 256 -f vault-key
```

Enter a passphrase that meets the [passphrase rules](#passphrase) when asked.

### Checks

Before asking for the passphrase, Vault checks the input size, the format, that there is one key, the key type and public-key size, the cipher, the KDF, and the rounds.

After decrypting, it checks that:

- the passphrase was correct;
- the key type and public key inside the encrypted part match the ones outside it;
- the private part is 64 bytes and the padding is valid;
- both public keys, rebuilt from the two seeds, match the stored public key.

A Vault Key that fails any check is not stored.

Restored **associated keys** depend on where the backup came from:

| Source | Checks before storing |
| --- | --- |
| Brave Sync | All of the above, using the Vault Key's passphrase |
| Nostr relay | The record's signature and the checks that need no passphrase. The rest run when the key is first opened |

The passphrase length and strength rules are not applied to restored associated keys.

## Storage, export, and backup

- Vault stores only the passphrase-encrypted key, as single-line Base64, and encrypts it again with the Android Keystore. The public key and fingerprint are worked out when needed.
- The fingerprint is SHA-256 in OpenSSH's format (`SHA256:…`). It and the public key can be read without the passphrase.
- An exported or backed-up key always stays encrypted with its passphrase.
- A Vault-created key is about 3,900 Base64 characters. Backup servers must accept the [record sizes this needs](ssh-mldsa44-ed25519.md#backup-server-limits).
- QR transfer splits the key into several codes of up to 600 bytes of key text each.

## Where the rules are enforced

If a rule changes, update this page in the same change.

| Rule | Source |
| --- | --- |
| Type, format, cipher, rounds, comment, input size | `crypto/SshKeyCodec.kt` |
| Passphrase length and minimum score | `ui/onboarding/createvaultkey/VaultKeyPassphrasePolicy.kt` |
| Passphrase scoring and 256-character maximum | `ui/onboarding/createvaultkey/PassphraseStrengthChecker.kt` |
| Key name, 99-key limit | `domain/KeyService.kt` |
| Creation ID | `domain/KeyId.kt` |
| Paste and QR checks | `ui/onboarding/ImportedKeyValidation.kt` |
| Export text | `ui/keys/LocalKeyBackupShare.kt` |
| Rounds setting | `data/kv/AppStorageService.kt` |
| QR splitting | `ui/keys/KeyQrParts.kt` |
