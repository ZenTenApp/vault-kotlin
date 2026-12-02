# Key import ("Move to Vault") plan

Status: design; not yet implemented. Nothing in this document describes shipped behavior.

## Goal

A same-signature consumer app can move one of its existing local Ed25519 SSH keys into Vault so the key gains Vault's backup and recovery and appears in **Keys**. Import is separate from KeyHive: KeyHive stays a read-only, unattended channel from Vault to its siblings.

## Scope and trust

- **Who:** only same-certificate sibling apps.
- **Key type:** Ed25519 OpenSSH only.
- **What crosses the boundary:** only the passphrase-encrypted OpenSSH container, never plaintext. Vault keeps the key's original passphrase encryption and does not re-encrypt it.
- **Purpose:** backup and recovery for keys that already exist locally in a consumer.

## Transport: signature-protected Vault Activity

- The user taps **Move to Vault** in the consumer. Vault has no import browser of its own.
- The consumer launches Vault's import activity with `startActivityForResult`. The activity is guarded by a new Vault-defined signature permission, `app.zenten.permission.VAULT_IMPORT`, kept separate from the read permission `VAULT_ACCESS`.
- Vault takes the caller identity only from `getCallingActivity()`. It rejects a null caller, ignores any self-declared package name, and never logs the payload.


## Payload contract

- One key per launch.
- One JSON string extra shaped like KeyHive's `SharedAssociatedKey`: a payload version, the encrypted container, a suggested name, and the key's original creation timestamp (required), which Vault uses as the key's creation ID.
- Strict parsing with a hard size cap. Unknown versions are rejected. Unknown fields are ignored only within a known version.

## Vault-side behavior

1. If Vault is locked, the device-auth gate runs first and then resumes the same confirmation screen. The pending payload is held in memory only; cancelling returns `RESULT_CANCELED`.
2. Preconditions: Vault Key setup and backup quorum complete, fewer than 99 keys, well-formed payload. A failure is explained in Vault's UI, returns a distinct result code, and keeps no pending state. The user fixes the issue and taps again in the consumer.
3. The confirmation screen shows the editable name (pre-filled from the consumer's suggestion, with the creation rules: 3-128 characters, no "vault"), the fingerprint, and a field for the key's own passphrase. It uses `FLAG_SECURE` and a non-replayable launch.
4. Vault decrypts the container with the entered passphrase to prove it is a valid, internally consistent Ed25519 key, then discards the passphrase. Backup does not need it: every associated-key record is signed and encrypted under the Vault Key's identity, which Vault derives from the Vault Key seed, never from the imported key. A wrong passphrase shows an inline error and imports nothing.
5. Duplicates are detected by SSH public key or fingerprint. A duplicate is a no-op that returns `ALREADY_PRESENT` and never overwrites.
6. A new key uses the consumer's original creation timestamp from the payload as its creation ID. Vault validates it like any existing ID: a positive integer in the same 16-digit format and not in the future, otherwise `INVALID_CREATED_AT`. If the ID already belongs to a different key the import is rejected with `KEY_ID_CONFLICT` and nothing is overwritten. The duplicate check by public key runs first. The 99-key cap applies.
7. Vault saves locally and goes straight to targeted consolidation. It skips the mandatory export and paste-back, because the consumer already holds a copy.

## Result and deletion

- On success Vault returns only the creation ID, the SSH fingerprint, and a status of `ADDED` or `ALREADY_PRESENT`. It never returns key material.
- The consumer treats the result as a hint and confirms through Vault's existing read-only KeyHive provider before any destructive action.
- The consumer never deletes automatically. After verifying, it offers a user-confirmed **Remove local copy**, warning that backup may still be in progress, because Vault's save is local first and consolidation is asynchronous.

## Compatibility and rollout

- Consumers show **Move to Vault** only if they can resolve Vault's import action (`<queries>` plus `resolveActivity`). Otherwise they hide it or offer "Install or update Vault".
- An unsupported payload version returns a distinct failure code, so a newer consumer fails cleanly against an older Vault.
- The contract (action string, extras, JSON schema, size cap, result codes) lives in one shared Kotlin file or module in Vault plus a doc under `docs/technical/`. Consumers do not hand-write their own copies.
- Vault ships first, because it defines the permission, as a minor version bump per the shared-APK policy in `docs/technical/build-and-test.md` (0.1.0, `versionCode` incremented). Consumers ship the button afterwards. KeyHive read behavior is unchanged.

## Testing

- Host unit tests: payload parser, validation, duplicate detection, failure codes.
- A debug sample caller app or an instrumented test for the signature-gated launch and result path, since host tests cannot exercise it.

## Documentation to update in the same change

- New feature doc and a new technical contract doc, linked from the docs indexes.
- `docs/technical/key-hive-provider.md`: addendum that import is user-confirmed while reads stay unattended.
- `docs/technical/security-model.md`: D5 note.
- `docs/stakeholder/flowcharts.md`, `docs/stakeholder/screens-and-states.md`, `docs/technical/product-status.md`.

## Caveats

- This plan was built from the docs and the manifest only; the provider and key-service code were not read.
- Android behaviors cited here come from general knowledge and are untested: `getCallingActivity()` is null without `startActivityForResult`, same-cert signature permission behavior, and launch-mode / task-affinity pitfalls. Verify them during implementation.
- `docs/technical/ssh-key-seed-derivation.md` and parts of `associated-key-management.md` say an associated key's own seed yields its Nostr identity, but `BackupSourceAdapters.kt` signs all associated-key records with the Vault Key's identity. Treat the code as correct and fix those docs separately.
- Using the consumer's timestamp as the creation ID assumes it matches the existing ID format and how restore derives IDs; verify against `KeyService` and consolidation before implementing.
- A compromised same-cert sibling is inside the accepted D5 boundary. Import adds a user-confirmed write, not a new trust level.

## Flowcharts

### 1. End-to-end sequence

```mermaid
sequenceDiagram
    actor User
    participant C as Consumer app
    participant OS as Android
    participant V as Vault import activity
    participant S as Vault storage and backup
    participant K as KeyHive read provider

    User->>C: Tap Move to Vault
    C->>OS: resolveActivity for the import action
    alt Vault missing or too old
        C-->>User: Hide button or show Install or update Vault
    else Vault supports import
        C->>OS: startActivityForResult with payload JSON
        OS->>V: Deliver intent, signature permission VAULT_IMPORT enforced
        V->>V: getCallingActivity must be non-null
        V->>V: Device-auth gate if locked, keep payload in memory
        V->>V: Parse payload, check preconditions
        V-->>User: Confirmation screen with name, fingerprint, passphrase
        User->>V: Confirm name and enter key passphrase
        V->>V: Decrypt container to validate it, discard passphrase
        V->>S: Duplicate and ID conflict check, save locally under payload creation ID
        S-->>V: Saved
        S->>S: Targeted consolidation, asynchronous
        V-->>C: RESULT_OK with creation ID, fingerprint, ADDED or ALREADY_PRESENT
        C->>K: Query the Vault KeyHive provider and compare key
        K-->>C: Matching key found
        C-->>User: Offer Remove local copy with backup-in-progress warning
        User->>C: Confirm removal, optional
    end
```

### 2. Vault-side decision flow

```mermaid
flowchart TD
    Launch["Consumer launches import activity"] --> Caller{"getCallingActivity non-null and permission held?"}
    Caller -->|No| RejectCaller["Finish: RESULT_CANCELED, no UI"]
    Caller -->|Yes| Locked{"Vault locked?"}
    Locked -->|Yes| Auth["Device-auth gate (payload held in memory only)"]
    Auth -->|Cancelled / failed| Cancelled["RESULT_CANCELED, discard payload"]
    Auth -->|Success| Parse
    Locked -->|No| Parse["Parse payload: size cap, version, schema"]
    Parse -->|Unsupported version| FailVersion["Result: UNSUPPORTED_PAYLOAD_VERSION"]
    Parse -->|Malformed / oversize| FailMalformed["Explain in UI, result: MALFORMED_PAYLOAD"]
    Parse -->|OK| Setup{"Vault Key setup and backup quorum complete?"}
    Setup -->|No| FailSetup["Explain in UI, result: SETUP_INCOMPLETE"]
    Setup -->|Yes| Type{"Ed25519 OpenSSH container?"}
    Type -->|No| FailType["Explain in UI, result: UNSUPPORTED_KEY_TYPE"]
    Type -->|Yes| Dup{"Public key already in Vault?"}
    Dup -->|Yes| AlreadyPresent["Result: RESULT_OK with ALREADY_PRESENT and existing creation ID"]
    Dup -->|No| Cap{"Fewer than 99 keys?"}
    Cap -->|No| FailCap["Explain in UI, result: KEY_LIMIT_REACHED"]
    Cap -->|Yes| IdValid{"Payload creation ID valid (positive, 16 digits, not in future)?"}
    IdValid -->|No| FailId["Explain in UI, result: INVALID_CREATED_AT"]
    IdValid -->|Yes| IdConflict{"ID already used by a different key?"}
    IdConflict -->|Yes| FailConflict["Explain in UI, result: KEY_ID_CONFLICT, never overwrite"]
    IdConflict -->|No| Confirm["Confirmation screen: editable name, fingerprint, key passphrase (FLAG_SECURE)"]
    Confirm -->|Back / cancel| Cancelled
    Confirm --> NameCheck{"Name 3-128 chars, no 'vault'?"}
    NameCheck -->|No| Confirm
    NameCheck -->|Yes| Decrypt{"Passphrase decrypts container?"}
    Decrypt -->|"Wrong / blank"| Confirm
    Decrypt -->|Yes| Save["Save locally under the payload creation ID, discard passphrase"]
    Save --> Consolidate["Start targeted consolidation (async)"]
    Save --> Added["Result: RESULT_OK with ADDED, creation ID, fingerprint"]
```

### 3. Consumer-side flow including deletion

```mermaid
flowchart TD
    Screen["Consumer shows a local key"] --> Resolve{"Vault import action resolvable?"}
    Resolve -->|No| Hide["Hide button or show Install or update Vault"]
    Resolve -->|Yes| Button["Show Move to Vault"]
    Button -->|Tap| Launch["startActivityForResult with payload"]
    Launch --> Result{"Result"}
    Result -->|Canceled| StayLocal["Key stays local, no change"]
    Result -->|Failure code| ShowFail["Show failure reason, key stays local"]
    Result -->|"OK: ADDED or ALREADY_PRESENT"| Verify["Query Vault KeyHive provider for matching key"]
    Verify -->|"Not found / null (Vault process unavailable)"| Retry["Retry later, treat as unverified, do not offer deletion"]
    Retry --> Verify
    Verify -->|Match found| Offer["Offer Remove local copy with backup-in-progress warning"]
    Offer -->|User declines| KeepBoth["Keep local copy"]
    Offer -->|User confirms| Delete["Delete local copy (irreversible)"]
```

### 4. Trust and data boundaries

```mermaid
flowchart LR
    subgraph Consumer["Consumer app (same signing certificate)"]
        LocalKey["Local key: passphrase-encrypted OpenSSH container"]
    end
    subgraph Vault["Vault app"]
        Activity["Import activity (permission VAULT_IMPORT)"]
        Gate["Device-auth gate and confirmation UI"]
        Store["Encrypted local key store"]
        Backup["Targeted consolidation to backup sources"]
        Provider["KeyHive read provider (permission VAULT_ACCESS)"]
    end
    LocalKey -->|"Intent extra: encrypted container only, user tap"| Activity
    Activity --> Gate --> Store --> Backup
    Store --> Provider
    Provider -->|"Read-only verification before consumer deletion"| LocalKey
    Activity -. "Result: ID, fingerprint, status. Never key material" .-> LocalKey
```
