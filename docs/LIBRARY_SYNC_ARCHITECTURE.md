# Museumly · Library sync architecture

**Branch** `feature/librarySync` · **Base** `main@c31c4f4` · **Implementation reviewed** `6f630cc`

This guide covers the Android changes for favorites and share history across all 19 commits on this branch. For the rest of Museumly, see the [app architecture](ARCHITECTURE.md).

**The central decision is to save the user's intent in Room first.** WorkManager saves the request to synchronize. A favorite appears locally while offline, and a later worker can recover the edit by reading the database. Replacing a scheduled request leaves the underlying edits intact.

> **Upgrade warning.** This branch changes Room from v10 to v11. The current v10 → v11 path rebuilds the database and discards local rows. A signed-in user can recover library data already on the server. Local-only favorites and share history cannot be restored by sync. See [Upgrade behavior](#upgrade-behavior) before rollout.

[Flow](#one-edit-from-tap-to-screen) · [Code map](#code-map) · [Ownership](#who-owns-a-row) · [Scheduling](#why-two-workers) · [Network protocol](#push-then-pull) · [Failures](#failure-and-recovery) · [Verification](#how-to-verify-the-design)

## One edit from tap to screen

Alice favorites artwork A while offline. Room commits a `PENDING_ADD` row under her account. The UI can show A immediately. She favorites B one second later. The second request resets the wait, while **both** rows remain pending. Once the delay and connectivity conditions are met, a worker can upload A and B together.

```mermaid
flowchart TD
    Edit["Favorite, unfavorite, share or re-share"] --> Write["Commit local change in Room"]
    Write --> UI["Room Flows update the visible library"]
    Write -->|Account edit| Later["requestAfterChange · 2 s minimum"]
    Write -->|Guest addition| Guest["Keep local until sign-in"]
    Guest --> Transfer["Transfer guest rows in Room"]
    Transfer -->|Late addition across login| Later
    Login["Successful login"] --> Now["requestNow · no added delay"]
    Foreground["Signed-in process enters foreground"] --> Now
    Now --> Request["Unique request worker · REPLACE · connected"]
    Later --> Request
    Request -->|Enqueue and await acceptance| Worker["Independent sync worker · connected"]
    Worker --> Lock["Acquire the shared mutex"]
    Lock --> Owner{"Usable owner?"}
    Owner -->|No| Stop["Finish without a library request"]
    Owner -->|Yes| Prepare["Capture owner and merge guest rows"]
    Prepare --> Queue{"Pending changes?"}
    Queue -->|Yes| Post["POST /me/library/changes"]
    Post --> Ack["Acknowledge batch in Room"]
    Ack -->|Read again if below limit| Queue
    Ack -->|Empty after batch 10| Pull
    Ack -->|Still pending after batch 10| Retry["Retry with backoff"]
    Queue -->|No| Pull["GET /me/library with version if known"]
    Pull -->|304| Done["Keep local snapshot"]
    Pull -->|200| Merge["Validate and reconcile rows plus version atomically"]
    Merge --> UI
```

The diagram shows the normal path and the push limit. Every exit from `withLock` releases the mutex. [Failure and recovery](#failure-and-recovery) covers network errors, cancellation and account changes.

## Code map

The app wires Android lifecycle events to domain interfaces. The data module implements those interfaces, persists state and performs network work. Existing presentation code observes Room-backed repository flows.

| Question | Start here | Responsibility |
|---|---|---|
| What can request a sync? | [LibrarySyncScheduler](../domain/src/main/java/com/kg/museumly/domain/LibrarySyncScheduler.kt) and [GuestTransfer](../domain/src/main/java/com/kg/museumly/domain/GuestTransfer.kt) | Pure Kotlin contracts for scheduling and local hand-over. |
| What starts at app launch? | [Museumly](../app/src/main/java/com/kg/museumly/MuseumlyApplication.kt) and [ForegroundSyncObserver](../app/src/main/java/com/kg/museumly/ForegroundSyncObserver.kt) | Start guest observation, register for process starts and supply the Hilt worker factory. |
| Where does a change become durable? | [ArtworkRepositoryImpl](../data/src/main/java/com/kg/museumly/data/ArtworkRepositoryImpl.kt) and [AuthRepositoryImpl](../data/src/main/java/com/kg/museumly/data/AuthRepositoryImpl.kt) | Commit edits and decide when a login has succeeded. |
| How does Hilt connect the layers? | [RepositoryModule](../data/src/main/java/com/kg/museumly/data/di/RepositoryModule.kt), [DatabaseModule](../data/src/main/java/com/kg/museumly/data/di/DatabaseModule.kt) and [NetworkModule](../data/src/main/java/com/kg/museumly/data/di/NetworkModule.kt) | Bind interfaces and provide Room DAOs and the authenticated library API. |
| What controls timing? | [Scheduler](../data/src/main/java/com/kg/museumly/data/sync/WorkManagerLibrarySyncScheduler.kt), [request worker](../data/src/main/java/com/kg/museumly/data/sync/LibrarySyncRequestWorker.kt) and [sync worker](../data/src/main/java/com/kg/museumly/data/sync/LibrarySyncWorker.kt) | Combine bursts, dispatch independently and translate results. |
| What prevents overlapping runs? | [LibrarySyncExecution](../data/src/main/java/com/kg/museumly/data/sync/LibrarySyncExecution.kt) | Hold one process-wide mutex over the complete sync. |
| Where do the merge rules live? | [FavoritesAndSharesSyncer](../data/src/main/java/com/kg/museumly/data/sync/FavoritesAndSharesSyncer.kt) and [FavoritesAndSharesDao](../data/src/main/java/com/kg/museumly/data/local/sync/FavoritesAndSharesDao.kt) | Capture the owner, push pending rows, fetch a snapshot and reconcile. |

## Who owns a row?

### Data model

| Table | Key | Meaning |
|---|---|---|
| `favorites` | `(owner, artworkId)` | Latest favorite intent and `favoritedAt`. A pending removal stays hidden until acknowledged. |
| `shares` | `(owner, artworkId)` | Latest share and `sharedAt`. Re-sharing updates the row. There is no removal operation. |
| `library_sync` | `owner` | Last complete library version known locally for that account. |
| `artworks` and `artwork_details` | Artwork ID, e.g. `met:1` | Shared metadata. Each library can reference the same work, with different timestamps. |

### How a signed-in favorite changes state

```text
absent ──favorite──▶ PENDING_ADD ──accepted──▶ SYNCED
                        │                        │
                        └───── unfavorite ───────┘
                                   ▼
                            PENDING_REMOVE ──accepted──▶ absent
                                   │
                              favorite again
                                   ▼
                              PENDING_ADD
```

A pending row is a queue entry. Repeated edits overwrite the latest intent for that owner and artwork. Even an unacknowledged add might already have reached the server, so a signed-in unfavorite keeps a removal pending. A guest unfavorite deletes the local row. [FavoritesDao](../data/src/main/java/com/kg/museumly/data/local/favorites/FavoritesDao.kt) filters pending removals out of the UI. [SharesDao](../data/src/main/java/com/kg/museumly/data/local/shares/SharesDao.kt) keeps one share per owner and artwork.

### Account selection and guest hand-over

[CurrentUserId](../data/src/main/java/com/kg/museumly/data/local/CurrentUserId.kt) follows the stored login session. No session, or one past `refreshExpiresAt`, selects the guest owner `""`. A timer switches to guest at that deadline even if storage emits nothing. Access token expiry does not change the owner. `isSignedIn` is derived from the same flow. The syncer still reads the owner again under Room's write lock, because the account can change after the foreground check.

1. The repository uses `flatMapLatest` to switch visible rows when the active owner changes. Signing out leaves account rows on disk for the next sign-in.
2. `observeSignIns()` watches owner changes even offline. `prepareOwner()` rechecks the expected account under Room's write lock. Guest additions win over prior account state, including a pending removal. The larger timestamp is kept for ordering in case the device clock moved backward.
3. The transfer upserts both lists as pending additions and deletes guest rows in the same transaction. Sync startup runs the same preparation. If a guest tap commits after the original hand-over, `requestSyncAfterWrite()` transfers again, checks the user and schedules a follow-up.
4. [AuthInterceptor](../data/src/main/java/com/kg/museumly/data/remote/museumly/AuthInterceptor.kt) compares the local `ExpectedOwner` tag with the token used for each library request. A mismatch stops dispatch. If Alice switches to Bob during a GET, the response still applies to Alice. It does not look at expiry: an expired token is sent, and after a 401 `SessionAuthenticator` refreshes the session and resends the request once.

**Timing detail.** Saving the token can start local guest transfer before profile refresh finishes. The login path waits for the rejection check before scheduling network work. A rejected profile signs the user out. A temporary refresh failure keeps the token and requests sync.

### Upgrade behavior

[Room v11](../data/schemas/com.kg.museumly.data.local.MuseumDatabase/11.json) replaces the old `shared` table with `shares` and introduces owner keys, pending states and per-owner versions. The automatic scheduling work keeps schema v11 intact.

[DatabaseModule](../data/src/main/java/com/kg/museumly/data/di/DatabaseModule.kt) registers `MIGRATION_9_10` and enables destructive fallback. There is no registered 10 → 11 migration. [MigrationTest](../data/src/test/java/com/kg/museumly/data/local/MigrationTest.kt) explicitly expects empty tables after that upgrade. **Before distributing to users who need their v10 library, decide how to preserve and assign ownership to the old rows.** The old records have no account key.

## Why two workers?

Three events use one scheduler. Neither scrolling nor a Room collector triggers network work.

| Trigger | Decision in code | Request |
|---|---|---|
| Process `onStart` | Read `authRepository.isSignedIn.first()` once. Skip guests. | `requestNow()` |
| Google login | Call immediately before `return true`, after the rejected-profile branch. | `requestNow()` |
| Favorite, removal, share or re-share | Use the transaction result. Missing art, zero updated rows, rollback and local-only guest edits produce no request. | `requestAfterChange()` |

**One-time setup.** In [MuseumlyApplication.kt](../app/src/main/java/com/kg/museumly/MuseumlyApplication.kt), the guest collector runs in the IO application scope. Registration with `ProcessLifecycleOwner` runs separately on the main thread. Placing registration after the long-lived collector inside the same coroutine would leave it waiting indefinitely.

`Configuration.Provider` supplies the injected `HiltWorkerFactory` through a getter. The [manifest](../app/src/main/AndroidManifest.xml) removes only `WorkManagerInitializer` from AndroidX Startup. It keeps `ProcessLifecycleInitializer` so the foreground trigger works. Hilt supplies the shared execution object when WorkManager provides the Android context and worker parameters.

### From an edit to a scheduled request

In `ArtworkRepositoryImpl.setFavorite()`, Room returns the number of rows updated by a removal. Only a positive count requests work. This shortened excerpt shows how the transaction returns that decision to the caller.

```kotlin
// Signed-in unfavorite path, with the other branches omitted
val changed = database.withTransaction {
    if (artworkDao.byId(id) == null) return@withTransaction false
    favoritesDao.markPendingRemove(owner, id, nextChangeTime(owner)) > 0
}

if (changed) {
    requestSyncAfterWrite(owner)
}
```

The scheduler obtains WorkManager when requested. It applies the same name to both delay choices.

```kotlin
val request = OneTimeWorkRequestBuilder<LibrarySyncRequestWorker>()
    .setConstraints(constraints)
    .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
    .build()

val workManager = WorkManager.getInstance(context)
workManager.enqueueUniqueWork(
    WORK_NAME,
    ExistingWorkPolicy.REPLACE,
    request
)
```

`WORK_NAME` is `library-sync-request`. The latest request replaces unfinished work with that name. A tap at 0 s and a tap at 1 s move the earliest dispatch to 3 s. A foreground request can shorten the wait. A later edit can delay an immediate request that has yet to run. Both workers require `NetworkType.CONNECTED`. Actual start times depend on Android.

### Two different successes

```kotlin
// LibrarySyncRequestWorker
workManager.enqueue(syncRequest).await()
```

The request worker reports success once WorkManager accepts the independent job. A successful enqueue says nothing about whether the server received a change. The sync worker maps the outcome of `execution.sync()` to a WorkManager result.

```kotlin
// LibrarySyncExecution, shared through @Singleton
private val mutex: Mutex = Mutex()

suspend fun sync(): SyncResult {
    return mutex.withLock {
        syncer.sync()
    }
}
```

One mutex serializes network runs within this process. Ordinary Room edits never acquire it. A coroutine cancelled while waiting exits without entering the syncer. Leaving the protected block releases the lock even on cancellation. Cleaning up a deleted account takes the same mutex through `whileNoSync`, see [Account deletion](ARCHITECTURE.md#account-deletion).

```mermaid
sequenceDiagram
    participant User
    participant DB as Room
    participant A as Sync A
    participant B as Sync B
    participant API as Backend
    A->>API: POST favorite A
    API-->>A: Accepted
    A->>API: GET snapshot
    User->>DB: Commit favorite B as pending
    Note over DB,B: A new request dispatches sync B
    B->>B: Wait for the shared mutex
    API-->>A: Snapshot contains only A
    A->>DB: Reconcile A and preserve pending B
    Note over A,B: A releases the mutex and B acquires it
    B->>DB: Read pending B
    B->>API: POST favorite B
    API-->>B: Accepted
    B->>API: Conditional GET
    API-->>B: Updated snapshot
    B->>DB: Reconcile and save version
```

| Choice considered | Effect on this sequence |
|---|---|
| `KEEP` on a unique network worker | A tap during GET can lose its follow-up because A is still active. |
| `REPLACE` on the network worker | Another tap can cancel a POST or GET in progress. |
| `APPEND` or `APPEND_OR_REPLACE` | Rapid requests can queue separately. A child already linked to a parent can inherit a later failure. |
| **Replace the request, dispatch independent syncs** | Combines taps before dispatch and leaves A running. Already dispatched jobs and retries can cause extra conditional GETs. |

## Push then pull

[LibraryApi](../data/src/main/java/com/kg/museumly/data/remote/museumly/LibraryApi.kt) defines the endpoints. [LibraryDtos](../data/src/main/java/com/kg/museumly/data/remote/museumly/LibraryDtos.kt) defines the payload. WorkManager input contains no edits, account IDs, artwork IDs or tokens.

### 1. Read and upload pending rows

`prepareOwner()` captures one account for the entire run. A guest finishes without a network call. For a signed-in owner, `pendingChanges()` combines favorites and shares using `UNION ALL`, orders by timestamp, artwork ID and kind, and reads at most 100 changes per POST.

A favorite of `met:1` becomes the following request body for `POST /me/library/changes`.

```json
{
  "changes": [
    { "kind": "favorite", "op": "add", "source": "met", "sourceId": "1" }
  ]
}
```

On HTTP 200, the syncer applies acknowledgements and updates the version in one transaction. It reads the queue again to pick up edits made during the POST. After ten batches, it pulls if the queue is empty and returns `RETRY` if anything remains.

### 2. Keep an older response from confirming a newer edit

The repository assigns a timestamp above the owner's latest pending timestamp even if the clock goes backward. Room confirms a favorite only when the stored state and timestamp still match the submitted edit.

```sql
UPDATE favorites SET state = 'SYNCED'
WHERE owner = :owner AND artworkId = :id
  AND state = 'PENDING_ADD' AND favoritedAt = :at
```

If a user removes and re-adds A while its POST is in flight, the old timestamp no longer matches. The new add stays pending. Accepted removals use a conditional delete. Re-shares have the same timestamp protection.

**Rejection is a distinct case.** The server returns indexes into the submitted batch. For rejected entries, the current code deletes by owner and artwork ID without a timestamp condition. A newer edit to that same rejected item could be discarded. An HTTP 400 for the entire request leaves the pending rows in place.

### 3. Ask for a complete snapshot only when needed

The stored version represents the last complete account library. A POST advances it only if the server reports the very next version.

```sql
UPDATE library_sync SET version = :version
WHERE owner = :owner AND version = :version - 1
```

Suppose the phone knows version 7. A POST returning 8 can advance the local version to 8. A POST returning 10 leaves it at 7 because changes 8 and 9 might belong to another device. With no previous version, the first pull sends no validator.

```kotlin
val etag = syncDao.version(owner)?.let { "\"$it\"" }
val response = api.getLibrary(ExpectedOwner(owner), etag)
```

The value for version 7 is `If-None-Match: "7"`. The code derives the quoted value from the stored version. A 304 finishes without reconciling. A 200 supplies favorites, shares, their server times, artwork metadata and the new version.

### 4. Merge in one Room transaction

The syncer validates both lists before writing. Negative versions, blank IDs or sections, duplicate artwork keys within one list and invalid timestamps reject the snapshot. It reads the owner's rows again **after GET**, under Room's write lock.

| Local row when the response arrives | Present on server | Missing on server |
|---|---|---|
| Absent | Insert as `SYNCED` | Leave absent |
| `SYNCED` | Refresh from server | Delete the synced row |
| `PENDING_ADD` or `PENDING_REMOVE` | Keep local intent | Keep local intent |

The same transaction saves the version. If writing the version fails, the row changes roll back too. Room-backed flows deliver the result to the UI.

[ArtworkDao](../data/src/main/java/com/kg/museumly/data/local/ArtworkDao.kt) inserts missing artwork with `IGNORE`, preserving measured aspect ratios and feed placements. The library can update a section explicitly. [ArtworkDetailDao](../data/src/main/java/com/kg/museumly/data/local/detail/ArtworkDetailDao.kt) refreshes details. A work opened from detail before any feed page loads is cached under `featured` until a real section is known, so it can immediately appear in All.

## Failure and recovery

| Outcome | Worker behavior | What happens to local intent |
|---|---|---|
| Successful merge or 304 | `success()` | The run finishes. Concurrent edits can still be pending. |
| Guest, HTTP 401 that a refresh could not fix, or owner mismatch before dispatch | `success()` | Stop this run. A later valid session can process remaining rows. |
| I/O error, HTTP 5xx or more pending rows after ten batches | `retry()` | Exponential backoff starting at 30 seconds, then approximately 60 and 120 seconds. |
| Other unexpected HTTP status, including 400 or 429, invalid snapshot or caught SQLite error during reconciliation | `failure()` | This job ends. A later independent request can run. |
| Cancellation | Propagates through the coroutine | Release the mutex. Room retains committed changes. |

**Recovery boundary.** Room commit and WorkManager enqueue are separate writes. If the process exits between them, or the scheduler's asynchronous enqueue fails, the pending rows remain. A later foreground entry, successful login or edit can trigger another run. There is no periodic polling, expedited request or foreground service.

## How to verify the design

In a debug build, follow the tags `LibrarySyncScheduler`, `LibrarySyncRequest` and `LibrarySyncWorker` in that order. The first reports the request reason and delay, the second reports dispatch, and the third reports the attempt and outcome. The `FavoritesAndShares` tag includes HTTP 304 and error messages. An enqueue confirmation alone cannot establish that a POST took place.

### Checks from the Android repository root

```powershell
.\gradlew.bat test assembleDebug
git diff --check
git diff --check main
```

| Behavior to inspect | Executable examples |
|---|---|
| Foreground and login gates | [ForegroundSyncObserverTest](../app/src/test/java/com/kg/museumly/app/ForegroundSyncObserverTest.kt), [AuthRepositoryImplTest](../data/src/test/java/com/kg/museumly/data/AuthRepositoryImplTest.kt) |
| Committed writes, rollback and a late guest tap | [ArtworkRepositoryImplTest](../data/src/test/java/com/kg/museumly/data/ArtworkRepositoryImplTest.kt) |
| Owner isolation, version gaps, conditional updates, cancelled GET and rollback | [FavoritesAndSharesSyncerTest](../data/src/test/java/com/kg/museumly/data/FavoritesAndSharesSyncerTest.kt), [LibraryApiTest](../data/src/test/java/com/kg/museumly/data/remote/museumly/LibraryApiTest.kt) |
| Delays, enqueue confirmation, mutex cancellation and result mapping | [Scheduler test](../data/src/test/java/com/kg/museumly/data/WorkManagerLibrarySyncSchedulerTest.kt), [request worker test](../data/src/test/java/com/kg/museumly/data/LibrarySyncRequestWorkerTest.kt), [execution test](../data/src/test/java/com/kg/museumly/data/LibrarySyncExecutionTest.kt), [sync worker test](../data/src/test/java/com/kg/museumly/data/LibrarySyncWorkerTest.kt) |
| Tap through reconciliation, follow-up during GET and recovery after a failed run | [LibrarySyncIntegrationTest](../data/src/test/java/com/kg/museumly/data/LibrarySyncIntegrationTest.kt) |

The integration tests use Robolectric API 29, the WorkManager test driver, an in-memory Room database, a shared test worker factory and a fake library API. The debug build also verifies generated Hilt bindings. A real device and the deployed backend are still needed to verify OS scheduling, process restart, offline recovery and cross-device restoration.
