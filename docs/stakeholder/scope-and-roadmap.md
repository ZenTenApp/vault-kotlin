# Scope and roadmap

## Status legend

- **Implemented:** behavior is implemented in code and covered by automated tests where practical; production release still depends on the release gates below.
- **Partial:** a portion of the desired experience exists, but important behavior or polish remains.
- **Planned:** documented product direction that should not be promised as current app behavior.
- **Out of scope:** intentionally not part of ZenTen Vault.

## Capability status

| Capability | Status | Notes |
| --- | --- | --- |
| Android first-run entry and vault-key setup screen | Implemented | Supports pasted Vault Key private-key material and passphrase entry. |
| Custom backup-source management | Deferred | The current app exposes no management UI. Domain persistence and source processing remain available for a future implementation. |
| Vault Key validation and deterministic vault identity | Implemented | Technical behavior is covered by automated tests; production security review is still a release gate. |
| Generate associated `ssh-mldsa44-ed25519` SSH keys | Implemented | Created keys appear in the key list using creation IDs. |
| View public key and fingerprint | Implemented | Available on associated-key detail. |
| Passphrase-gated encrypted-key export | Implemented | Key details offer **Export Key to Notes** and **Export Key to Clipboard**, each requiring the key passphrase first. The private key is never shown in plain text, and screens are screenshot-protected. |
| Re-display and verify VaultKey Secret Combinations | Implemented | Reachable from **Settings**. Passphrase-gated, non-cancellable once entered, and resumes after a restart until verification completes. |
| Encrypted Nostr relay backup | Implemented | Requires operational validation and production hardening. |
| Brave Sync backup and discovery | Implemented | Requires end-to-end interoperability and release validation. |
| Backup status and manual sync | Partial | Current UI shows destination markers; richer plain-language status, timestamps, and recovery guidance remain. |
| Automatically discover and restore associated keys | Partial | Recovery services exist; validate the end-to-end automatic restoration experience. |
| QR key intake and display | Implemented | A key is shown as a repeating sequence of QR codes and reassembled by the scanner; scanning between physical devices still needs validation. |
| File import | Planned | Archived product specification describes this option. |
| Key export/share workflow | Partial | Passphrase-gated export to installed notes-capable apps and clipboard copy are implemented for associated keys and for the Vault Key. File export and a complete share flow are not. |
| Rename or rotate associated keys | Out of scope | Creation ID is currently the stable key label. |
| Delete an associated key or reset the vault | Not available | The current app provides neither action. |
| SSH agent, terminal, or Git client | Out of scope | ZenTen Vault manages credentials; it does not use them to log into servers. |
| Recover a forgotten Vault Key passphrase | Out of scope | The passphrase is never stored and has no reset path; the user must be able to decrypt the key. |
| Recover a lost Vault Key private key | Implemented, conditional | **Recover VaultKey** restores the key from an enabled relay or Brave Sync copy when the user still holds the 24 Secret Combinations and passphrase. Without those, the key cannot be recreated. |

## Release gates before production use

The following are required before positioning the app as a production credential vault. They describe remaining release work for a production-track build that is not yet released, not open questions about whether the app is worth building:

1. Independent security assessment of cryptography, storage, backups, and user-facing safety controls.
2. End-to-end interoperability testing with real supported backup destinations.
3. Approved setup, recovery, error, and offline UX—including accessible content.
4. Release signing, update, telemetry, privacy, support, and incident-response processes.
5. Clear user documentation and tested support procedures for lost vault-key recovery material.

## Roadmap governance

This page is a planning aid, not a delivery commitment. Change a capability to **Implemented** only when code, acceptance testing, and stakeholder-approved behavior are present. Record material changes to recovery, backup formats, or security assumptions in the technical decision record set.
