-- Publish only after the signed GitHub release assets have been verified publicly.
-- Apply atomically; old releases/assets remain available for rollback.
insert into public.app_releases
(product_slug,slug,version_name,version_code,release_notes,compatibility_notes,published_at,is_published)
values ('moplayer2','moplayer2-2.7.8','2.7.8',78,'MoPlayer Pro 2.7.8: activation and updates follow a signed list of moalfarras.de addresses, so a domain change cannot break them; phones browse groups in a vertical list with group search; faster Arabic and English search with cleaner history; voice search where supported; themes that change colors; steadier zapping on one-connection lines.',
'Android 6.0+ / Android TV; ARM 32-bit and 64-bit. Universal APK recommended.','2026-12-14T12:03:49Z',
not exists(select 1 from public.app_releases where product_slug='moplayer2' and is_published and version_code>78))
on conflict(slug) do update set release_notes=excluded.release_notes,compatibility_notes=excluded.compatibility_notes,
version_code=excluded.version_code,version_name=excluded.version_name,is_published=excluded.is_published,updated_at=now();

insert into public.app_release_assets
(release_id,asset_type,label,abi,external_url,mime_type,file_size_bytes,checksum_sha256,is_primary)
select id,'apk','MoPlayer Pro Android TV APK','universal','https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.8/app-universal-release.apk','application/vnd.android.package-archive',55988331,'76b11c096291e03949a85d08e1184c42f4393da1df9e7206c7241f19d0e1b163',true
from public.app_releases r where r.slug='moplayer2-2.7.8'
and not exists(select 1 from public.app_release_assets a where a.release_id=r.id and a.abi='universal');
update public.app_release_assets a set external_url='https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.8/app-universal-release.apk',storage_bucket=null,storage_path=null,
file_size_bytes=55988331,checksum_sha256='76b11c096291e03949a85d08e1184c42f4393da1df9e7206c7241f19d0e1b163',is_primary=true
from public.app_releases r where r.id=a.release_id and r.slug='moplayer2-2.7.8' and a.abi='universal';

insert into public.app_release_assets
(release_id,asset_type,label,abi,external_url,mime_type,file_size_bytes,checksum_sha256,is_primary)
select id,'apk','MoPlayer Pro Android TV APK','arm64-v8a','https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.8/app-arm64-v8a-release.apk','application/vnd.android.package-archive',34556956,'767fc13522d72f6cbbfd6a0a65b39fb23ce32345ab08ed7af313c257e34e1ff2',false
from public.app_releases r where r.slug='moplayer2-2.7.8'
and not exists(select 1 from public.app_release_assets a where a.release_id=r.id and a.abi='arm64-v8a');
update public.app_release_assets a set external_url='https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.8/app-arm64-v8a-release.apk',storage_bucket=null,storage_path=null,
file_size_bytes=34556956,checksum_sha256='767fc13522d72f6cbbfd6a0a65b39fb23ce32345ab08ed7af313c257e34e1ff2',is_primary=false
from public.app_releases r where r.id=a.release_id and r.slug='moplayer2-2.7.8' and a.abi='arm64-v8a';

insert into public.app_release_assets
(release_id,asset_type,label,abi,external_url,mime_type,file_size_bytes,checksum_sha256,is_primary)
select id,'apk','MoPlayer Pro Android TV APK','armeabi-v7a','https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.8/app-armeabi-v7a-release.apk','application/vnd.android.package-archive',30835870,'b5526ee3caa19afb9a8740e0421af81bac465fb0b57b88afe2683adb4e023679',false
from public.app_releases r where r.slug='moplayer2-2.7.8'
and not exists(select 1 from public.app_release_assets a where a.release_id=r.id and a.abi='armeabi-v7a');
update public.app_release_assets a set external_url='https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.8/app-armeabi-v7a-release.apk',storage_bucket=null,storage_path=null,
file_size_bytes=30835870,checksum_sha256='b5526ee3caa19afb9a8740e0421af81bac465fb0b57b88afe2683adb4e023679',is_primary=false
from public.app_releases r where r.id=a.release_id and r.slug='moplayer2-2.7.8' and a.abi='armeabi-v7a';


update public.app_releases set is_published=false,updated_at=now()
where product_slug='moplayer2' and version_code<78 and is_published
and exists(select 1 from public.app_releases where slug='moplayer2-2.7.8' and is_published);

insert into public.app_settings(key,value,description,updated_at)
values('moplayer2_public_config','{"latestVersionCode": 78, "latestVersionName": "2.7.8", "update": {"latestVersionCode": 78, "latestVersionName": "2.7.8", "downloadUrl": "/api/app/download/latest?product=moplayer2", "apkSizeBytes": 55988331, "checksumSha256": "76b11c096291e03949a85d08e1184c42f4393da1df9e7206c7241f19d0e1b163", "releaseNotes": "MoPlayer Pro 2.7.8: activation and updates follow a signed list of moalfarras.de addresses, so a domain change cannot break them; phones browse groups in a vertical list with group search; faster Arabic and English search with cleaner history; voice search where supported; themes that change colors; steadier zapping on one-connection lines."}}'::jsonb,'Public app runtime configuration.',now())
on conflict(key) do update set
value=coalesce(app_settings.value,'{}'::jsonb)||'{"latestVersionCode": 78, "latestVersionName": "2.7.8"}'::jsonb||jsonb_build_object('update',coalesce(app_settings.value->'update','{}'::jsonb)||'{"latestVersionCode": 78, "latestVersionName": "2.7.8", "downloadUrl": "/api/app/download/latest?product=moplayer2", "apkSizeBytes": 55988331, "checksumSha256": "76b11c096291e03949a85d08e1184c42f4393da1df9e7206c7241f19d0e1b163", "releaseNotes": "MoPlayer Pro 2.7.8: activation and updates follow a signed list of moalfarras.de addresses, so a domain change cannot break them; phones browse groups in a vertical list with group search; faster Arabic and English search with cleaner history; voice search where supported; themes that change colors; steadier zapping on one-connection lines."}'::jsonb),updated_at=now()
where coalesce((app_settings.value->>'latestVersionCode')::integer,0)<=78;

update public.site_settings set
value_json=coalesce(value_json,'{}'::jsonb)||'{"latestVersionCode": 78, "latestVersionName": "2.7.8"}'::jsonb||jsonb_build_object('update',coalesce(value_json->'update','{}'::jsonb)||'{"latestVersionCode": 78, "latestVersionName": "2.7.8", "downloadUrl": "/api/app/download/latest?product=moplayer2", "apkSizeBytes": 55988331, "checksumSha256": "76b11c096291e03949a85d08e1184c42f4393da1df9e7206c7241f19d0e1b163", "releaseNotes": "MoPlayer Pro 2.7.8: activation and updates follow a signed list of moalfarras.de addresses, so a domain change cannot break them; phones browse groups in a vertical list with group search; faster Arabic and English search with cleaner history; voice search where supported; themes that change colors; steadier zapping on one-connection lines."}'::jsonb)
where key='moplayer2_public_config' and coalesce((value_json->>'latestVersionCode')::integer,0)<=78;