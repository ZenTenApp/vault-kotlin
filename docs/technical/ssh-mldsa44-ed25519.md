# Use of `ssh-mldsa44-ed25519` in ZenTen Vault

This document explains the design for replacing `ssh-ed25519` with the post-quantum hybrid SSH key type `ssh-mldsa44-ed25519` throughout Vault, for both the Vault Key and associated keys.

> **Status: partly implemented.** The key codec now generates and accepts `ssh-mldsa44-ed25519` only; see [SSH key generation and recovery-seed derivation](ssh-key-seed-derivation.md). Multi-part QR transfer and the UI changes are implemented. Server limits and the release checks are still open, so this must not be released yet. See the [implementation plan](../../plans/ssh-mldsa44-ed25519-plan.md). "Today" below means before the switch. A cryptographic review is required before release.

## Summary

Vault switches completely, in one release:

| Key | Today | After the switch |
| --- | --- | --- |
| Vault Key | `ssh-ed25519` | `ssh-mldsa44-ed25519` only |
| Associated keys | `ssh-ed25519` | `ssh-mldsa44-ed25519` only |
| Derivation of backup identities and recovery words | From the Ed25519 seed | No change: from the Ed25519 seed inside the hybrid key |

There is no key-type choice in the app and no Ed25519 fallback. One key type means one parser, one derivation, and one set of tests.

The main cost is compatibility: associated keys will work only with servers and services that accept the hybrid, which means OpenSSH 10.6 or later, or a hosted service such as GitLab that supports it. See [Risks](#risks).

## What changes in the key

A hybrid key holds two independent key pairs, ML-DSA-44 and Ed25519. A signature is valid only if both parts verify.

| Property | Ed25519 today | Hybrid |
| --- | --- | --- |
| Secret material | One 32-byte seed | Two 32-byte seeds: ML-DSA-44, then Ed25519 |
| Public key | 32 bytes | 1,344 bytes |
| Private field in the OpenSSH container | `seed + public key` (64 bytes) | `ML-DSA seed + Ed25519 seed` (64 bytes) |
| Encrypted container, Base64 | About 390 characters | About 3,900 characters |

Both private fields are 64 bytes but mean different things. The parser must check the key type name, never the length, and reject `ssh-ed25519` containers with a clear message.

The passphrase encryption (`aes256-ctr` with `bcrypt`, 256 to 8192 rounds) works the same way.

## Associated keys

```mermaid
flowchart TD
    Name["User names the new key"] --> Seeds["Generate a fresh ML-DSA-44 seed and a fresh Ed25519 seed"]
    Seeds --> Enc["Encrypt the OpenSSH container with the Vault Key passphrase"]
    Enc --> Save["Save locally in keystore-backed storage"]
    Save --> Backup["Back up to Nostr relays and Brave Sync"]
    Backup --> Export["Export the key for SSH use"]
```

- **Creation.** The user flow stays the same, and every new key is a hybrid. The New Key screen does not mention the server version it needs.
- **Storage.** The `Key` model does not need a new field. The key type is already in the container's unencrypted header.
- **Backup and recovery.** The record formats stay the same because they carry the container as text, but the records are larger and need [higher server limits](#backup-server-limits). The records are published under the Vault Key's new Nostr identity.
- **Display and export.** Key Details shows the new type, public-key line, and fingerprint. The public-key line grows to about 1,850 characters, so it is shortened on screen; copying gives the full line.
- **KeyHive.** Sibling apps receive the encrypted container, so they must support the hybrid before this release ships.

### Backup server limits

Hybrid records are too large for the limits the default servers used before the switch. Setup needs one relay and one Brave Sync server to accept the Vault Key, so these must be raised **before release**:

| Server | Setting | Before | Needed | Largest record |
| --- | --- | ---: | ---: | ---: |
| kbckp1 | `max_event_size`, kinds 37801 and 37802 | 4,096 | 8,192 | 6,329 |
| kbckp2 | `max_size`, kinds 37801 and 37802 | 4 KB | 8 KB | 6,329 |
| litesync1, litesync2 | `LITESYNC_MAX_PASSWORD_SIZE` | 8,192 | 16,384 | 12,229 |

Sizes are in bytes, measured by `BackupRecordSizeTest` with the longest possible key name.

## Vault Key

### Today

The 32-byte Ed25519 seed is the root of everything Vault derives:

```text
Ed25519 seed
  ├─> 24-word mnemonic -> Nostr identity for associated-key records
  └─> vkbckp seed -> 24 recovery words
                       ├─> Nostr identity for the Vault Key record
                       └─> Brave Sync code
```

These derivations use the secret seed, not the public key. A quantum attacker could recover the Ed25519 signing scalar from the public key, but that scalar is a hash output of the seed, so the seed itself stays hidden.

### Derivation with the hybrid key

The hybrid key's Ed25519 seed is the root. The derivation is the same as today:

```text
root = Ed25519 seed (the second 32 bytes of the hybrid private field)

root
  ├─> 24-word mnemonic -> Nostr identity for associated-key records
  └─> vkbckp seed -> 24 recovery words
                       ├─> Nostr identity for the Vault Key record
                       └─> Brave Sync code
```

The ML-DSA-44 seed is used only for the SSH key itself. It plays no part in the recovery words or backup identities.

- **The root stays hidden from a quantum attacker.** As described above, breaking the Ed25519 public key reveals the signing scalar, not the seed.
- **Use the correct half.** The private field is `ML-DSA seed + Ed25519 seed`, so the root is bytes 32 to 63. Today's parser takes the first 32 bytes, which in a hybrid key are the ML-DSA seed. A fixed test vector must cover this.
- **The recovery model stays the same:** 24 words plus the passphrase, with at least one remote backup copy. The words locate and decrypt the backup record, which holds the complete hybrid key. Neither the words nor the root can recreate the ML-DSA seed.
- **The existing `vkbckp` step keeps the two branches separate.** It is a one-way hash, `SHA-256(SHA-256("vkbckp") + root)`, so the 24 recovery words do not reveal the root or the identity that owns the associated-key records.
- **A later algorithm change needs a new root only if it drops Ed25519.** A key type without an Ed25519 seed would need another root source, which would change the recovery words and backup addresses.

### Switching over

Vault's documentation describes the app as pre-release with no older keys to support. The design relies on that: the switch must ship **before the first public release**, so there is no migration code. It was confirmed on 2026-12-29 that there are no v0.0.2 vaults to keep.

- Development and test vaults are reset and set up again with a new Vault Key.
- An existing Ed25519 Vault Key cannot be upgraded in place, because the IETF draft forbids reusing a component key. Every hybrid key starts from fresh seeds.
- **Login with VaultKey** and QR import accept hybrid keys only.

If Vault is released publicly before the switch, users will hold Ed25519 keys, recovery words, and backups that the new version cannot open. The release would then need a migration: create a new Vault Key, have the user save new recovery words, republish and verify every backup, and replace each associated key on its servers.

## Code changes

| Area | Change |
| --- | --- |
| `crypto/SshKeyCodec.kt` | Generate and parse hybrid keys instead of Ed25519. Replace the 32-byte public-key checks. Keep `ParsedKey.seed` as the Ed25519 seed. The ML-DSA seed is checked but not exposed, because nothing outside the codec needs it. Re-derive **both** public keys from their seeds to keep the existing seed/public-key check. |
| `crypto/Seedify.kt`, `crypto/NostrKeyDerivation.kt` | No change. They receive the 32-byte Ed25519 seed, as today. |
| `domain/` backup and recovery services | No derivation change, provided `ParsedKey.seed` continues to mean the Ed25519 seed. |
| `ui/onboarding/`, `ui/keys/` | Update error messages and key details for the new type. The UI does not mention old `ssh-ed25519` keys. |
| `ui/keys/KeyQrCodeDialog.kt`, `ui/onboarding/QrScanner.kt` | Support a key split across several QR codes. |

**QR codes.** Vault uses error-correction level M, which holds at most 2,331 bytes per code. A key export is about 4 KB, so it is split into about seven codes of at most 600 bytes each, which are easier to scan than two dense ones. The scanner accepts them in any order. See [Sensitive key access](../features/sensitive-key-access.md).

**Bouncy Castle.** The bundled version, 1.79, can rebuild an ML-DSA-44 key from its 32-byte seed, but only through its key generator, because its private-key constructor does not accept a seed. The rebuilt key matches the draft's full example public key. OpenSSH 10.7 also accepts a key generated by Vault and derives the same public key from it.

**Signing.** Vault does not sign with SSH keys, so it does not need to implement hybrid signatures.

**Tests.** Add the draft's example key, a container generated by OpenSSH 10.7, mismatched seed/public-key cases, rejection of `ssh-ed25519` containers, and a fixed vector proving that the Ed25519 half is used as the root. The existing seed-to-mnemonic vectors stay valid; replace the Ed25519 container fixtures.

## What stays classical

Vault cannot change these on its own, because external protocols define them:

- **Nostr** uses secp256k1 for signatures and NIP-44 encryption.
- **Brave Sync** uses an Ed25519 key, derived from the sync code, to authenticate to the server.

## What this does not protect

- **Nostr backups.** Nostr signatures and NIP-44 encryption use secp256k1, which a quantum computer could break. The passphrase-encrypted container would then be the remaining protection. A separate improvement is to encrypt the record with AES-256-GCM before NIP-44, using a key derived from the seed that owns that record.
- **Weak passphrases or a compromised device.** The key type does not affect either risk.

## Risks

- **Limited server support.** Associated keys will not work with servers older than OpenSSH 10.6, or with hosted services that do not accept the hybrid. GitLab has accepted it since version 19.7. GitHub support was not confirmed as of 2026-12-29. Users need a key created outside Vault for services that do not accept it.
- **Draft specification.** The key format could change before it becomes an RFC. With no fallback type, a change would affect every key in the vault.
- **Fresh seeds only.** Never build a hybrid from an existing Ed25519 key.

## Remaining work

The key codec, tests, QR transfer, and UI changes are implemented. Before release:

1. Raise the [backup server limits](#backup-server-limits).
2. Reset test vaults, then verify creation, backup, recovery, QR transfer between two phones, and SSH login against OpenSSH 10.6 or later on a clean install.
3. Confirm that the apps that read keys through KeyHive support the hybrid.
4. Complete a cryptographic review.

The [implementation plan](../../plans/ssh-mldsa44-ed25519-plan.md) has the details.

## Feasibility of `ssh-mldsa87-p384` for ZenTen Vault

`ssh-mldsa87-p384` is the larger hybrid from the same IETF draft. It combines ML-DSA-87 with ECDSA P-384. Using it is **technically feasible, but not suitable for ZenTen Vault right now**. `ssh-mldsa44-ed25519` is the better fit.

### Could it be built?

Yes. Bouncy Castle, which Vault already uses, has both ML-DSA-87 and P-384. The key container should also fit within Vault's 16 KB key input limit and Nostr's message size. The obstacles are practical.

### Why it does not suit Vault

| Issue | Effect on Vault |
| --- | --- |
| **Very new** | It first shipped in OpenSSH 10.7 on 2026-12-28 and is not in 10.6, so few servers accept it yet. |
| **Weaker fit as a derivation root** | Vault's Brave Sync and Nostr keys come from the private seed. A quantum attacker could recover the P-384 private key directly from its public key, so only the ML-DSA seed would still be secret. With Ed25519, the seed stays hidden behind a hash. |
| **More complex private key** | It combines a 32-byte seed with a variable-length P-384 number, instead of two 32-byte seeds. |
| **Riskier signing** | A bad or repeated ECDSA nonce can leak the P-384 private key. Ed25519 avoids this by design. |
| **Larger size** | The encrypted container is about 7,500 Base64 characters, versus about 3,900 for `ssh-mldsa44-ed25519`, so it would need roughly twice as many QR codes and higher server limits. The larger size is calculated from the format. |

### Would it make Vault safer?

Not noticeably. It has a higher security margin (NIST category 5 instead of 2), but ML-DSA-44 is already far beyond any known attack. Vault's more realistic risks are weak passphrases, compromised devices, and Nostr's use of secp256k1, and this key type fixes none of them.

## References

- [Post-Quantum Composite Signatures in SSH (IETF draft)](https://datatracker.ietf.org/doc/draft-ietf-sshm-composite-sigs/)
- [OpenSSH release notes](https://www.openssh.org/releasenotes.html)
- [GitLab: post-quantum SSH keys](https://about.gitlab.com/blog/gitlabcom-now-supports-post-quantum-ssh/)
- [FIPS 204: ML-DSA](https://doi.org/10.6028/nist.fips.204)
