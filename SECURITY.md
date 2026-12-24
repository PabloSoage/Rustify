# Security

Fixes go into the next release; only the [latest one](https://github.com/PabloSoage/Rustify/releases/latest) is supported.

**Found a problem?** Please report it privately, not in an issue:
[Report a vulnerability](https://github.com/PabloSoage/Rustify/security/advisories/new). Say which version and
platform, what someone could do with it, and how to see it happen. You will be credited in the release notes
unless you would rather not be.

## Checking a download

The updaters inside the app only take a file whose SHA-256 is the one GitHub publishes for it, and on Android
only if it carries Rustify's own signature. To check one by hand:

- **Any file:** compare its SHA-256 with the one shown beside it on the release page.
- **APK:** `apksigner verify --print-certs file.apk`; the certificate's SHA-256 starts with `5ff00c0a` and
  ends with `515c2`, the same in every release.
