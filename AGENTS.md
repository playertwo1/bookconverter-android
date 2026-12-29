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
  ./gradlew spotlessCheck detekt test :app:lintDebug :app:lintRelease assembleDebug :app:assembleRelease -PallowUnsignedRelease=true --stacktrace
  ```
- **Auto-format Kotlin / Gradle files (Spotless + ktlint)**:
  ```bash
  ./gradlew spotlessApply
  ```
- **Install local `pre-push` hook**:
  - Linux / macOS: `./scripts/install-hooks.sh`
  - Windows / PowerShell: `pwsh -File scripts/install-hooks.ps1`

### Notes

- **Gradle wrapper permissions**: `gradlew` is tracked with executable permissions (`100755`) in Git, so `./gradlew` and `./scripts/ci.sh` can be executed directly on fresh Linux and macOS checkouts without running `chmod +x gradlew`.
- **Repository hygiene**: `.github/workflows/repo-hygiene.yml` runs on `push` to `main`, on `pull_request`, and via `workflow_call` as a release gate in `.github/workflows/release.yml`. It rejects tracked `.exe`, `.zip`, `.dll`, and `.docx` files, as well as any tracked file larger than 500 KB unless explicitly listed in `.github/hygiene-allowlist.txt`.
- **Provider API keys**: Both `scripts/ci.sh` and `scripts/ci.ps1` unset `OPENAI_API_KEY`, `ANTHROPIC_API_KEY`, and `GEMINI_API_KEY` by default so `ProviderSpikeTest` is skipped offline. Do not add provider secrets or release keystores to CI workflows.
- **Code Formatting & Static Analysis**: Spotless (`ktlint`, configured via `.editorconfig`) and Detekt (`config/detekt/detekt.yml`, with committed baselines `core/detekt-baseline.xml` and `app/detekt-baseline.xml` for pre-existing findings) run as part of `./scripts/ci.sh`, `scripts/ci.ps1`, and `.github/workflows/ci.yml`. New or modified code must pass both `spotlessCheck` and `detekt` without adding new baseline entries.
- **Android Lint**: `:app:lintDebug` and `:app:lintRelease` must pass with a zero exit code. Do not disable lint rules or suppress lint errors to work around failures.
- **Reports**: Test reports are written to `core/build/reports/tests/` and `app/build/reports/tests/`. Detekt reports are written to `core/build/reports/detekt/` and `app/build/reports/detekt/`. Lint reports are written to `app/build/reports/lint-results-debug.*` and `app/build/reports/lint-results-release.*`.
- **Instrumented tests**: `:app:connectedDebugAndroidTest` requires a connected device or emulator and is intentionally out of scope for CI.

## Release Builds & Signing

Release APK builds (`:app:assembleRelease`) require signing credentials and fail fast if any signing variable is missing or `KEYSTORE_PATH` does not exist:

- `KEYSTORE_PATH` — path to the `.keystore` / `.jks` file
- `KEYSTORE_PASSWORD` — keystore password
- `KEY_ALIAS` — signing key alias
- `KEY_PASSWORD` — signing key password

### Local Release Verification

- **Signed release build**:
  ```bash
  KEYSTORE_PATH=/path/to/release.keystore \
  KEYSTORE_PASSWORD=... \
  KEY_ALIAS=... \
  KEY_PASSWORD=... \
  ./gradlew :app:assembleRelease --stacktrace
  ```
- **Unsigned local verification (debug/R8 check without keystore)**:
  ```bash
  ./gradlew :app:assembleRelease -PallowUnsignedRelease=true --stacktrace
  ```
- **Automated releases**: Pushing a SemVer tag `vX.Y.Z` matching `versionName` in `app/build.gradle.kts` triggers `.github/workflows/release.yml`, which is serialized per tag via `concurrency`. An unprivileged `verify` job validates the tag and runs `./scripts/ci.sh` alongside `.github/workflows/repo-hygiene.yml` without reading signing secrets. After both `verify` and `hygiene` pass, the `sign-and-publish` job runs inside the protected `release` environment (which holds `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD`) to build and verify the signed APK (`bookconverter-<tag>.apk`), generate and verify `SHA256SUMS.txt` (`sha256sum -c SHA256SUMS.txt`), attest build provenance for both assets, and idempotently create or update the GitHub Release.
- **GitHub `release` Environment setup**: Configure the `release` environment in repository Settings → Environments with required reviewers, deployment tag protection (`v[0-9]+.[0-9]+.[0-9]+`), and the four signing secrets (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`) so signing and publishing require explicit approval and only run for release tags.
- **Local checksum verification**: To verify a downloaded release APK against `SHA256SUMS.txt`:
  ```bash
  sha256sum -c SHA256SUMS.txt
  ```

