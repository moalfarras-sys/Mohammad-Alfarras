-- Apply after the signed GitHub release assets have been downloaded and verified.
-- Keep earlier release rows and assets available for rollback.
do $release$
declare
  classic_release_id uuid;
  release_asset record;
  asset_base_url constant text := 'https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-android-3.3.1/app-sideload-';
  release_summary constant text := 'MoPlayer Classic 3.3.1 adds local discovery in Search, clearer season cards, handheld episode progress and separate library counts in Settings.';
  version_config constant jsonb := '{"latestVersionCode":58,"latestVersionName":"3.3.1"}';
  update_config constant jsonb := version_config || jsonb_build_object(
    'downloadUrl', '/api/app/download/latest?product=moplayer',
    'apkSizeBytes', 60926953,
    'checksumSha256', 'ff26a64fbdbca0beb68897c4c0dc08c73abadfe5eaa608e33cb9d94a5b049614',
    'releaseNotes', release_summary
  );
begin
  if exists (
    select 1 from public.app_releases
    where product_slug = 'moplayer' and is_published and version_code > 58
  ) then
    return;
  end if;

  insert into public.app_releases (
    product_slug, slug, version_name, version_code, release_notes,
    compatibility_notes, published_at, is_published
  ) values (
    'moplayer', 'moplayer-3.3.1', '3.3.1', 58, release_summary,
    'Recommended universal TV APK for Android 7.0+ with arm64-v8a and armeabi-v7a native code included.',
    '2026-12-18T16:07:57Z', true
  )
  on conflict (slug) do update set
    version_name = excluded.version_name, version_code = excluded.version_code,
    release_notes = excluded.release_notes, compatibility_notes = excluded.compatibility_notes,
    published_at = excluded.published_at, is_published = excluded.is_published, updated_at = now()
  returning id into classic_release_id;

  for release_asset in
    select * from (values
      ('universal', 'Recommended TV APK', 60926953, 'ff26a64fbdbca0beb68897c4c0dc08c73abadfe5eaa608e33cb9d94a5b049614', true),
      ('arm64-v8a', 'arm64-v8a sideload APK', 40469004, '0a0f0d81258db043dac1cc7ff704e45d59c7519c55401d5ced873caf38566581', false),
      ('armeabi-v7a', 'armeabi-v7a sideload APK', 36773534, 'face04d849d33ad2e0afc98a020ca48cdbad4da282fd82de8ab4025115b1f183', false)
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
  where product_slug = 'moplayer' and is_published and version_code < 58;

  insert into public.app_settings (key, value, description, updated_at)
  values ('moplayer_public_config', version_config || jsonb_build_object('update', update_config),
          'Public app runtime configuration.', now())
  on conflict (key) do update set
    value = coalesce(app_settings.value, '{}'::jsonb) || version_config
      || jsonb_build_object('update', coalesce(app_settings.value->'update', '{}'::jsonb) || update_config),
    updated_at = now()
  where coalesce((app_settings.value->>'latestVersionCode')::integer, 0) <= 58;

  update public.site_settings set
    value_json = coalesce(value_json, '{}'::jsonb) || version_config
      || jsonb_build_object('update', coalesce(value_json->'update', '{}'::jsonb) || update_config)
  where key = 'moplayer_public_config'
    and coalesce((value_json->>'latestVersionCode')::integer, 0) <= 58;

  update public.app_products set android_min_sdk = 24, android_target_sdk = 36
  where slug = 'moplayer';
end;
$release$;
