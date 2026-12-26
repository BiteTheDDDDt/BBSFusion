# BBSFusion

<p align="center">
  <img src="docs/assets/logo.svg" alt="BBSFusion logo" width="144">
</p>

BBSFusion is a local-only Android forum reader MVP for S1, NGA, V2EX, and Linux.do.

## Scope

- Android app only.
- No cloud service.
- No account proxy or backend.
- No analytics, telemetry, or crash upload.
- No background refresh, polling, push, scheduled sync, or hidden network work.
- Manual topic-list refresh.
- Native topic-list and topic-reading views.
- Login and original-site actions through WebView.

This project is not affiliated with, endorsed by, or sponsored by S1, NGA, V2EX, Linux.do, or their operators.

## Current Features

- S1, NGA, V2EX, and Linux.do topic list aggregation.
- Local subscription groups under "板块配置". Tap a group to load it for the first time, or use "加载帖子" or "刷新". Opening or returning to the home screen does not refresh the feed.
- Searchable board directories with site filters and local caching.
- Incremental group pagination, with existing topics preserved when a refresh fails.
- If one board keeps failing, "重试加载更多" retries it and lets the other boards continue past the first batch. The list follows the same visible topic when new rows are inserted above it.
- If S1 requests verification, tap the prompt to open the original site. Return and tap "刷新" after completing verification. Other forums in the group can still load.
- Per-forum sign-in and local cookie management under "会话管理". After signing in through WebView, return to the list and tap "刷新".
- Native topic detail view with usernames, avatars, and inline images.
- Poll options and available results for supported S1 and Linux.do polls. Use "在原站查看投票" to open the poll on the forum.
- "跳转" opens the first post (floor 1), a numbered post, or the last post when the forum provides enough information. The app distinguishes the last loaded post from a confirmed end of the thread.
- After jumping ahead, use "上一页" to read earlier replies. "下一页" returns to an already loaded page. On S1 and NGA, "原站" opens the current page of the thread.
- Failed body images keep their retry controls while scrolling. A successful preview restores the image in the post.
- Reading-position restoration on rotation, page retry, and bounded image caching.
- Original-site file selection, browser handoff, and Android 16 back navigation.
- Local-only preferences through Android storage.
- Manual updates under "版本更新". Tap "检查更新" to compare with the latest stable release, or "GitHub 发布页" to open the [APK download page](https://github.com/BiteTheDDDDt/BBSFusion/releases/latest) in an external browser.

Notes:

- V2EX uses the older public JSON endpoints for anonymous reading. API 2.0 requires a Personal Access Token and is not used by default.
- Linux.do is Discourse-based. The connector uses Discourse JSON endpoints when available and can fall back to RSS or HTML. If the site requires verification, sign in through "会话管理" or open the topic with "原站".

## Requirements

- Android Studio or Android SDK command-line tools.
- JDK 17. Android Studio's bundled JBR works.
- Android SDK with the compile SDK configured by `app/build.gradle.kts`.
- Python 3.10 or newer for scripts under `tools/`.

Create `local.properties` locally if Android Studio does not create it for you:

```text
sdk.dir=C\:/Users/you/AppData/Local/Android/Sdk
```

You can also set environment variables:

```text
JAVA_HOME=<path-to-jdk-17>
ANDROID_HOME=<path-to-android-sdk>
```

## Build And Test

```text
python tools/test.py
python tools/build_debug.py
```

Install and launch the debug build on a connected device or emulator:

```text
python tools/install_debug.py
python tools/launch.py
```

The debug APK is generated at:

```text
app/build/outputs/apk/debug/app-debug.apk
```

## Release APK

Create a local signing key once:

```text
python tools/create_release_keystore.py
```

Then build a signed release APK:

```text
python tools/build_release.py
```

The APK is copied to `dist/`. Keep `keystore/` and `release.properties` private and backed up. See [docs/release.md](docs/release.md).

## Development Rules

- Project-owned automation scripts must be Python.
- Do not add `.ps1`, `.sh`, `.cmd`, or custom `.bat` scripts.
- Official Gradle wrapper files are allowed.
- Do not bypass captcha, login challenges, anti-abuse checks, device checks, or signed request mechanisms.
- Keep credentials and cookies on the device.

See [CONTRIBUTING.md](CONTRIBUTING.md), [PRIVACY.md](PRIVACY.md), and [SECURITY.md](SECURITY.md).
