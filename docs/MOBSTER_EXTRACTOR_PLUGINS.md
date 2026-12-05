# Mobster extractor plugins

Mobster accepts ZIP archives that use yt-dlp's plugin layout. A plugin archive must contain at least one Python module under one of these paths:

- `yt_dlp_plugins/extractor/*.py`
- `yt_dlp_plugins/postprocessor/*.py`

## Optional Mobster manifest

New plugins should include a `mobster-plugin.json` file at the ZIP root:

```json
{
  "id": "example-extractor",
  "name": "Example extractor",
  "version": "1.0.0",
  "author": "Example maintainer",
  "license": "MIT",
  "min_ytdlp_version": "2026.1.1",
  "max_ytdlp_version": "2026.12.31",
  "capabilities": ["extractor"]
}
```

Required:
- `id`: 2–64 characters; letters, digits, dots, underscores and hyphens.

Optional:
- `name`, `version`, `author`, `license`: short strings.
- `min_ytdlp_version`, `max_ytdlp_version`: numeric version strings. If either is supplied, Mobster checks the installed yt-dlp version and refuses installation if the range does not match or cannot be verified.
- `capabilities`: a list of up to 32 short strings as descriptive metadata.

Legacy yt-dlp plugin ZIPs without a manifest remain supported. They do not receive a manifest-based version compatibility guarantee.

## Installation and activation

1. Select a plugin ZIP in Settings → Extractor Plugins.
2. Mobster validates ZIP integrity, paths, duplicate entries, file types, archive size and expansion limits.
3. The archive is staged and atomically installed in the app-private plugin directory.
4. Install, enable, disable and remove operations are recorded as pending changes.
5. Mobster activates the updated plugin directory on startup. A restart is required after changing plugins.

Mobster reports invalid archives, version incompatibility, pending restart state and plugin loader errors in the plugin settings panel.

## Security

A yt-dlp plugin is executable Python code. It is **not sandboxed** and can access the app's process permissions, app data and network. ZIP validation protects against malformed archives and unsafe archive paths; it does not make plugin code trustworthy. Install plugins only from maintainers you trust and review their source before installation.

Mobster does not bypass site authentication, CAPTCHA, DRM or access controls. Plugins must respect the destination service's terms and applicable law.
