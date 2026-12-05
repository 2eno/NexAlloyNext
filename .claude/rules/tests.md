---
paths:
  - "app/src/test/**/*.kt"
---
# Unit tests
- JVM unit tests in `app/src/test`, run with `./gradlew :app:testDebugUnitTest` (or `./gradlew test`).
- Existing tests cover XposedDexRemapper, PlayUpdateGuard and PatchSource; keep new ones in the matching package.
- Tests must not need a device, root or LSPosed.
