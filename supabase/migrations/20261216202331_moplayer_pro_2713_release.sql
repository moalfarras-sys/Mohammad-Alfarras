-- Publish only after the signed GitHub release assets have been verified publicly.
-- Apply atomically; old releases/assets remain available for rollback.
insert into public.app_releases
(product_slug,slug,version_name,version_code,release_notes,compatibility_notes,published_at,is_published)
values ('moplayer2','moplayer2-2.7.13','2.7.13',83,'MoPlayer Pro 2.7.13 adds TS and HLS switching on compatible live channels, better buffering and smart recovery. TV grids follow the same column during vertical remote navigation.',
'Android 6.0+ / Android TV; ARM 32-bit and 64-bit. Universal APK recommended.','2026-12-16T20:23:31Z',
not exists(select 1 from public.app_releases where product_slug='moplayer2' and is_published and version_code>83))
on conflict(slug) do update set release_notes=excluded.release_notes,compatibility_notes=excluded.compatibility_notes,
version_code=excluded.version_code,version_name=excluded.version_name,is_published=excluded.is_published,updated_at=now();

insert into public.app_release_assets
(release_id,asset_type,label,abi,external_url,mime_type,file_size_bytes,checksum_sha256,is_primary)
select id,'apk','MoPlayer Pro Android TV APK','universal','https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.13/app-universal-release.apk','application/vnd.android.package-archive',56013021,'cd68d1acf574df152358d27d7e8807a3d9cafbe8c5e0678a9b73853b01efc559',true
from public.app_releases r where r.slug='moplayer2-2.7.13'
and not exists(select 1 from public.app_release_assets a where a.release_id=r.id and a.abi='universal');
update public.app_release_assets a set external_url='https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.13/app-universal-release.apk',storage_bucket=null,storage_path=null,
file_size_bytes=56013021,checksum_sha256='cd68d1acf574df152358d27d7e8807a3d9cafbe8c5e0678a9b73853b01efc559',is_primary=true
from public.app_releases r where r.id=a.release_id and r.slug='moplayer2-2.7.13' and a.abi='universal';

insert into public.app_release_assets
(release_id,asset_type,label,abi,external_url,mime_type,file_size_bytes,checksum_sha256,is_primary)
select id,'apk','MoPlayer Pro Android TV APK','arm64-v8a','https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.13/app-arm64-v8a-release.apk','application/vnd.android.package-archive',34581633,'2a3b2505a04d44d4b482ef64a17520de368f222b70189961faa95e72903e26b4',false
from public.app_releases r where r.slug='moplayer2-2.7.13'
and not exists(select 1 from public.app_release_assets a where a.release_id=r.id and a.abi='arm64-v8a');
update public.app_release_assets a set external_url='https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.13/app-arm64-v8a-release.apk',storage_bucket=null,storage_path=null,
file_size_bytes=34581633,checksum_sha256='2a3b2505a04d44d4b482ef64a17520de368f222b70189961faa95e72903e26b4',is_primary=false
from public.app_releases r where r.id=a.release_id and r.slug='moplayer2-2.7.13' and a.abi='arm64-v8a';

insert into public.app_release_assets
(release_id,asset_type,label,abi,external_url,mime_type,file_size_bytes,checksum_sha256,is_primary)
select id,'apk','MoPlayer Pro Android TV APK','armeabi-v7a','https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.13/app-armeabi-v7a-release.apk','application/vnd.android.package-archive',30860543,'b44aa1aba97f8d00a1746846f38c593343bcd552dcd93bd5f1c6347524c82f80',false
from public.app_releases r where r.slug='moplayer2-2.7.13'
and not exists(select 1 from public.app_release_assets a where a.release_id=r.id and a.abi='armeabi-v7a');
update public.app_release_assets a set external_url='https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.13/app-armeabi-v7a-release.apk',storage_bucket=null,storage_path=null,
file_size_bytes=30860543,checksum_sha256='b44aa1aba97f8d00a1746846f38c593343bcd552dcd93bd5f1c6347524c82f80',is_primary=false
from public.app_releases r where r.id=a.release_id and r.slug='moplayer2-2.7.13' and a.abi='armeabi-v7a';


update public.app_releases set is_published=false,updated_at=now()
where product_slug='moplayer2' and version_code<83 and is_published
and exists(select 1 from public.app_releases where slug='moplayer2-2.7.13' and is_published);

insert into public.app_settings(key,value,description,updated_at)
values('moplayer2_public_config','{"latestVersionCode": 83, "latestVersionName": "2.7.13", "update": {"latestVersionCode": 83, "latestVersionName": "2.7.13", "downloadUrl": "/api/app/download/latest?product=moplayer2", "apkSizeBytes": 56013021, "checksumSha256": "cd68d1acf574df152358d27d7e8807a3d9cafbe8c5e0678a9b73853b01efc559", "releaseNotes": "MoPlayer Pro 2.7.13 adds TS and HLS switching on compatible live channels, better buffering and smart recovery. TV grids follow the same column during vertical remote navigation."}}'::jsonb,'Public app runtime configuration.',now())
on conflict(key) do update set
value=coalesce(app_settings.value,'{}'::jsonb)||'{"latestVersionCode": 83, "latestVersionName": "2.7.13"}'::jsonb||jsonb_build_object('update',coalesce(app_settings.value->'update','{}'::jsonb)||'{"latestVersionCode": 83, "latestVersionName": "2.7.13", "downloadUrl": "/api/app/download/latest?product=moplayer2", "apkSizeBytes": 56013021, "checksumSha256": "cd68d1acf574df152358d27d7e8807a3d9cafbe8c5e0678a9b73853b01efc559", "releaseNotes": "MoPlayer Pro 2.7.13 adds TS and HLS switching on compatible live channels, better buffering and smart recovery. TV grids follow the same column during vertical remote navigation."}'::jsonb),updated_at=now()
where coalesce((app_settings.value->>'latestVersionCode')::integer,0)<=83;

update public.site_settings set
value_json=coalesce(value_json,'{}'::jsonb)||'{"latestVersionCode": 83, "latestVersionName": "2.7.13"}'::jsonb||jsonb_build_object('update',coalesce(value_json->'update','{}'::jsonb)||'{"latestVersionCode": 83, "latestVersionName": "2.7.13", "downloadUrl": "/api/app/download/latest?product=moplayer2", "apkSizeBytes": 56013021, "checksumSha256": "cd68d1acf574df152358d27d7e8807a3d9cafbe8c5e0678a9b73853b01efc559", "releaseNotes": "MoPlayer Pro 2.7.13 adds TS and HLS switching on compatible live channels, better buffering and smart recovery. TV grids follow the same column during vertical remote navigation."}'::jsonb)
where key='moplayer2_public_config' and coalesce((value_json->>'latestVersionCode')::integer,0)<=83;
