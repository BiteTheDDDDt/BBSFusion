# Privacy

BBSFusion is designed as a local-only Android app.

- There is no BBSFusion cloud service. BBSFusion does not send your credentials, cookies, forum content, private messages, or browsing history to the app's developers.
- BBSFusion collects no analytics, telemetry, or crash reports. Subscription groups and preferences are stored on the device.
- Login and voting take place on the original forum pages in Android WebView. Android's CookieManager stores cookies locally and supplies matching cookies for forum and image requests. "会话管理" lets you clear cookies for a forum's known domains and paths.
- Selecting a group, requesting a refresh, opening a topic, scrolling for more posts, or jumping to a post can load content from forums and image hosts. Opening or returning to the home screen does not refresh the feed.
- "版本更新" displays the installed version locally. Only tapping "检查更新" requests the latest release from `api.github.com`. The request includes no forum cookies, account details, or installed version. The app compares versions on the device.
- "GitHub 发布页" opens the release page in an external browser. Choosing to open a forum page or image in a browser also passes its URL to the browser.

Forums, image hosts, GitHub, and external browsers have their own privacy policies and terms.
