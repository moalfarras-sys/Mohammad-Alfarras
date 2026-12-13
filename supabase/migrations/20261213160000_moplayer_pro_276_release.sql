-- Publish only after the signed GitHub release assets have been verified publicly.
-- Apply atomically; old releases/assets remain available for rollback.
insert into public.app_releases
(product_slug,slug,version_name,version_code,release_notes,compatibility_notes,published_at,is_published)
values ('moplayer2','moplayer2-2.7.6','2.7.6',76,'MoPlayer Pro 2.7.6 improves HLS and MPEG-TS live video, direct HLS and radio imports, Arabic channel search, TV Home layout, activation and update handling on moalfarras.de.',
'Android 6.0+ / Android TV; ARM 32-bit and 64-bit. Universal APK recommended.','2026-12-13T16:50:40Z',
not exists(select 1 from public.app_releases where product_slug='moplayer2' and is_published and version_code>76))
on conflict(slug) do update set release_notes=excluded.release_notes,compatibility_notes=excluded.compatibility_notes,
version_code=excluded.version_code,version_name=excluded.version_name,is_published=excluded.is_published,updated_at=now();

insert into public.app_release_assets
(release_id,asset_type,label,abi,external_url,mime_type,file_size_bytes,checksum_sha256,is_primary)
select id,'apk','MoPlayer Pro Android TV APK','universal','https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.6/app-universal-release.apk','application/vnd.android.package-archive',55980231,'e63daca3566f3b9fb4a95ada36806264799eabafa7e9b5483d248ea1c1288e74',true
from public.app_releases r where r.slug='moplayer2-2.7.6'
and not exists(select 1 from public.app_release_assets a where a.release_id=r.id and a.abi='universal');
update public.app_release_assets a set external_url='https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.6/app-universal-release.apk',storage_bucket=null,storage_path=null,
file_size_bytes=55980231,checksum_sha256='e63daca3566f3b9fb4a95ada36806264799eabafa7e9b5483d248ea1c1288e74',is_primary=true
from public.app_releases r where r.id=a.release_id and r.slug='moplayer2-2.7.6' and a.abi='universal';

insert into public.app_release_assets
(release_id,asset_type,label,abi,external_url,mime_type,file_size_bytes,checksum_sha256,is_primary)
select id,'apk','MoPlayer Pro Android TV APK','arm64-v8a','https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.6/app-arm64-v8a-release.apk','application/vnd.android.package-archive',34548858,'62dd0beb26db90c0c7ff46bfac56a58da7e4de62b0a777ff0f20e99749745635',false
from public.app_releases r where r.slug='moplayer2-2.7.6'
and not exists(select 1 from public.app_release_assets a where a.release_id=r.id and a.abi='arm64-v8a');
update public.app_release_assets a set external_url='https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.6/app-arm64-v8a-release.apk',storage_bucket=null,storage_path=null,
file_size_bytes=34548858,checksum_sha256='62dd0beb26db90c0c7ff46bfac56a58da7e4de62b0a777ff0f20e99749745635',is_primary=false
from public.app_releases r where r.id=a.release_id and r.slug='moplayer2-2.7.6' and a.abi='arm64-v8a';

insert into public.app_release_assets
(release_id,asset_type,label,abi,external_url,mime_type,file_size_bytes,checksum_sha256,is_primary)
select id,'apk','MoPlayer Pro Android TV APK','armeabi-v7a','https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.6/app-armeabi-v7a-release.apk','application/vnd.android.package-archive',30827769,'46ce7eba477cc08e84a2539a0812afb8418fb233dcb2c16a5f284466292cb1a5',false
from public.app_releases r where r.slug='moplayer2-2.7.6'
and not exists(select 1 from public.app_release_assets a where a.release_id=r.id and a.abi='armeabi-v7a');
update public.app_release_assets a set external_url='https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.6/app-armeabi-v7a-release.apk',storage_bucket=null,storage_path=null,
file_size_bytes=30827769,checksum_sha256='46ce7eba477cc08e84a2539a0812afb8418fb233dcb2c16a5f284466292cb1a5',is_primary=false
from public.app_releases r where r.id=a.release_id and r.slug='moplayer2-2.7.6' and a.abi='armeabi-v7a';


update public.app_releases set is_published=false,updated_at=now()
where product_slug='moplayer2' and version_code<76 and is_published
and exists(select 1 from public.app_releases where slug='moplayer2-2.7.6' and is_published);

insert into public.app_settings(key,value,description,updated_at)
values('moplayer2_public_config','{"latestVersionCode": 76, "latestVersionName": "2.7.6", "update": {"latestVersionCode": 76, "latestVersionName": "2.7.6", "downloadUrl": "/api/app/download/latest?product=moplayer2", "apkSizeBytes": 55980231, "checksumSha256": "e63daca3566f3b9fb4a95ada36806264799eabafa7e9b5483d248ea1c1288e74", "releaseNotes": "MoPlayer Pro 2.7.6 improves HLS and MPEG-TS live video, direct HLS and radio imports, Arabic channel search, TV Home layout, activation and update handling on moalfarras.de."}}'::jsonb,'Public app runtime configuration.',now())
on conflict(key) do update set
value=coalesce(app_settings.value,'{}'::jsonb)||'{"latestVersionCode": 76, "latestVersionName": "2.7.6"}'::jsonb||jsonb_build_object('update',coalesce(app_settings.value->'update','{}'::jsonb)||'{"latestVersionCode": 76, "latestVersionName": "2.7.6", "downloadUrl": "/api/app/download/latest?product=moplayer2", "apkSizeBytes": 55980231, "checksumSha256": "e63daca3566f3b9fb4a95ada36806264799eabafa7e9b5483d248ea1c1288e74", "releaseNotes": "MoPlayer Pro 2.7.6 improves HLS and MPEG-TS live video, direct HLS and radio imports, Arabic channel search, TV Home layout, activation and update handling on moalfarras.de."}'::jsonb),updated_at=now()
where coalesce((app_settings.value->>'latestVersionCode')::integer,0)<=76;

update public.site_settings set
value_json=coalesce(value_json,'{}'::jsonb)||'{"latestVersionCode": 76, "latestVersionName": "2.7.6"}'::jsonb||jsonb_build_object('update',coalesce(value_json->'update','{}'::jsonb)||'{"latestVersionCode": 76, "latestVersionName": "2.7.6", "downloadUrl": "/api/app/download/latest?product=moplayer2", "apkSizeBytes": 55980231, "checksumSha256": "e63daca3566f3b9fb4a95ada36806264799eabafa7e9b5483d248ea1c1288e74", "releaseNotes": "MoPlayer Pro 2.7.6 improves HLS and MPEG-TS live video, direct HLS and radio imports, Arabic channel search, TV Home layout, activation and update handling on moalfarras.de."}'::jsonb)
where key='moplayer2_public_config' and coalesce((value_json->>'latestVersionCode')::integer,0)<=76;