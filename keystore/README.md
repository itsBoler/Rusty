# Throwaway debug signing key

`rusty-debug.keystore` is a **debug-only** keystore used so that consecutive CI
builds of `app-debug.apk` share the same signature and can be installed *over* a
previous build (which preserves app data such as the installed toolchain).

- Alias: `androiddebugkey` · store/key password: `android`
- **Not for release.** Do not use for production signing. It is intentionally
  public and contains no secret.
