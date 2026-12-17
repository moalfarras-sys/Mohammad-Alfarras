-- Apply after the signed GitHub release assets have been downloaded and verified.
-- Keep earlier release rows and assets available for rollback.
do $release$
declare
  classic_release_id uuid;
  release_asset record;
  asset_base_url constant text := 'https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-android-3.2.4/app-sideload-';
  release_summary constant text := 'MoPlayer Classic 3.2.4 keeps the selected movie or series in focus when Android resizes the grid. It includes guided sign-in, a password reveal button and optional link detection.';
  version_config constant jsonb := '{"latestVersionCode":56,"latestVersionName":"3.2.4"}';
  update_config constant jsonb := version_config || jsonb_build_object(
    'downloadUrl', '/api/app/download/latest?product=moplayer',
    'apkSizeBytes', 60907652,
    'checksumSha256', '209be812d69e0cf0b4f057f8db31924c4fbc5d638c01beefe12b937f42bf6f5b',
    'releaseNotes', release_summary
  );
begin
  if exists (
    select 1 from public.app_releases
    where product_slug = 'moplayer' and is_published and version_code > 56
  ) then
    return;
  end if;

  insert into public.app_releases (
    product_slug, slug, version_name, version_code, release_notes,
    compatibility_notes, published_at, is_published
  ) values (
    'moplayer', 'moplayer-3.2.4', '3.2.4', 56, release_summary,
    'Recommended universal TV APK for Android 7.0+ with arm64-v8a and armeabi-v7a native code included.',
    '2026-12-17T22:13:04Z', true
  )
  on conflict (slug) do update set
    version_name = excluded.version_name, version_code = excluded.version_code,
    release_notes = excluded.release_notes, compatibility_notes = excluded.compatibility_notes,
    published_at = excluded.published_at, is_published = excluded.is_published, updated_at = now()
  returning id into classic_release_id;

  for release_asset in
    select * from (values
      ('universal', 'Recommended TV APK', 60907652, '209be812d69e0cf0b4f057f8db31924c4fbc5d638c01beefe12b937f42bf6f5b', true),
      ('arm64-v8a', 'arm64-v8a sideload APK', 40449707, 'a40915decebbe4e5ad4472e3f03c9f8f72c9a86e6d2f538f0680e181416cc7c7', false),
      ('armeabi-v7a', 'armeabi-v7a sideload APK', 36754233, '6e32eae8cb736564a79bcf4ffd36ddbd80968bcae3d4db414680cbb4e7e37db4', false)
    ) as assets(abi, label, bytes, sha256, is_primary)
  loop
    update public.app_release_assets
    set label = release_asset.label,
        external_url = asset_base_url || release_asset.abi || '-release.apk',
        storage_bucket = null, storage_path = null,
        file_size_bytes = release_asset.bytes, checksum_sha256 = release_asset.sha256,
        is_primary = release_asset.is_primary
    where release_id = classic_release_id and abi = release_asset.abi;

    if not found then
      insert into public.app_release_assets (
        release_id, asset_type, label, abi, external_url, file_size_bytes, checksum_sha256, is_primary
      ) values (
        classic_release_id, 'apk', release_asset.label, release_asset.abi,
        asset_base_url || release_asset.abi || '-release.apk',
        release_asset.bytes, release_asset.sha256, release_asset.is_primary
      );
    end if;
  end loop;

  update public.app_releases set is_published = false, updated_at = now()
  where product_slug = 'moplayer' and is_published and version_code < 56;

  insert into public.app_settings (key, value, description, updated_at)
  values ('moplayer_public_config', version_config || jsonb_build_object('update', update_config),
          'Public app runtime configuration.', now())
  on conflict (key) do update set
    value = coalesce(app_settings.value, '{}'::jsonb) || version_config
      || jsonb_build_object('update', coalesce(app_settings.value->'update', '{}'::jsonb) || update_config),
    updated_at = now()
  where coalesce((app_settings.value->>'latestVersionCode')::integer, 0) <= 56;

  update public.site_settings set
    value_json = coalesce(value_json, '{}'::jsonb) || version_config
      || jsonb_build_object('update', coalesce(value_json->'update', '{}'::jsonb) || update_config)
  where key = 'moplayer_public_config'
    and coalesce((value_json->>'latestVersionCode')::integer, 0) <= 56;

  update public.app_products set android_min_sdk = 24, android_target_sdk = 36
  where slug = 'moplayer';
end;
$release$;
