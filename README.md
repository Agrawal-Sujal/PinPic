# PinPic (Android)

PinPic helps you stop asking “where was this taken?” by pinning every photo you take or import to an interactive map. Open the map to explore your memories geographically — tap any marker or cluster to view your photos and their time/location.

## Features

- **Interactive Map**: View your pinned photos as markers and clusters on Google Maps with light/dark styling and a bottom gallery sheet for selected clusters.
- **Photo Capture & Import**: Take photos inside the app with CameraX or import existing photos from your device with automatic EXIF GPS and timestamp extraction.
- **Gallery & Visibility**: Browse photos in a gallery grid, inspect metadata, delete photos, and manage visibility (`PUBLIC` / `PRIVATE`).
- **Offline-First Sync**: Local Room database with WorkManager-scheduled delta sync against the Spring Boot backend and direct S3 uploads.
- **Social Discovery**: Search users, view other users' profiles and public maps, and manage your own profile and settings.
- **Auth & Onboarding**: Email/password authentication and Google Sign-In via Credential Manager / Firebase Auth.

## Tech Stack

- **UI**: Jetpack Compose + Material 3 + Navigation 3
- **DI**: Dagger Hilt
- **Local Storage**: Room + DataStore Preferences
- **Networking & Images**: Retrofit + OkHttp + Kotlinx Serialization + Coil
- **Maps & Location**: Google Maps Compose + Play Services Location
- **Camera & Media**: CameraX + AndroidX ExifInterface
- **Background Sync**: WorkManager + Hilt Work

## Screenshots

<img width="717" height="1600" alt="image" src="https://github.com/user-attachments/assets/de0ca358-72fb-471a-b7cc-288f76821a23" />
<img width="717" height="1600" alt="image" src="https://github.com/user-attachments/assets/6ccc236c-db78-476d-9874-b1716c06434b" />
<img width="717" height="1600" alt="image" src="https://github.com/user-attachments/assets/dd060307-983a-42e1-bcf1-a58504adfed5" />
