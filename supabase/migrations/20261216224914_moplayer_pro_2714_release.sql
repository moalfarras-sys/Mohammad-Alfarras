-- Publish only after the signed GitHub release assets have been verified publicly.
-- Apply atomically; old releases/assets remain available for rollback.
insert into public.app_releases
(product_slug,slug,version_name,version_code,release_notes,compatibility_notes,published_at,is_published)
values ('moplayer2','moplayer2-2.7.14','2.7.14',84,'MoPlayer Pro 2.7.14 adds TS and HLS switching on compatible live channels, better buffering and smart recovery. Repeated vertical remote presses now follow the selected column even when moving beyond the visible rows.',
'Android 6.0+ / Android TV; ARM 32-bit and 64-bit. Universal APK recommended.','2026-12-16T22:49:14Z',
not exists(select 1 from public.app_releases where product_slug='moplayer2' and is_published and version_code>84))
on conflict(slug) do update set release_notes=excluded.release_notes,compatibility_notes=excluded.compatibility_notes,
version_code=excluded.version_code,version_name=excluded.version_name,is_published=excluded.is_published,updated_at=now();

insert into public.app_release_assets
(release_id,asset_type,label,abi,external_url,mime_type,file_size_bytes,checksum_sha256,is_primary)
select id,'apk','MoPlayer Pro Android TV APK','universal','https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.14/app-universal-release.apk','application/vnd.android.package-archive',56012021,'ff47b65e8cd0a2a4161237e1fd9170b5a9700e372f5866e20b0ae8bf2d7d770f',true
from public.app_releases r where r.slug='moplayer2-2.7.14'
and not exists(select 1 from public.app_release_assets a where a.release_id=r.id and a.abi='universal');
update public.app_release_assets a set external_url='https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.14/app-universal-release.apk',storage_bucket=null,storage_path=null,
file_size_bytes=56012021,checksum_sha256='ff47b65e8cd0a2a4161237e1fd9170b5a9700e372f5866e20b0ae8bf2d7d770f',is_primary=true
from public.app_releases r where r.id=a.release_id and r.slug='moplayer2-2.7.14' and a.abi='universal';

insert into public.app_release_assets
(release_id,asset_type,label,abi,external_url,mime_type,file_size_bytes,checksum_sha256,is_primary)
select id,'apk','MoPlayer Pro Android TV APK','arm64-v8a','https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.14/app-arm64-v8a-release.apk','application/vnd.android.package-archive',34580627,'5b23310d9a9764c26bfd3ce759de4397ca46ea8a4ceaa5cee1d47798e2e02abc',false
from public.app_releases r where r.slug='moplayer2-2.7.14'
and not exists(select 1 from public.app_release_assets a where a.release_id=r.id and a.abi='arm64-v8a');
update public.app_release_assets a set external_url='https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.14/app-arm64-v8a-release.apk',storage_bucket=null,storage_path=null,
file_size_bytes=34580627,checksum_sha256='5b23310d9a9764c26bfd3ce759de4397ca46ea8a4ceaa5cee1d47798e2e02abc',is_primary=false
from public.app_releases r where r.id=a.release_id and r.slug='moplayer2-2.7.14' and a.abi='arm64-v8a';

insert into public.app_release_assets
(release_id,asset_type,label,abi,external_url,mime_type,file_size_bytes,checksum_sha256,is_primary)
select id,'apk','MoPlayer Pro Android TV APK','armeabi-v7a','https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.14/app-armeabi-v7a-release.apk','application/vnd.android.package-archive',30859547,'2d6d81e3bfe43b5d8b3a8067b391e565aaa14d6435d1d0f187b82c13f3243f1b',false
from public.app_releases r where r.slug='moplayer2-2.7.14'
and not exists(select 1 from public.app_release_assets a where a.release_id=r.id and a.abi='armeabi-v7a');
update public.app_release_assets a set external_url='https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.14/app-armeabi-v7a-release.apk',storage_bucket=null,storage_path=null,
file_size_bytes=30859547,checksum_sha256='2d6d81e3bfe43b5d8b3a8067b391e565aaa14d6435d1d0f187b82c13f3243f1b',is_primary=false
from public.app_releases r where r.id=a.release_id and r.slug='moplayer2-2.7.14' and a.abi='armeabi-v7a';


update public.app_releases set is_published=false,updated_at=now()
where product_slug='moplayer2' and version_code<84 and is_published
and exists(select 1 from public.app_releases where slug='moplayer2-2.7.14' and is_published);

insert into public.app_settings(key,value,description,updated_at)
values('moplayer2_public_config','{"latestVersionCode": 84, "latestVersionName": "2.7.14", "update": {"latestVersionCode": 84, "latestVersionName": "2.7.14", "downloadUrl": "/api/app/download/latest?product=moplayer2", "apkSizeBytes": 56012021, "checksumSha256": "ff47b65e8cd0a2a4161237e1fd9170b5a9700e372f5866e20b0ae8bf2d7d770f", "releaseNotes": "MoPlayer Pro 2.7.14 adds TS and HLS switching on compatible live channels, better buffering and smart recovery. Repeated vertical remote presses now follow the selected column even when moving beyond the visible rows."}}'::jsonb,'Public app runtime configuration.',now())
on conflict(key) do update set
value=coalesce(app_settings.value,'{}'::jsonb)||'{"latestVersionCode": 84, "latestVersionName": "2.7.14"}'::jsonb||jsonb_build_object('update',coalesce(app_settings.value->'update','{}'::jsonb)||'{"latestVersionCode": 84, "latestVersionName": "2.7.14", "downloadUrl": "/api/app/download/latest?product=moplayer2", "apkSizeBytes": 56012021, "checksumSha256": "ff47b65e8cd0a2a4161237e1fd9170b5a9700e372f5866e20b0ae8bf2d7d770f", "releaseNotes": "MoPlayer Pro 2.7.14 adds TS and HLS switching on compatible live channels, better buffering and smart recovery. Repeated vertical remote presses now follow the selected column even when moving beyond the visible rows."}'::jsonb),updated_at=now()
where coalesce((app_settings.value->>'latestVersionCode')::integer,0)<=84;

update public.site_settings set
value_json=coalesce(value_json,'{}'::jsonb)||'{"latestVersionCode": 84, "latestVersionName": "2.7.14"}'::jsonb||jsonb_build_object('update',coalesce(value_json->'update','{}'::jsonb)||'{"latestVersionCode": 84, "latestVersionName": "2.7.14", "downloadUrl": "/api/app/download/latest?product=moplayer2", "apkSizeBytes": 56012021, "checksumSha256": "ff47b65e8cd0a2a4161237e1fd9170b5a9700e372f5866e20b0ae8bf2d7d770f", "releaseNotes": "MoPlayer Pro 2.7.14 adds TS and HLS switching on compatible live channels, better buffering and smart recovery. Repeated vertical remote presses now follow the selected column even when moving beyond the visible rows."}'::jsonb)
where key='moplayer2_public_config' and coalesce((value_json->>'latestVersionCode')::integer,0)<=84;
