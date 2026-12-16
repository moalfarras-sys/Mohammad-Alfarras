-- Publish only after the signed GitHub release assets have been verified publicly.
-- Apply atomically; old releases/assets remain available for rollback.
insert into public.app_releases
(product_slug,slug,version_name,version_code,release_notes,compatibility_notes,published_at,is_published)
values ('moplayer2','moplayer2-2.7.10','2.7.10',80,'MoPlayer Pro 2.7.10 fixes a startup race that could leave Android TV and phone users on the Preparing your library screen when the network connected during launch. On lower-powered TVs, selection stays immediate while large previews wait for scrolling to settle. On TV, Down from the empty search bar now leads to recent searches before Clear. Install over the previous version to keep your library and settings.',
'Android 6.0+ / Android TV; ARM 32-bit and 64-bit. Universal APK recommended.','2026-12-16T08:51:43Z',
not exists(select 1 from public.app_releases where product_slug='moplayer2' and is_published and version_code>80))
on conflict(slug) do update set release_notes=excluded.release_notes,compatibility_notes=excluded.compatibility_notes,
version_code=excluded.version_code,version_name=excluded.version_name,is_published=excluded.is_published,updated_at=now();

insert into public.app_release_assets
(release_id,asset_type,label,abi,external_url,mime_type,file_size_bytes,checksum_sha256,is_primary)
select id,'apk','MoPlayer Pro Android TV APK','universal','https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.10/app-universal-release.apk','application/vnd.android.package-archive',56001335,'fc4325b1ebd79e39642bde1b1cd7d5358375104dadd71543c9a47b1f9d12c220',true
from public.app_releases r where r.slug='moplayer2-2.7.10'
and not exists(select 1 from public.app_release_assets a where a.release_id=r.id and a.abi='universal');
update public.app_release_assets a set external_url='https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.10/app-universal-release.apk',storage_bucket=null,storage_path=null,
file_size_bytes=56001335,checksum_sha256='fc4325b1ebd79e39642bde1b1cd7d5358375104dadd71543c9a47b1f9d12c220',is_primary=true
from public.app_releases r where r.id=a.release_id and r.slug='moplayer2-2.7.10' and a.abi='universal';

insert into public.app_release_assets
(release_id,asset_type,label,abi,external_url,mime_type,file_size_bytes,checksum_sha256,is_primary)
select id,'apk','MoPlayer Pro Android TV APK','arm64-v8a','https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.10/app-arm64-v8a-release.apk','application/vnd.android.package-archive',34569960,'d03073c900f26d45b14dc0f292969ef1a695c23a6f0d39e1dfcba9d02fa66605',false
from public.app_releases r where r.slug='moplayer2-2.7.10'
and not exists(select 1 from public.app_release_assets a where a.release_id=r.id and a.abi='arm64-v8a');
update public.app_release_assets a set external_url='https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.10/app-arm64-v8a-release.apk',storage_bucket=null,storage_path=null,
file_size_bytes=34569960,checksum_sha256='d03073c900f26d45b14dc0f292969ef1a695c23a6f0d39e1dfcba9d02fa66605',is_primary=false
from public.app_releases r where r.id=a.release_id and r.slug='moplayer2-2.7.10' and a.abi='arm64-v8a';

insert into public.app_release_assets
(release_id,asset_type,label,abi,external_url,mime_type,file_size_bytes,checksum_sha256,is_primary)
select id,'apk','MoPlayer Pro Android TV APK','armeabi-v7a','https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.10/app-armeabi-v7a-release.apk','application/vnd.android.package-archive',30848874,'3fb4896bdf34834f6a42bf06806b48ff91cb46b473cc7a654a781293c7843d94',false
from public.app_releases r where r.slug='moplayer2-2.7.10'
and not exists(select 1 from public.app_release_assets a where a.release_id=r.id and a.abi='armeabi-v7a');
update public.app_release_assets a set external_url='https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.10/app-armeabi-v7a-release.apk',storage_bucket=null,storage_path=null,
file_size_bytes=30848874,checksum_sha256='3fb4896bdf34834f6a42bf06806b48ff91cb46b473cc7a654a781293c7843d94',is_primary=false
from public.app_releases r where r.id=a.release_id and r.slug='moplayer2-2.7.10' and a.abi='armeabi-v7a';


update public.app_releases set is_published=false,updated_at=now()
where product_slug='moplayer2' and version_code<80 and is_published
and exists(select 1 from public.app_releases where slug='moplayer2-2.7.10' and is_published);

insert into public.app_settings(key,value,description,updated_at)
values('moplayer2_public_config','{"latestVersionCode": 80, "latestVersionName": "2.7.10", "update": {"latestVersionCode": 80, "latestVersionName": "2.7.10", "downloadUrl": "/api/app/download/latest?product=moplayer2", "apkSizeBytes": 56001335, "checksumSha256": "fc4325b1ebd79e39642bde1b1cd7d5358375104dadd71543c9a47b1f9d12c220", "releaseNotes": "MoPlayer Pro 2.7.10 fixes a startup race that could leave Android TV and phone users on the Preparing your library screen when the network connected during launch. On lower-powered TVs, selection stays immediate while large previews wait for scrolling to settle. On TV, Down from the empty search bar now leads to recent searches before Clear. Install over the previous version to keep your library and settings."}}'::jsonb,'Public app runtime configuration.',now())
on conflict(key) do update set
value=coalesce(app_settings.value,'{}'::jsonb)||'{"latestVersionCode": 80, "latestVersionName": "2.7.10"}'::jsonb||jsonb_build_object('update',coalesce(app_settings.value->'update','{}'::jsonb)||'{"latestVersionCode": 80, "latestVersionName": "2.7.10", "downloadUrl": "/api/app/download/latest?product=moplayer2", "apkSizeBytes": 56001335, "checksumSha256": "fc4325b1ebd79e39642bde1b1cd7d5358375104dadd71543c9a47b1f9d12c220", "releaseNotes": "MoPlayer Pro 2.7.10 fixes a startup race that could leave Android TV and phone users on the Preparing your library screen when the network connected during launch. On lower-powered TVs, selection stays immediate while large previews wait for scrolling to settle. On TV, Down from the empty search bar now leads to recent searches before Clear. Install over the previous version to keep your library and settings."}'::jsonb),updated_at=now()
where coalesce((app_settings.value->>'latestVersionCode')::integer,0)<=80;

update public.site_settings set
value_json=coalesce(value_json,'{}'::jsonb)||'{"latestVersionCode": 80, "latestVersionName": "2.7.10"}'::jsonb||jsonb_build_object('update',coalesce(value_json->'update','{}'::jsonb)||'{"latestVersionCode": 80, "latestVersionName": "2.7.10", "downloadUrl": "/api/app/download/latest?product=moplayer2", "apkSizeBytes": 56001335, "checksumSha256": "fc4325b1ebd79e39642bde1b1cd7d5358375104dadd71543c9a47b1f9d12c220", "releaseNotes": "MoPlayer Pro 2.7.10 fixes a startup race that could leave Android TV and phone users on the Preparing your library screen when the network connected during launch. On lower-powered TVs, selection stays immediate while large previews wait for scrolling to settle. On TV, Down from the empty search bar now leads to recent searches before Clear. Install over the previous version to keep your library and settings."}'::jsonb)
where key='moplayer2_public_config' and coalesce((value_json->>'latestVersionCode')::integer,0)<=80;
