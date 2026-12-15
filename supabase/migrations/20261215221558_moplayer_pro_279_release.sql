-- Publish only after the signed GitHub release assets have been verified publicly.
-- Apply atomically; old releases/assets remain available for rollback.
insert into public.app_releases
(product_slug,slug,version_name,version_code,release_notes,compatibility_notes,published_at,is_published)
values ('moplayer2','moplayer2-2.7.9','2.7.9',79,'MoPlayer Pro 2.7.9 improves library startup recovery, shows item counts for live TV, movie and series groups, and adds a compact refresh indicator. Movie titles are cleaner, channels without logos show initials, and the home screen has updated themes and weather effects.',
'Android 6.0+ / Android TV; ARM 32-bit and 64-bit. Universal APK recommended.','2026-12-15T22:15:58Z',
not exists(select 1 from public.app_releases where product_slug='moplayer2' and is_published and version_code>79))
on conflict(slug) do update set release_notes=excluded.release_notes,compatibility_notes=excluded.compatibility_notes,
version_code=excluded.version_code,version_name=excluded.version_name,is_published=excluded.is_published,updated_at=now();

insert into public.app_release_assets
(release_id,asset_type,label,abi,external_url,mime_type,file_size_bytes,checksum_sha256,is_primary)
select id,'apk','MoPlayer Pro Android TV APK','universal','https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.9/app-universal-release.apk','application/vnd.android.package-archive',56000387,'38a68bff464be646d3047a729beb081ca33f6db7c852c8f8cc203ca04277b8f6',true
from public.app_releases r where r.slug='moplayer2-2.7.9'
and not exists(select 1 from public.app_release_assets a where a.release_id=r.id and a.abi='universal');
update public.app_release_assets a set external_url='https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.9/app-universal-release.apk',storage_bucket=null,storage_path=null,
file_size_bytes=56000387,checksum_sha256='38a68bff464be646d3047a729beb081ca33f6db7c852c8f8cc203ca04277b8f6',is_primary=true
from public.app_releases r where r.id=a.release_id and r.slug='moplayer2-2.7.9' and a.abi='universal';

insert into public.app_release_assets
(release_id,asset_type,label,abi,external_url,mime_type,file_size_bytes,checksum_sha256,is_primary)
select id,'apk','MoPlayer Pro Android TV APK','arm64-v8a','https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.9/app-arm64-v8a-release.apk','application/vnd.android.package-archive',34569015,'59415073f15f6b691a96b7a1c2ab2ff342a83fb1d1661d1d51a14e748da365f3',false
from public.app_releases r where r.slug='moplayer2-2.7.9'
and not exists(select 1 from public.app_release_assets a where a.release_id=r.id and a.abi='arm64-v8a');
update public.app_release_assets a set external_url='https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.9/app-arm64-v8a-release.apk',storage_bucket=null,storage_path=null,
file_size_bytes=34569015,checksum_sha256='59415073f15f6b691a96b7a1c2ab2ff342a83fb1d1661d1d51a14e748da365f3',is_primary=false
from public.app_releases r where r.id=a.release_id and r.slug='moplayer2-2.7.9' and a.abi='arm64-v8a';

insert into public.app_release_assets
(release_id,asset_type,label,abi,external_url,mime_type,file_size_bytes,checksum_sha256,is_primary)
select id,'apk','MoPlayer Pro Android TV APK','armeabi-v7a','https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.9/app-armeabi-v7a-release.apk','application/vnd.android.package-archive',30847931,'5e7984a738d65c778f02295c0719ebb6ef60fc07c47759571c9071e05ccb3619',false
from public.app_releases r where r.slug='moplayer2-2.7.9'
and not exists(select 1 from public.app_release_assets a where a.release_id=r.id and a.abi='armeabi-v7a');
update public.app_release_assets a set external_url='https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.9/app-armeabi-v7a-release.apk',storage_bucket=null,storage_path=null,
file_size_bytes=30847931,checksum_sha256='5e7984a738d65c778f02295c0719ebb6ef60fc07c47759571c9071e05ccb3619',is_primary=false
from public.app_releases r where r.id=a.release_id and r.slug='moplayer2-2.7.9' and a.abi='armeabi-v7a';


update public.app_releases set is_published=false,updated_at=now()
where product_slug='moplayer2' and version_code<79 and is_published
and exists(select 1 from public.app_releases where slug='moplayer2-2.7.9' and is_published);

insert into public.app_settings(key,value,description,updated_at)
values('moplayer2_public_config','{"latestVersionCode": 79, "latestVersionName": "2.7.9", "update": {"latestVersionCode": 79, "latestVersionName": "2.7.9", "downloadUrl": "/api/app/download/latest?product=moplayer2", "apkSizeBytes": 56000387, "checksumSha256": "38a68bff464be646d3047a729beb081ca33f6db7c852c8f8cc203ca04277b8f6", "releaseNotes": "MoPlayer Pro 2.7.9 improves library startup recovery, shows item counts for live TV, movie and series groups, and adds a compact refresh indicator. Movie titles are cleaner, channels without logos show initials, and the home screen has updated themes and weather effects."}}'::jsonb,'Public app runtime configuration.',now())
on conflict(key) do update set
value=coalesce(app_settings.value,'{}'::jsonb)||'{"latestVersionCode": 79, "latestVersionName": "2.7.9"}'::jsonb||jsonb_build_object('update',coalesce(app_settings.value->'update','{}'::jsonb)||'{"latestVersionCode": 79, "latestVersionName": "2.7.9", "downloadUrl": "/api/app/download/latest?product=moplayer2", "apkSizeBytes": 56000387, "checksumSha256": "38a68bff464be646d3047a729beb081ca33f6db7c852c8f8cc203ca04277b8f6", "releaseNotes": "MoPlayer Pro 2.7.9 improves library startup recovery, shows item counts for live TV, movie and series groups, and adds a compact refresh indicator. Movie titles are cleaner, channels without logos show initials, and the home screen has updated themes and weather effects."}'::jsonb),updated_at=now()
where coalesce((app_settings.value->>'latestVersionCode')::integer,0)<=79;

update public.site_settings set
value_json=coalesce(value_json,'{}'::jsonb)||'{"latestVersionCode": 79, "latestVersionName": "2.7.9"}'::jsonb||jsonb_build_object('update',coalesce(value_json->'update','{}'::jsonb)||'{"latestVersionCode": 79, "latestVersionName": "2.7.9", "downloadUrl": "/api/app/download/latest?product=moplayer2", "apkSizeBytes": 56000387, "checksumSha256": "38a68bff464be646d3047a729beb081ca33f6db7c852c8f8cc203ca04277b8f6", "releaseNotes": "MoPlayer Pro 2.7.9 improves library startup recovery, shows item counts for live TV, movie and series groups, and adds a compact refresh indicator. Movie titles are cleaner, channels without logos show initials, and the home screen has updated themes and weather effects."}'::jsonb)
where key='moplayer2_public_config' and coalesce((value_json->>'latestVersionCode')::integer,0)<=79;
