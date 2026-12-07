# Crash reporting in this fork

This fork does **not** send crash reports to the upstream Logistics Sentry project.

The upstream-default DSN has been removed. Crash reporting is therefore inert in normal installations, even if a legacy configuration has `reporting.enabled=true`. The opt-in reporting implementation remains only so a server owner or downstream maintainer can deliberately configure their own Sentry-compatible DSN through `reporting.dsn_override`.

No release workflow uploads symbols, source context, or release metadata to Sentry. No `SENTRY_AUTH_TOKEN` is required or used by CI.

If you see a crash, report it at <https://github.com/bonjinnorenka/logistics/issues> with logs and reproduction steps. Do not report fork crashes upstream.
