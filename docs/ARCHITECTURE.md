# Museumly architecture

## Layers

```mermaid
flowchart LR
  app --> presentation --> domain
  app --> data --> domain
```

- **domain**: pure Kotlin. Models (`Artwork`, `UserProfile`) and interfaces (`ArtworkRepository`, `AuthRepository`, `ProfileRepository`, store interfaces).
- **data**: Retrofit APIs (Museumly backend, Cleveland), Room, DataStore stores, repository implementations, Hilt bindings.
- **presentation**: Compose screens + Hilt ViewModels. Screens are stateless (`state`, `onIntent`); ViewModels send one-off `Effect`s for navigation.

## Main flows

### Sign-in and profile

```mermaid
sequenceDiagram
  AuthViewModel->>AuthRepositoryImpl: loginWithGoogle(idToken)
  AuthRepositoryImpl->>Backend: POST /auth/google
  AuthRepositoryImpl->>ProfileRepositoryImpl: clear(), then save token
  AuthRepositoryImpl->>ProfileRepositoryImpl: refresh()
  ProfileRepositoryImpl->>Backend: GET /me (AuthInterceptor adds Bearer)
  ProfileRepositoryImpl->>ProfileStore: save(profile)
  ProfileStore-->>ProfileViewModel: profile flow
  AuthTokenStore-->>ProfileViewModel: isSignedIn flow
```

The backend only changes name/photo at sign-in, so `/me` is fetched after login and once each time the profile tab opens.
The cached profile is shown only while `isSignedIn` is true; a 401 anywhere clears the token (`AuthInterceptor`) and the ticket goes back to "Day ticket".

## Decision log

| date | decision | why | alternatives |
|---|---|---|---|
| 2026-11-29 | Cache `/me` in DataStore (`ProfileStore`, JSON) | Ticket renders offline and without a blank flash; data changes only at sign-in | Fetch on every open (flash, nothing offline); Room table (overkill for one row) |
| 2026-11-29 | `loginWithGoogle` fetches `/me` itself, and a failed `/me` doesn't fail login | Login = token + profile in one place; the user is signed in either way | AuthViewModel calls both (UI knows call order) |
| 2026-11-29 | Clear the cached profile before saving a new token | A failed `/me` must never show the previous account's ticket | Clear only on sign-out (misses 401-then-other-account) |
