# AGENTS.md

Instructions for contributors and coding agents working on `bookconverter-android`.

## Toolchain Prerequisites

Local builds and CI (`.github/workflows/ci.yml`) require the following toolchain versions:

- **JDK**: 17 (`core/build.gradle.kts` uses `jvmToolchain(17)`; `app/build.gradle.kts` targets Java 17)
- **Gradle**: 9.3.1 via the repository wrapper (`./gradlew` / `.\gradlew.bat` — never use a system-installed Gradle)
- **Android Gradle Plugin (AGP)**: 9.1.1 (`gradle/libs.versions.toml`)
- **Kotlin**: 2.2.10 (`gradle/libs.versions.toml`)
- **Android SDK Platform**: `platforms;android-36` (`compileSdk = 36`, `targetSdk = 36`, `minSdk = 34`)
- **CMake**: `cmake;3.22.1` (used by `app/src/main/cpp/CMakeLists.txt` to build `mobi_jni`)
- **NDK (Side by side)**: `ndk;28.2.13676358` (pinned via `ndkVersion = "28.2.13676358"` in `app/build.gradle.kts`)

To install the required Android SDK packages via `sdkmanager`:

```bash
sdkmanager --install "platforms;android-36" "cmake;3.22.1" "ndk;28.2.13676358"
```

## Local Verification & CI Commands

Always run the full CI check before pushing changes. These commands match `.github/workflows/ci.yml`:

- **Linux / macOS (Bash)**:
  ```bash
  ./scripts/ci.sh
  ```
- **Windows / cross-platform (PowerShell)**:
  ```powershell
  pwsh -File scripts/ci.ps1
  ```
- **Direct Gradle command**:
  ```bash
  ./gradlew test :app:lintDebug assembleDebug --stacktrace
  ```

### Notes

- **Provider API keys**: Both `scripts/ci.sh` and `scripts/ci.ps1` unset `OPENAI_API_KEY`, `ANTHROPIC_API_KEY`, and `GEMINI_API_KEY` by default so `ProviderSpikeTest` is skipped offline. Do not add provider secrets or release keystores to CI workflows.
- **Android Lint**: `:app:lintDebug` must pass with a zero exit code. Do not disable lint rules or suppress lint errors to work around failures.
- **Reports**: Test reports are written to `core/build/reports/tests/` and `app/build/reports/tests/`. Debug lint reports are written to `app/build/reports/lint-results-debug.*`.
- **Instrumented tests**: `:app:connectedDebugAndroidTest` requires a connected device or emulator and is intentionally out of scope for CI.
