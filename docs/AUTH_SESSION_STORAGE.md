# Museumly · How the login session is stored

After login the backend gives us a refresh token. Whoever has it can act as the user for a long
time, so the session is saved in a locked (encrypted) file. The app overview is in
[ARCHITECTURE.md](ARCHITECTURE.md).

**In one sentence:** the session is in a locked file, the file's key is itself locked by the
phone's safe, and if any of that breaks, the user signs in again.

## The picture

| Picture | Real thing | Where it is |
|---|---|---|
| The box | `auth_session.json` | app files, `datastore/` |
| The box's key | Tink keyset | SharedPreferences `auth_session_keyset`, itself locked |
| The safe | Android Keystore, which holds the master key | the phone's key storage; the app can use the key but never read it |

Two keys, because a key lying next to the box would make the lock pointless.

## The full flow

```mermaid
flowchart TD
  Backend[POST /auth/google] --> Check{"toAuthSession(): all fields usable?"}
  Check -->|no| Fail[login returns false, nothing saved]
  Check -->|yes| Save[AuthTokenStore.save]
  Save --> Json["AuthSessionSerializer: session ↔ JSON"]
  Json --> Lock["AeadSerializer: lock / unlock"]
  Lock --> File[(auth_session.json)]
  Key["AuthSessionAead: gets the key"] --> Lock
  File -->|app opens: same path backwards| Session[session → token]
  File -->|can't unlock or parse| Null[null = signed out]
  Session --> Users[AuthInterceptor, isSignedIn, CurrentUserId]
```

Sign-out saves `null` through the same path: the file stays, with nothing in it.

## How the session is renewed

When the server answers 401 `UNAUTHORIZED`, `SessionAuthenticator` asks `SessionRefresher` for a new access token
and OkHttp sends the request once more. `AuthTokenStore.replaceIf` saves the new session only if the old refresh
token is still stored, so a sign-out during the refresh is never undone. The flow is in
[ARCHITECTURE.md](ARCHITECTURE.md#token-and-401).

## How the key is obtained

`AuthSessionAead.buildAead()` runs once per process, on the first lock or unlock:

```mermaid
flowchart TD
  T1[Try Keystore] -->|works| Use[Use the key]
  T1 -->|fails| R1[Delete both keys] --> T2[Try again]
  T2 -->|works| New[Use the new key: old file unreadable, sign in once more]
  T2 -->|fails| R2[Delete again] --> Mem[Key in memory only: signed in until the process ends]
```

When Keystore is unavailable, Tink can silently save its keyset in plain text. The
`isUsingKeystore` check refuses that.

## Read the code in this order

1. `AuthTokenStore.kt`: save, clear, read. Knows nothing about encryption.
2. `AuthSessionStore.kt`: joins the serializer, the lock and the corruption handler.
3. `AuthSessionSerializer.kt`: session to JSON and back.
4. `AuthSessionAead.kt`: gets the key, with the reset and the fallback.
5. `AuthTokenStoreModule.kt`: creates the single store and deletes the old `auth_preferences` file.
6. `AuthRepositoryImpl.loginWithGoogle`: validates, saves, then fetches `/me`.

## Words

- **AEAD**: encryption that also detects tampering. Decrypting gives the exact original or an error, never garbage.
- **Tink**: Google's encryption library. We write no crypto ourselves.
- **Serializer**: tells DataStore how to turn an object into bytes and back.
- **Corruption handler**: gives DataStore a replacement value when a file can't be read. Ours is `null`.

## Keep in mind

- Renaming the session file, the keyset or the master key signs everyone out. The first two names are also in `backup_rules.xml` and `data_extraction_rules.xml`.
- They are excluded from backup because a restored file would arrive without its Keystore key.
- Never log tokens or serialization exception messages, which can quote the JSON.
- This protects stored files. It does not stop someone who controls a rooted phone while the app runs.

## Still open (2026-12-27)

- Not tested on a real device: Keystore, a real login, and the reset after a lost master key.
  Quick check: sign in, force-stop, reopen, still signed in. "using an in-memory key" in Logcat (`AuthSessionAead`) means Keystore failed.
- The token refresh is tested only against a local fake server, not on a device or with the real backend.
- If the answer to a refresh is lost on the way, the phone keeps a used refresh token. The next refresh is refused
  and the user signs in again. Accepted: there is no grace window.
- Sign-out clears the phone, then tries once to end the server session. If that call fails, the server session
  stays valid until it expires.

## Check yourself

1. Why two keys and not one?
2. What does the user see if the keyset is deleted? If the JSON file is damaged?
3. Why does `AuthInterceptor` not know that the file is encrypted?
4. What would go wrong if the session file were restored from a backup on a new phone?
