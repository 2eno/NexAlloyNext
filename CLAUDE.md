# NexAlloyNext

LSPosed module (libxposed API 101, root required) that applies patch bundles (`.nxb`) from patch sources to
Android apps. Successor of NexAlloy, plug-in architecture like Morphe. The module itself contains no patches.
Details: README.md, DEVELOPMENT.md.

## Build and test
- Tests: `./gradlew test` (green, about 2.5 min cold; JDK 21, Android SDK 37).
- CI runs `./gradlew testDebugUnitTest` and `:app:assembleDebug` (`.github/workflows/android.yml`).
- Debug APK: `./gradlew :app:assembleDebug`.
- Without a signing.properties the release APK is not built; that is expected.

## Structure
- `app/`: the LSPosed module: `MainHook` (loads bundles into scoped apps), `core/` (bundle manifest, dex remapper),
  `manager/` (bundles, patch sources), `guard/` (Play Store update lock), `updates/`, `ui/` (Compose).
- `patcher/`: patcher API that bundles compile against (PatchBundle, PatchSession, fingerprints, hook helpers).
- `patcher/.../morphe/`: Morphe-compatible fingerprint API layer.
- `build-logic/`: the `nexalloy.bundle` Gradle plugin that builds a `.nxb`.
- `template/`: standalone template for bundles in other repositories (has its own workflow).
- `libs/`: DexKit AAR and sources (flatDir repository). `gradle/libs.versions.toml`: version catalog.

## Hard rules
- Never touch signing: keystores (`*.jks`, `*.keystore`), `signing.properties`, KEYSTORE secrets, release config.
- Do not edit `.github/workflows/` (the agent token cannot push them), `release.yml` or `dependabot.yml`.
- Do not change manifest permissions, `scope.list`, `module.prop` or `java_init.list` without being asked.
- Classes the module ships win over a bundle's copy: keep the patcher API, DexKit and Kotlin stdlib in the module
  (see `app/proguard-rules.pro`); bundles must not declare classes in `io.github.nexalloy` packages.
- Changing `PATCHER_API_VERSION` or the bundle manifest meta-data (`nexalloy.bundle.*`) breaks installed bundles.
- Patches live in the separate repo NexAlloyNext-Patches. Do not add patches here.
- Patch sources run code inside patched apps: never add default sources or download URLs without being asked.
- Dependencies come from the version catalog; no new repositories (settings use FAIL_ON_PROJECT_REPOS).
- Commit `.nxb`, APK or build outputs never; `build/` is ignored.
