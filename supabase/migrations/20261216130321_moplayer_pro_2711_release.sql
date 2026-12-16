-- Publish only after the signed GitHub release assets have been verified publicly.
-- Apply atomically; old releases/assets remain available for rollback.
insert into public.app_releases
(product_slug,slug,version_name,version_code,release_notes,compatibility_notes,published_at,is_published)
values ('moplayer2','moplayer2-2.7.11','2.7.11',81,'MoPlayer Pro 2.7.11 streamlines Home and keeps Favorites in its own tab. History now waits for playback. TV grids use fewer layers on lower-power devices. Small growing sections refresh sooner, large libraries sync in smaller batches, search can find programmes on air and suggest recent spellings, and the player remembers a working alternate live format. Direct installs can prepare verified updates on unmetered connections. Installation remains manual.',
'Android 6.0+ / Android TV; ARM 32-bit and 64-bit. Universal APK recommended.','2026-12-16T13:03:21Z',
not exists(select 1 from public.app_releases where product_slug='moplayer2' and is_published and version_code>81))
on conflict(slug) do update set release_notes=excluded.release_notes,compatibility_notes=excluded.compatibility_notes,
version_code=excluded.version_code,version_name=excluded.version_name,is_published=excluded.is_published,updated_at=now();

insert into public.app_release_assets
(release_id,asset_type,label,abi,external_url,mime_type,file_size_bytes,checksum_sha256,is_primary)
select id,'apk','MoPlayer Pro Android TV APK','universal','https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.11/app-universal-release.apk','application/vnd.android.package-archive',56007424,'52f943c576fd90eea9e0c8c9c2a8d0cce967f07a66d66bc8870db13b597872d1',true
from public.app_releases r where r.slug='moplayer2-2.7.11'
and not exists(select 1 from public.app_release_assets a where a.release_id=r.id and a.abi='universal');
update public.app_release_assets a set external_url='https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.11/app-universal-release.apk',storage_bucket=null,storage_path=null,
file_size_bytes=56007424,checksum_sha256='52f943c576fd90eea9e0c8c9c2a8d0cce967f07a66d66bc8870db13b597872d1',is_primary=true
from public.app_releases r where r.id=a.release_id and r.slug='moplayer2-2.7.11' and a.abi='universal';

insert into public.app_release_assets
(release_id,asset_type,label,abi,external_url,mime_type,file_size_bytes,checksum_sha256,is_primary)
select id,'apk','MoPlayer Pro Android TV APK','arm64-v8a','https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.11/app-arm64-v8a-release.apk','application/vnd.android.package-archive',34576035,'0057f6ce617b1e1e641674a954258c2a2178a52cbd52622b387dbc7f2b6a4baa',false
from public.app_releases r where r.slug='moplayer2-2.7.11'
and not exists(select 1 from public.app_release_assets a where a.release_id=r.id and a.abi='arm64-v8a');
update public.app_release_assets a set external_url='https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.11/app-arm64-v8a-release.apk',storage_bucket=null,storage_path=null,
file_size_bytes=34576035,checksum_sha256='0057f6ce617b1e1e641674a954258c2a2178a52cbd52622b387dbc7f2b6a4baa',is_primary=false
from public.app_releases r where r.id=a.release_id and r.slug='moplayer2-2.7.11' and a.abi='arm64-v8a';

insert into public.app_release_assets
(release_id,asset_type,label,abi,external_url,mime_type,file_size_bytes,checksum_sha256,is_primary)
select id,'apk','MoPlayer Pro Android TV APK','armeabi-v7a','https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.11/app-armeabi-v7a-release.apk','application/vnd.android.package-archive',30854951,'10d6ea6c3c1453d9e685134ba0411607430742c223e6252277a571674ee5da2e',false
from public.app_releases r where r.slug='moplayer2-2.7.11'
and not exists(select 1 from public.app_release_assets a where a.release_id=r.id and a.abi='armeabi-v7a');
update public.app_release_assets a set external_url='https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.11/app-armeabi-v7a-release.apk',storage_bucket=null,storage_path=null,
file_size_bytes=30854951,checksum_sha256='10d6ea6c3c1453d9e685134ba0411607430742c223e6252277a571674ee5da2e',is_primary=false
from public.app_releases r where r.id=a.release_id and r.slug='moplayer2-2.7.11' and a.abi='armeabi-v7a';


update public.app_releases set is_published=false,updated_at=now()
where product_slug='moplayer2' and version_code<81 and is_published
and exists(select 1 from public.app_releases where slug='moplayer2-2.7.11' and is_published);

insert into public.app_settings(key,value,description,updated_at)
values('moplayer2_public_config','{"latestVersionCode": 81, "latestVersionName": "2.7.11", "update": {"latestVersionCode": 81, "latestVersionName": "2.7.11", "downloadUrl": "/api/app/download/latest?product=moplayer2", "apkSizeBytes": 56007424, "checksumSha256": "52f943c576fd90eea9e0c8c9c2a8d0cce967f07a66d66bc8870db13b597872d1", "releaseNotes": "MoPlayer Pro 2.7.11 streamlines Home and keeps Favorites in its own tab. History now waits for playback. TV grids use fewer layers on lower-power devices. Small growing sections refresh sooner, large libraries sync in smaller batches, search can find programmes on air and suggest recent spellings, and the player remembers a working alternate live format. Direct installs can prepare verified updates on unmetered connections. Installation remains manual."}}'::jsonb,'Public app runtime configuration.',now())
on conflict(key) do update set
value=coalesce(app_settings.value,'{}'::jsonb)||'{"latestVersionCode": 81, "latestVersionName": "2.7.11"}'::jsonb||jsonb_build_object('update',coalesce(app_settings.value->'update','{}'::jsonb)||'{"latestVersionCode": 81, "latestVersionName": "2.7.11", "downloadUrl": "/api/app/download/latest?product=moplayer2", "apkSizeBytes": 56007424, "checksumSha256": "52f943c576fd90eea9e0c8c9c2a8d0cce967f07a66d66bc8870db13b597872d1", "releaseNotes": "MoPlayer Pro 2.7.11 streamlines Home and keeps Favorites in its own tab. History now waits for playback. TV grids use fewer layers on lower-power devices. Small growing sections refresh sooner, large libraries sync in smaller batches, search can find programmes on air and suggest recent spellings, and the player remembers a working alternate live format. Direct installs can prepare verified updates on unmetered connections. Installation remains manual."}'::jsonb),updated_at=now()
where coalesce((app_settings.value->>'latestVersionCode')::integer,0)<=81;

update public.site_settings set
value_json=coalesce(value_json,'{}'::jsonb)||'{"latestVersionCode": 81, "latestVersionName": "2.7.11"}'::jsonb||jsonb_build_object('update',coalesce(value_json->'update','{}'::jsonb)||'{"latestVersionCode": 81, "latestVersionName": "2.7.11", "downloadUrl": "/api/app/download/latest?product=moplayer2", "apkSizeBytes": 56007424, "checksumSha256": "52f943c576fd90eea9e0c8c9c2a8d0cce967f07a66d66bc8870db13b597872d1", "releaseNotes": "MoPlayer Pro 2.7.11 streamlines Home and keeps Favorites in its own tab. History now waits for playback. TV grids use fewer layers on lower-power devices. Small growing sections refresh sooner, large libraries sync in smaller batches, search can find programmes on air and suggest recent spellings, and the player remembers a working alternate live format. Direct installs can prepare verified updates on unmetered connections. Installation remains manual."}'::jsonb)
where key='moplayer2_public_config' and coalesce((value_json->>'latestVersionCode')::integer,0)<=81;
