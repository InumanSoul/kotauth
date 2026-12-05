# ADR-05: Client Secret — Raw Value Never Stored

**Status:** Accepted

## Decision

`regenerateClientSecret` generates a 32-byte CSPRNG secret, stores only its bcrypt hash, and returns the raw value once. The raw value is passed via a URL query parameter `?newSecret=...` and shown once in the admin UI with a "copy now" warning.

## Consequence

Even a full database dump reveals no usable client secrets. The trade-off is that a lost secret requires regeneration (not recovery).

## Update (2026-12-04)

The raw secret is no longer passed in a `?newSecret=` query parameter, which would reach browser history and access logs. The console now stores it in a short-lived encrypted flash cookie that the application page reads once and clears, then shows the value once with a "copy now" notice. The application page shows only a masked value for the secret, and regenerating asks for confirmation in the page first. The decision itself, hash only and return the raw value once, is unchanged.
