# SSH key requirements

The rules an SSH key must meet to be created, imported, or restored by ZenTen Vault. They are the same for the **Vault Key** and for **associated keys** unless a row says otherwise.

This page is the quick reference. For the reasons and the derivation details, see [SSH key generation and recovery-seed derivation](ssh-key-seed-derivation.md) and [Use of `ssh-mldsa44-ed25519` keys](ssh-mldsa44-ed25519.md).

## Summary

| Item | Requirement |
| --- | --- |
| Key type | `ssh-mldsa44-ed25519` only |
| File format | OpenSSH private key (`openssh-key-v1`) holding exactly one key |
| Passphrase | Required. At least 8 characters, with at least one number and one special character |
| Encryption | `aes256-ctr` |
| Key derivation (KDF) | `bcrypt` |
| KDF rounds | Minimum 256, maximum 8192, default 256 |
| Comment | The key's [creation ID](#creation-id), a Unix timestamp in microseconds, for example `1766900000000001`. Not checked on imported keys |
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
| Minimum length | 8 characters |
| Maximum length | None |
| Number | At least one ASCII digit, `0` to `9`. Digits from other scripts are allowed but do not count |
| Special character | At least one punctuation mark, symbol, or emoji, in any script. Letters, numbers, accents, spaces, and invisible characters do not count |
| Spaces | Allowed, and they count toward length only. Vault does not trim the passphrase |

- Length is counted in Unicode code points, so a simple emoji counts as 1. Some combined emoji, such as families and flags, count as more.
- Vault does not estimate strength, so a predictable passphrase that meets the rules is accepted.
- These rules apply when the user **creates**, **pastes or scans**, or **recovers** a Vault Key. An imported key whose passphrase breaks a rule is refused even if the passphrase is correct.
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
| Key created by Vault | The key's [creation ID](#creation-id): the time it was created, as a Unix timestamp in microseconds. Digits only, for example `1766900000000001` |
| Key imported or restored | Kept exactly as it was. It can hold any text or be empty, and Vault does not check or use it |
| Public key shown or copied in **Key Details** | None. The line is only the key type and the key |

- The comment is inside the encrypted part of the file, so it cannot be read without the passphrase.
- The key name, email address, Nostr identity, and device name are **never** put in the comment.

### Creation ID

The creation ID is a **Unix timestamp in microseconds**: the time the key was created, counted from 1 January 1970 UTC. For example, `1766900000000001` is 28 December 2025, 05:33:20 UTC.

- The device clock is read in milliseconds, so the last three digits are not measured time. Vault multiplies the milliseconds by 1,000 and adds a random number from 1 to 999.
- It identifies the key in Vault and its backups, and sorts the key list. It is accurate to the millisecond at best, so treat it as an ID, not as an exact time.
- An imported or recovered **Vault Key** gets a new ID in Vault, so its ID can differ from the comment in the file.


## Where the rules are enforced

If a rule changes, update this page in the same change.

| Rule | Source |
| --- | --- |
| Type, format, cipher, rounds, comment, input size | `crypto/SshKeyCodec.kt` |
| Passphrase length, number, and special character | `ui/onboarding/createvaultkey/VaultKeyPassphrasePolicy.kt` |
| Key name, 99-key limit | `domain/KeyService.kt` |
| Creation ID | `domain/KeyId.kt` |
| Paste and QR checks | `ui/onboarding/ImportedKeyValidation.kt` |
| Export text | `ui/keys/LocalKeyBackupShare.kt` |
| Rounds setting | `data/kv/AppStorageService.kt` |
| QR splitting | `ui/keys/KeyQrParts.kt` |
