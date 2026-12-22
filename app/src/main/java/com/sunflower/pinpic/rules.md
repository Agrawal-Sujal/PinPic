## 1. Project Structure (Layer-First)

```text
com.sunflower.pinpic
│
├── data/
│   ├── remote/
│   │   ├── api/
│   │   │   ├── AuthApi.kt
│   │   │   ├── DeviceApi.kt
│   │   │   ├── PhotoApi.kt
│   │   │   ├── S3Api.kt
│   │   │   ├── SyncApi.kt
│   │   │   └── UserApi.kt
│   │   ├── dto/
│   │   │   ├── AuthDto.kt
│   │   │   ├── DeviceDto.kt
│   │   │   ├── EditProfileDto.kt
│   │   │   ├── SyncDto.kt
│   │   │   ├── UserClusterResponse.kt
│   │   │   ├── UserPhotoResponse.kt
│   │   │   └── UserProfileResponse.kt
│   │   ├── ImageDownloader.kt
│   │   ├── ImageUploader.kt
│   │   └── NetworkUtils.kt
│   │
│   ├── local/
│   │   ├── dao/
│   │   │   ├── PhotoDao.kt
│   │   │   └── SyncOperationDao.kt
│   │   ├── datastore/
│   │   │   └── DataStoreManager.kt
│   │   ├── entity/
│   │   │   ├── ClusterEntity.kt
│   │   │   ├── EntityType.kt
│   │   │   ├── Location.kt
│   │   │   ├── Operations.kt
│   │   │   ├── PhotoEntity.kt
│   │   │   ├── Status.kt
│   │   │   ├── SyncOperationEntity.kt
│   │   │   └── Visibility.kt
│   │   └── AppDatabase.kt
│   │
│   ├── mapper/
│   │   └── PhotoMapper.kt
│   │
│   └── repository/
│       ├── AuthRepositoryImpl.kt
│       ├── DeviceRepositoryImpl.kt
│       ├── LocalPhotoRepository.kt
│       ├── RemotePhotoRepository.kt
│       └── UserRepositoryImpl.kt
│
├── domain/
│   ├── map/
│   │   ├── GeoClusterIndex.kt
│   │   ├── KDTree.kt
│   │   └── MapClusteringSystem.kt
│   ├── model/
│   │   ├── Cluster.kt
│   │   ├── Location.kt
│   │   └── Photo.kt
│   ├── repository/
│   │   ├── AuthRepository.kt
│   │   ├── DeviceRepository.kt
│   │   ├── PhotoRepository.kt
│   │   └── UserRepository.kt
│   └── usecase/
│       ├── GoogleSignInUseCase.kt
│       ├── ImportPhotosUseCase.kt
│       ├── LoginUseCase.kt
│       ├── RegisterUseCase.kt
│       └── SavePhotosUseCase.kt
│
├── worker/
│   ├── SyncScheduler.kt
│   └── SyncWorker.kt
│
├── presentation/
│   ├── common/
│   ├── navigation/
│   │   ├── MainScreen.kt
│   │   ├── NavDisplay.kt
│   │   └── Screens.kt
│   ├── splash/
│   ├── onboarding/
│   ├── auth/
│   │   ├── login/
│   │   ├── signup/
│   │   └── username/
│   ├── map/
│   │   ├── MapScreen.kt
│   │   ├── MapViewModel.kt
│   │   ├── OtherUserMapScreen.kt
│   │   ├── OtherUserMapViewModel.kt
│   │   └── components/
│   ├── gallery/
│   │   ├── GalleryScreen.kt
│   │   ├── GalleryViewModel.kt
│   │   └── components/
│   ├── search/
│   ├── profile/
│   └── settings/
│
├── ui/theme/
│   ├── Color.kt
│   ├── Theme.kt
│   └── Type.kt
│
├── di/
│   ├── AuthModule.kt
│   ├── DataStoreModule.kt
│   ├── DatabaseModule.kt
│   ├── LocationModule.kt
│   ├── NetworkModule.kt
│   └── RepositoryModule.kt
│
├── common/
│   ├── ImageUtils.kt
│   ├── MediaStoreUtils.kt
│   └── Result.kt
│
├── MainActivity.kt
└── PinPicApplication.kt                    # @HiltAndroidApp
```

---

## 2. Tech Stack

| Layer | Technology | Purpose |
|---|---|---|
| UI | Jetpack Compose + Material 3 + Navigation 3 | Declarative UI and type-safe navigation |
| DI | Dagger Hilt | Dependency injection across all layers |
| Local DB | Room | Offline-first photo, cluster, and sync operation storage |
| Preferences | DataStore Preferences | Auth/session tokens and app preferences |
| Networking | Retrofit + OkHttp + Kotlinx Serialization | REST API calls and JSON serialization |
| Async state | Kotlin Coroutines + StateFlow | Reactive state exposed from ViewModel to UI |
| One-time events | Channel / SharedFlow | Navigation, snackbars, toasts (non-persisted state) |
| Background sync | WorkManager + Hilt Work | Periodic & triggered cloud synchronization |
| Maps & Location | Google Maps Compose + Play Services Location | Interactive map rendering and device location |
| Camera & Media | CameraX + AndroidX ExifInterface | In-app capture and EXIF GPS/date extraction |
| Auth | Firebase Auth + Credential Manager (Google ID) | Sign-in and authentication |
| Image loading | Coil | Compose-native image loading |

---

## 3. Naming Conventions

### Files & Classes

| Type | Convention | Example |
|---|---|---|
| ViewModel | `<Feature>ViewModel` | `MapViewModel.kt` |
| UI State | `<Feature>UiState` | `AuthUiState.kt` |
| UI Event | `<Feature>UiEvent` | `AuthUiEvent.kt` |
| Side Effect | `<Feature>SideEffect` | `SplashSideEffect.kt` |
| Screen composable | `<Feature>Screen` | `MapScreen.kt` |
| Reusable composable | Noun, PascalCase | `PhotoMapMarker.kt`, `LogoHeader.kt` |
| UseCase | `<Verb><Noun>UseCase` | `ImportPhotosUseCase.kt` |
| Repository interface | `<Feature>Repository` | `PhotoRepository.kt` |
| Repository impl | `<Feature>RepositoryImpl` / `<Scope><Feature>Repository` | `UserRepositoryImpl.kt`, `LocalPhotoRepository.kt` |
| DTO (network model) | `<Noun>Dto` / `<Action>Response` | `SyncDto.kt`, `UserPhotoResponse.kt` |
| Entity (DB model) | `<Noun>Entity` | `PhotoEntity.kt`, `ClusterEntity.kt` |
| Domain model | Plain noun, no suffix | `Photo.kt`, `Cluster.kt` |
| Mapper | `<Noun>Mapper` | `PhotoMapper.kt` |
| Worker | `<Task>Worker` | `SyncWorker.kt` |
| Hilt module | `<Concern>Module` | `NetworkModule.kt` |
| API interface | `<Feature>Api` | `SyncApi.kt`, `PhotoApi.kt` |
| DAO | `<Noun>Dao` | `PhotoDao.kt` |

### Variables & Functions

| Type | Convention | Example |
|---|---|---|
| Private mutable state | `_camelCase` (underscore prefix) | `_uiState`, `_sideEffect` |
| Public exposed state | `camelCase` (no underscore) | `uiState`, `sideEffect` |
| Composable functions | PascalCase (they act as types) | `MapScreen()`, `GalleryScreen()` |
| Regular functions | camelCase, verb-first | `loadPhotos()`, `onMarkerClicked()` |
| Event handler params in Composables | `on<Action>` | `onMarkerClick`, `onQueryChange` |
| Boolean variables | `is`/`has`/`should` prefix | `isLoading`, `hasError`, `shouldRetry` |
| Constants | `UPPER_SNAKE_CASE` | `const val DEFAULT_ZOOM_LEVEL = 12f` |
| UseCase invocation | `operator fun invoke(...)` so it's called like a function | `importPhotosUseCase(uris)` |

### Package naming
All lowercase, no underscores.

---

## 4. Interaction Flow

### Step-by-step: UI → ViewModel

The UI never touches business logic directly. It only:
1. Collects `uiState` as Compose state
2. Sends `UiEvent`s through a single `onEvent()` function (or ViewModel callbacks)

### Step-by-step: ViewModel → UseCase → Repository

ViewModel receives the event, launches a coroutine in `viewModelScope`, delegates to a UseCase (or Repository directly if there's no business logic to isolate), and updates `_uiState`.

UseCase combines Repository calls and applies business rules — stays pure Kotlin where possible.

Repository interface (domain layer) hides *where* data comes from; repository implementation (data layer) performs the actual fetch/persistence + mapping.

### Rules of thumb

- **UI → ViewModel:** prefer `UiEvent` sealing for multi-action screens.
- **ViewModel → UseCase:** skip UseCase only when the operation is a single unmodified Repository call with no business logic.
- **UseCase → Repository:** UseCase depends on the Repository *interface*, never the impl — enables easy testing with fakes/mocks.
- **State flows one way up:** ViewModel → UI via `StateFlow`. UI never mutates state directly, only triggers events.
- **One-time actions (navigation, snackbar) never live in `UiState`** — use a `Channel`/`SharedFlow`-based `SideEffect` instead, to avoid re-triggering on recomposition/rotation.
- Navigation uses Navigation 3 (`NavDisplay`).
