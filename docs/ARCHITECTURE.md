# Museumly architecture

## Layers

```mermaid
flowchart LR
  app --> presentation --> domain
  app --> data --> domain
```

- **domain**: pure Kotlin. Models (`Artwork`, `UserProfile`) and interfaces (`ArtworkRepository`, `AuthRepository`, `ProfileRepository`, store interfaces).
- **data**: Retrofit APIs (Museumly backend only), Room, DataStore stores, repository implementations, Hilt bindings.
- **presentation**: Compose screens + Hilt ViewModels. Screens are stateless (`state`, `onIntent`); ViewModels send one-off `Effect`s for navigation.

## Main flows

### Artwork lists

```mermaid
flowchart LR
  API["GET /artwork-lists/{id}[/eras/{era}]?after|before"] --> Mapper[BackendArtworkMapper]
  Mapper --> Repo[ArtworkRepositoryImpl] --> Room[(artworks + placements at server positions)]
  Room --> Flow[feed / artworks Flow] --> VM[Scroll / Era ViewModel] --> Pager
  VM -->|near end: loadMore, near top: loadBefore| Repo
```

One list is one `listKey`. Paging uses the first or last held position, never `last + 1`.
The feed saves the furthest position reached and reopens 2 works before it. Each list has its own load lock.
"List finished" lives in memory only, so works the server appends show up after a restart.

### Sign-in and profile

```mermaid
sequenceDiagram
  AuthViewModel->>AuthRepositoryImpl: loginWithGoogle(idToken)
  AuthRepositoryImpl->>Backend: POST /auth/google
  AuthRepositoryImpl->>ProfileRepositoryImpl: clear(), then save session
  AuthRepositoryImpl->>ProfileRepositoryImpl: refresh()
  ProfileRepositoryImpl->>Backend: GET /me (AuthInterceptor adds Bearer)
  ProfileRepositoryImpl->>ProfileStore: saveIf(profile, still this user?)
  ProfileStore-->>ProfileViewModel: profile flow
  AuthTokenStore-->>ProfileViewModel: isSignedIn (mapped by AuthRepositoryImpl)
```

The backend only changes name/photo at sign-in, so `/me` is fetched after login and once each time the profile tab opens.
A rejected `/me` during login signs out again and reports failure; a network, 429 or 5xx failure keeps the login.
The cached profile is shown only while `isSignedIn` is true. Sign out (profile page) clears token and cached profile; Room data stays.

### Token and 401

```mermaid
flowchart LR
  Store[(AuthTokenStore)] --> Interceptor[AuthInterceptor]
  Interceptor -->|/auth/, /artwork-lists/, /artworks/| Plain[send without token]
  Interceptor -->|any stored token| Bearer[send Bearer]
  Bearer -->|401 UNAUTHORIZED| Auth[SessionAuthenticator] --> Refresher[SessionRefresher: one at a time]
  Refresher -->|POST /auth/refresh| New[replaceIf, resend once]
  New --> Store
  Refresher -->|INVALID_REFRESH_TOKEN| Clear[clearIf]
  Bearer -->|401 USER_NOT_FOUND| Gone[save deletion record] --> Clear
  Clear --> Store
  Store -->|session until refreshExpiresAt| Owner[currentUserId] --> SignedIn[isSignedIn: not guest] --> UI[Profile ticket, sign-in sheet]
```

`AuthInterceptor` only adds the token and checks the owner. Besides sign-out and account deletion, only the authenticator and the refresher end a session.
A network error, 429 or 5xx during a refresh keeps the session and reaches the caller as an `IOException`.

### Login session storage

```mermaid
flowchart LR
  Login[AuthRepositoryImpl] -->|AuthSession| Store[AuthTokenStore] --> DS[DataStore]
  DS --> Json[AuthSessionSerializer] --> Enc[AeadSerializer] --> File[(auth_session.json)]
  Aead[AuthSessionAead] --> Enc
  Keyset[(auth_session_keyset prefs)] --> Aead
  Master[Keystore master key] -->|unlocks| Keyset
```

The session is written as a whole; null means signed out. An unreadable file or lost key starts signed out.
If Keystore still fails after one reset, the key lives in memory only and the session ends with the process.
Step-by-step guide: [AUTH_SESSION_STORAGE.md](AUTH_SESSION_STORAGE.md).

### Account deletion

Two promises: nothing brings a deleted account's data back, and a started deletion always gets finished.

```mermaid
flowchart LR
  Req["AccountDeletion.request"] -->|1 save record, 2 close session| Rec[(account_deletions.json)]
  Rec -->|DELETE /me| Server
  Server -->|204 or USER_NOT_FOUND: CLEANUP_PENDING| Rec
  Else[SessionAuthenticator] -->|deleted on another phone| Rec
  Start[process start, foreground, sync worker] --> Local[finishLocalWork]
  Rec --> Local -->|closes the session first| Clean[LocalAccountDataCleaner] --> Data[(Room rows, profile, photo)]
```

A deletion closes the session first and cleans second, so late work can't bring data back:

- **Taps and `/me`** look at the session again inside their own write (`isFromClosedSession`, `ProfileStore.saveIf`).
- **A sync** may still write for its owner after an ordinary sign-out, so the cleaning waits for it (`LibrarySyncExecution.whileNoSync`).

Lock order: deletion lock → sync lock → refresh gate. Whoever holds one may only ask for one further right.
That is why `SessionAuthenticator` only saves a record: a sync may hold its lock while it waits for that request.
`retryPending` runs once per visit to the foreground, as soon as there is internet. There is no delete button or reminder screen yet.

### Share history

```mermaid
flowchart LR
  ShareButton[Share tap: feed / detail] --> NavGraph[MuseumlyNavGraph.onShare]
  NavGraph --> Recorder[ShareHistoryViewModel.record]
  NavGraph --> Host[ShareFlowHost sheet]
  Recorder --> Repo[ArtworkRepository.markShared] --> Room[(shared table)]
  Room --> Profile[ProfileViewModel sharedCount]
  Room --> SharedVM[SharedViewModel] --> Screen[FavoritesScreen reused]
```

Same shape as favorites: one Room row per artwork, re-sharing bumps `sharedAt` so it moves to the top.
`ShareFlowHost` stays artwork-agnostic; recording happens where the `Artwork` is still known.

## Decision log

| date | decision | why | alternatives |
|---|---|---|---|
| 2026-12-28 | An account's tap or `/me` answer is dropped if its session closed before the write; a guest's tap is kept | It could bring deleted data back; a guest's tap must still reach the account during a sign-in | Check only before the write (race) |
| 2026-12-28 | Only the cleaning takes the sync lock, not `DELETE /me` | Late sync answers are covered; other users' syncs don't wait for a slow server | Hold the lock during DELETE too |
| 2026-12-28 | `USER_NOT_FOUND` cleans the phone, a refused refresh does not | A refused refresh also means an ordinary ended login. So a phone opened over an hour after a deletion elsewhere keeps hidden rows | Clean after every refused refresh (loses unsynced edits) |
| 2026-12-28 | The sync worker calls `finishLocalWork` before and after the sync | WorkManager can start the process without a screen | A start-up flag that sync waits for |
| 2026-12-28 | One shared `Aead` for the session and deletion files | Two instances could reset each other's key | One key per file |
| 2026-12-27 | An expired access token is refreshed after a 401, in an OkHttp `Authenticator` (replaces the 2026-11-30 `exp` rule) | The server decides, not the phone's clock; callers notice nothing | Refresh early from `exp` (depends on the clock) |
| 2026-12-27 | One refresh at a time; waiting requests share its result, failures too | A reused refresh token ends the session | Lock only (each waiting request repeats a failed refresh) |
| 2026-12-27 | `RefreshApi` has its own client: no bearer, no authenticator, no silent resend | A refused refresh can't trigger another one | Shared Museumly client (dependency cycle) |
| 2026-12-26 | Local ownership and `isSignedIn` follow the session (`refreshExpiresAt`), not the access token's `exp` | A 1-hour token must not turn an offline user into a guest | Keep the `exp` check (favorites saved as guest rows) |
| 2026-12-25 | Login session in one typed DataStore file, encrypted with `datastore-tink` | The refresh token is long-lived; the official library handles the encryption | Preferences file (plain text); security-crypto (deprecated); own Cipher code |
| 2026-12-25 | Broken Keystore: in-memory key instead of Tink's plain-text keyset | No unlocked key on disk; those few phones sign in again after a restart | Accept Tink's plain-text fallback |
| 2026-12-14 | All lists come from the backend, paged by server position; Cleveland client, rotation and cursors removed | One source, one order, resumable anywhere | Keep provider rotation |
| 2026-12-14 | Real Migration 9→10 and a one-time DataStore cleanup | Old positions are wrong, favorites and shared must survive | Destructive version bump |
| 2026-12-14 | The saved feed position only moves forward | Reopening 2 back and saving what is on screen drifts backwards each session | Always overwrite |
| 2026-12-14 | One load lock per list | The lock covers the network call, so one lock made the feed wait for era fills | One lock for all lists |
| 2026-12-14 | No stored end-of-list flag | It would hide appended works | `list_ends` table |
| 2026-12-14 | Highlights is a feed row only; `sectionId = featured` until a real section loads the work | Membership depends on scroll depth | Filter in Favorites/Shared |
| 2026-11-30 | The expiry rule is `isJwtUsable` in `JwtExpiry.kt`, used only by `isSignedIn` (removed 2026-12-27) | One tested place for the `exp` check | Private function in `AuthRepositoryImpl` |
| 2026-11-30 | `clearIf(token)` compares and removes in one DataStore edit | A concurrent login can't be wiped | Read, compare, then `clear()` (race) |
| 2026-11-30 | Interceptor skips `/met/` like `/auth/` | The feed must never sign the user out | Send everywhere |
| 2026-11-30 | Token always sent; server is the authority, client `exp` check is display only | A wrong clock must not delete a good token | Drop expired tokens in the interceptor; OkHttp `Authenticator` |
| 2026-11-30 | Login fails and signs out if `/me` is rejected; `Failed` still succeeds (replaces the 2026-11-29 rule) | No half-signed-in state, no false success | Always succeed once the token is saved |
| 2026-11-30 | Sign-out row on Profile, no confirmation | Favorites stay on the phone, nothing is lost | Confirm dialog; inside Settings |
| 2026-11-30 | Favorites and Shared live in the outer NavHost, not the tab shell | Opened from Profile coupons, not tabs: full screen like Detail, back returns to Profile | Keep inside MainShell (navbar shown, no tab highlighted) |
| 2026-11-30 | Count a share on button tap, not on send | `ACTION_SEND` can't confirm a send; one call site | Record on `ShareResult.Success` (needs id in `ShareContent`, still not a real send) |
| 2026-11-30 | Shared list reuses favorites state/screen; DB v9 via destructive fallback | Identical behaviour, no second grid to maintain; no real users yet | Own screen copy; real Migration 8→9 |
| 2026-11-29 | Cache `/me` in DataStore (`ProfileStore`, JSON) | Ticket renders offline and without a blank flash; data changes only at sign-in | Fetch on every open (flash, nothing offline); Room table (overkill for one row) |
| 2026-11-29 | `loginWithGoogle` fetches `/me` itself, and a failed `/me` doesn't fail login | Login = token + profile in one place; the user is signed in either way | AuthViewModel calls both (UI knows call order) |
| 2026-11-29 | Clear the cached profile before saving a new token | A failed `/me` must never show the previous account's ticket | Clear only on sign-out (misses 401-then-other-account) |
