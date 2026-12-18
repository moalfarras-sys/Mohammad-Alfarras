# Production Guide

This guide is the operating manual for `moalfarras.de`, `admin.moalfarras.de`, MoPlayer Classic, and MoPlayer Pro.

## Product Rules

| Product | Public name | Internal slug | Android project | Download folder |
| --- | --- | --- | --- | --- |
| Classic | MoPlayer | `moplayer` | `apps/moplayer-android` | `apps/web/public/downloads/moplayer` |
| Pro | MoPlayer Pro | `moplayer2` | `apps/moplayer-pro-android` | GitHub Releases via `/mp2` |

Never rename the `moplayer2` slug. Only user-facing copy should say `MoPlayer Pro`.

## Activation Flow

Classic QR links:

```text
https://moalfarras.de/activate?code=MO-XXXX
```

Pro QR links:

```text
https://moalfarras.de/activate?product=moplayer2&code=MO-XXXX
```

Product-aware endpoints:

- `POST /api/app/activation/create`
- `GET /api/app/activation/status`
- `POST /api/app/activation/confirm`
- `POST /api/app/activation/source/test`
- `POST /api/app/activation/source`
- `GET /api/app/activation/source`

All create, confirm, status, source-send, source-pull, and queue reads must filter by product. Classic may read legacy rows where `product_slug` is `null`; Pro must only use `moplayer2`.

## Supabase

Do not infer the active database from this guide's historical project references.
`ckefrnalgnbuaxsuufyx` is the original `moplayer` project, restored and verified
healthy on 2026-11-05. Web/admin use this project and a transaction pooler via
`DATABASE_URL`, with `DATABASE_SSL_CA` from the official Supabase dashboard CA.
The older October reference `xoogchspxkzojhdvlxpf` is not the current repaired
configuration. Verify migration history before applying SQL. Current results live in
[the production audit](_audit/PRODUCTION_AUDIT_2026-11-05.md).

The repository's ordered migrations continue through
`20261105213300_repair_unavailable_project_preview.sql`; file presence does not prove
that a migration is applied in production. Never replay the full migration
history blindly against an unrelated or populated database.

Use the Supabase service key only in server-side environments and local ignored files. Do not commit it.

## Vercel

| Project | Root | Domain |
| --- | --- | --- |
| `mohammad-alfarras` | `apps/web` | `moalfarras.de` |
| `moalfarras-admin` | `apps/admin` | `admin.moalfarras.de` |

Required production env on both projects:

```text
NEXT_PUBLIC_SUPABASE_URL
NEXT_PUBLIC_SUPABASE_ANON_KEY
NEXT_PUBLIC_SUPABASE_PUBLISHABLE_KEY
SUPABASE_SERVICE_ROLE_KEY
SUPABASE_PROJECT_REF
NEXT_PUBLIC_WEB_APP_URL
NEXT_PUBLIC_ADMIN_APP_URL
```

Required only on `mohammad-alfarras`:

```text
MOPLAYER_PROVIDER_ENCRYPTION_KEY
EXPO_PUBLIC_SUPABASE_URL
EXPO_PUBLIC_SUPABASE_KEY
```

Admin auth env must remain configured:

```text
ADMIN_EMAIL
ADMIN_ALLOWLIST
ADMIN_PASSWORD_HASH
ADMIN_SESSION_SECRET
```

## Build And Test

Web:

```powershell
npm --prefix apps/web run typecheck
npm --prefix apps/web run lint
npm --prefix apps/web test
npm --prefix apps/web run build
```

Admin:

```powershell
npm --prefix apps/admin run typecheck
npm --prefix apps/admin run lint
npm --prefix apps/admin run build
```

Android:

```powershell
apps/moplayer-android/gradlew.bat testSideloadDebugUnitTest
apps/moplayer-pro-android/gradlew.bat testDebugUnitTest
```

## APK Publishing

Classic:

```powershell
cd apps/moplayer-android
.\gradlew.bat assembleSideloadRelease -PincludeX86Abis=false
```

Classic 3.3.0 / code 57 is hosted on
[GitHub Releases](https://github.com/moalfarras-sys/Mohammad-alfarras/releases/tag/moplayer-android-3.3.0).
The release carries the universal APK and the two ARM-specific APKs. Before
applying `20261218151846_moplayer_classic_330_release.sql`, download and
verify the three public assets. Apply the migration after
`20261217221304_moplayer_classic_324_release.sql`. Check the live release,
runtime config and download routes after applying it. The shared website
fallback uses the same universal APK.

Use `-PincludeX86Abis=true` only for emulator/debug QA builds. Production Classic
downloads use ARM binaries.

### MoPlayer Pro

```powershell
cd apps/moplayer-pro-android
.\gradlew.bat assembleSideloadRelease -PincludeX86Abis=false
```

For 2.7.14 (code 84), compare the signing certificate against 2.7.13 and
verify an in-place upgrade. Publish the universal and two ARM APKs under
`moplayer-pro-v2.7.14` on GitHub Releases (not marked Latest). Download all three public files
and compare their SHA-256 digests and sizes with the signed local outputs.

Apply `20261216224914_moplayer_pro_2714_release.sql` in one transaction
after `20261216202331_moplayer_pro_2713_release.sql`. Keep the universal
asset in `packages/shared/src/app-releases.ts` synchronized with GitHub.
Verify `/api/app/config?product=moplayer2` and download from `/mp2` on
`https://moalfarras.de`. The downloaded bytes must match the runtime checksum.
Preserve the previous signed files for rollback.

## MoOS publication

The public MoOS pages are `/ar/moos` and `/en/moos`. The MoOS Worker publishes the bilingual installation guides, verification manifest, scripts and download routing. The web app serves these through `moalfarras.de`, and ISO requests redirect to the qualified Cloudflare R2 download URL. Run `npm --prefix apps/web run build:moos-static` and publish the MoOS Worker when changing release files or guides. Check the version on the public landing page and in `/downloads/moos/latest-moos.json`, then verify the ISO byte range, checksum and signature links.

## Browser Verification

Before deploy:

- `/ar/activate`
- `/en/activate`
- `/ar/activate?product=moplayer2`
- `/en/activate?product=moplayer2`
- `/api/app/releases/latest?product=moplayer`
- `/api/app/releases/latest?product=moplayer2`
- `/api/app/download/latest?product=moplayer`
- `/api/app/download/latest?product=moplayer2`
- Admin product switcher for releases, activation requests, devices, source queues, runtime config, and support.

Current visible admin surface is intentionally simplified for production operation:

- Website content, media, pages/SEO, services/projects, offers, and maintenance.
- MoPlayer/MoPlayer Pro runtime, releases, product content, FAQ, and visual assets.
- AI inbox and assistant/automation route health.

Activation/device/license/source/support records may still exist in the database and API layer, but they are not part of the simplified visible admin workflow unless re-enabled deliberately.

After deploy:

- `https://moalfarras.de`
- `https://www.moalfarras.de`
- `https://admin.moalfarras.de`
- Classic QR activation creates and confirms a Classic device.
- Pro QR activation creates and confirms a Pro device.
- Website source delivery reaches the Android app and is acknowledged.

## Clean Repo Rules

- Keep generated output out of git: `.next`, `build`, `.gradle`, `output`, screenshots, dumps, and local env files.
- Keep release APKs only in the public download folders that are intentionally served.
- Do not commit local passwords, Supabase service keys, Vercel tokens, keystores, or `local.properties`.
- If a file looks old, first confirm it is not imported, routed, or referenced by Gradle/Next before deleting it.
