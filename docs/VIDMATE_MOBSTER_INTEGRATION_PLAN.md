# Mobster × VidMate 6.0302 integration plan

This plan is based on static inspection of the supplied VidMate 6.0302 APK/plugin and the current Mobster Gradle/Android manifest. It is not a claim that the VidMate plugin has been integrated.

## Current Mobster baseline

- Android application module: \`:app\`
- Namespace/application ID: \`com.inzyhere.universalvideoextractor\`
- Kotlin Compose UI
- minSdk 29, targetSdk 36, compileSdk 37
- ARM64 only (\`arm64-v8a\`)
- Media3 ExoPlayer 1.6.1 (ExoPlayer, HLS, DASH, UI, Session)
- Chaquopy Python 3.11 with yt-dlp 2026.10.26
- WorkManager 2.12.0
- FFmpeg Kit maintained 8.1.9
- No Tencent Shadow modules are currently declared in the app Gradle configuration or manifest.

## Shadow framework version/compatibility note

The official Tencent/Shadow GitHub releases page currently marks 2.3.0 as the latest release. The repository documents support for plugin Activities/services, cross-process plugin services, custom themes, host access and native `.so` loading. The release notes include fixes for AGP 8.9.0 compatibility, while Mobster currently declares AGP 9.4.0. Therefore, 2.3.0 is a candidate for an isolated compatibility spike, not a dependency we can assume will build or run unchanged with Mobster's toolchain. Pin and build a minimal sample-host/sample-plugin before changing the production app.

Official references: https://github.com/Tencent/Shadow and https://github.com/Tencent/Shadow/releases
## What can be integrated at which boundary

### A. Player

VidMate's player is a Media3-based orchestration/service/UI layer. Mobster already uses Media3 1.6.1 and has a playback service. Replacing Mobster's playback stack wholesale with VidMate's plugin activities would create duplicate service/session ownership and bring in Shadow's host lifecycle.

Preferred experiment:
1. Compare the VidMate Media3 version and track/data-source interfaces with Mobster's 1.6.1.
2. Isolate the VidMate player service/activity dependency graph.
3. Prototype one player feature at a time behind Mobster's existing player abstraction.
4. Keep Mobster's current Media3 service as the owner until a complete lifecycle test passes.

### B. Extractor

The most concrete seam is \`UtProxyCenter\` + \`UtProvider\` + \`UtParser\`. However, VidMate's provider implementation is coupled to VidMate config, preferences, network manager, JS/WebView proxy, sign-info, and message broker.

Prototype requirements:
- Isolated Android library/test host.
- Compatible classloader and the exact extractor JAR/DEX dependency set.
- Adapter interfaces for HTTP request, storage, config, JS content/function calls, WebView lifecycle, environment, logging and message broker.
- One deterministic test URL, with captured request/response diagnostics and no token leakage.
- Validate on an actual ARM64 Android device.

Do not wire the extractor into the public Mobster download flow until the prototype returns valid stream metadata repeatedly and handles errors/timeouts safely.

### C. Home feed and recommendation

VidMate's Home feed model and service wrapper show a server-driven architecture. The client contains feed schemas, card types, source labels, pagination and engagement fields. Static APK analysis does not recover the server-side ranking implementation.

Mobster can reproduce the observed client contract (candidate cards, pagination, impressions/watch-time/like signals, cache and autoplay) but must not treat a service operation name as proof that its remote endpoint is callable by Mobster. Runtime network observation would be needed to learn actual request parameters, authentication and response behaviour.

### D. Shorts

The plugin has a dedicated vertical-pager module, ViewModel, LRU cache, page/detail/player operations and watch-time fields. Mobster's Shorts screen should be compared against these behaviours:
- one active page/player at a time;
- preloading adjacent item metadata/media;
- snap-to-page and cancellation of off-screen playback;
- cache and pagination;
- separate detail and playback resolution;
- watch-time/engagement event lifecycle.

### E. Downloads

VidMate's multi-part state machine is a good technical reference. Mobster already has WorkManager downloads. A port should preserve:
- byte-range part boundaries and validation;
- server fallback when Range is ignored;
- per-part progress and retry state;
- file/offset consistency after process death;
- audio/video/subtitle tracks and merge state;
- explicit HLS/VM3U8/SABR handling where supported.

This is a safer first implementation target than attempting to host VidMate's entire download service stack.

## Tencent Shadow host feasibility

The current Mobster app has no Shadow manager, loader, runtime proxy activities, plugin process service, plugin content provider or Shadow plugin package. The VidMate host registers many proxy components and uses multiple processes.

A Shadow experiment would therefore require a deliberately isolated host setup:
1. Pin a compatible Shadow release and dependency graph.
2. Add a dedicated manager module and loader module.
3. Register runtime proxy activities/services/providers in the manifest.
4. Implement a plugin manager and part-key mapping matching the plugin's actual manifest.
5. Install/load plugin parts in the correct order and process.
6. Test application creation, resource lookup, activity launch, service binding, process death and upgrade/recovery.
7. Only then attempt the VidMate plugin entry points.

Do not add a generic Shadow dependency and assume the VidMate plugin will load. The exact manager/loader/runtime versions and plugin metadata must match. The plugin's obfuscated host-side provider implementations are not drop-in Mobster classes.

## Immediate next engineering experiment

Build a throwaway/instrumented Android host module (not the production playback path) that proves the Shadow runtime can load a minimal sample plugin on Mobster's current target SDK and ARM64 device. This validates the framework integration independently from VidMate. Then build a second isolated test for the VidMate extractor bridge.

## Acceptance gates

- [ ] Shadow sample plugin loads in Mobster test host on Android 10+ and target device.
- [ ] VidMate extractor adapter initializes without unresolved host dependencies.
- [ ] Public test video returns a valid media URL/manifest, not the source webpage.
- [ ] Media3 plays the returned stream with audio/video and seek.
- [ ] Player service survives backgrounding, rotation and process recreation.
- [ ] Shorts paging preloads adjacent media without duplicate concurrent players.
- [ ] Download range-resume survives process death and server Range limitations.
- [ ] Home feed endpoint/auth contract is established from actual runtime evidence before attempting server-driven feed reuse.

## Important boundary

Static APK analysis has mapped classes, service operation names, data models and host interfaces. It has not proven that VidMate's remote endpoints are accessible to Mobster, recovered private server ranking logic, or validated the plugin in a Mobster process. Runtime and device tests remain mandatory.
