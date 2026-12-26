package dev.bbsfusion.site;

import android.webkit.CookieManager;
import dev.bbsfusion.core.HttpUrlResolver;
import dev.bbsfusion.core.SiteVerificationRequired;

import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.Map;

final class NetworkClient {
    private static final int TIMEOUT_MILLIS = 15000;
    private static final int MAX_BODY_SIZE = 3 * 1024 * 1024;
    private static final int MAX_REDIRECTS = 8;
    private static final String LOGIN_REQUIRED = "需要登录：请在首页的“会话管理”中登录对应论坛，再返回刷新。";
    private static final String USER_AGENT =
            "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36 BBSFusion/0.1";
    private static final String DESKTOP_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/126.0 Safari/537.36 BBSFusion/0.1";
    private static final String NGA_APP_USER_AGENT = "NGA_skull/6.0.5(iPhone10,3;iOS 12.0.1)";

    static {
        System.setProperty("java.net.preferIPv4Stack", "true");
        System.setProperty("java.net.preferIPv6Addresses", "false");
    }

    private NetworkClient() {
    }

    static Document get(String url, String referrer) throws IOException {
        return get(url, referrer, false);
    }

    static Document getDesktop(String url, String referrer) throws IOException {
        return get(url, referrer, true);
    }

    static JSONObject getJsonObject(String url, String referrer) throws IOException {
        String body = getBody(url, referrer, true, "application/json,text/plain,*/*");
        try {
            return new JSONObject(body);
        } catch (JSONException error) {
            throw new IOException("JSON 返回无法解析。", error);
        }
    }

    static JSONArray getJsonArray(String url, String referrer) throws IOException {
        String body = getBody(url, referrer, true, "application/json,text/plain,*/*");
        try {
            return new JSONArray(body);
        } catch (JSONException error) {
            throw new IOException("JSON 返回无法解析。", error);
        }
    }

    static Document getXml(String url, String referrer) throws IOException {
        String body = getBody(url, referrer, true, "application/rss+xml,application/xml,text/xml,*/*");
        return Jsoup.parse(body, url, Parser.xmlParser());
    }

    static JSONObject postNgaApi(String actionUrl, Map<String, String> formData) throws IOException {
        Connection.Response response = request(
                actionUrl, null, false, "application/json,text/plain,*/*", formData
        );

        try {
            JSONObject json = new JSONObject(response.readBody());
            int code = json.optInt("code", 0);
            if (code != 0) {
                String message = json.optString("msg", "接口返回错误");
                if (message.contains("未登录")) {
                    throw new IOException(LOGIN_REQUIRED);
                }
                throw new IOException(message);
            }
            return json;
        } catch (JSONException error) {
            throw new IOException("NGA 接口返回无法解析。", error);
        }
    }

    private static Document get(String url, String referrer, boolean desktop) throws IOException {
        Connection.Response response = request(url, referrer, desktop,
                "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8", null);

        Document document = response.parse();
        throwIfAccessBlocked(document);
        return document;
    }

    private static String getBody(
            String url,
            String referrer,
            boolean desktop,
            String accept
    ) throws IOException {
        Connection.Response response = request(url, referrer, desktop, accept, null);
        return response.readBody();
    }

    private static Connection baseConnection(String url, String referrer, boolean desktop) {
        Connection connection = Jsoup.connect(url)
                .userAgent(desktop ? DESKTOP_USER_AGENT : USER_AGENT)
                .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.6")
                .timeout(TIMEOUT_MILLIS)
                .maxBodySize(MAX_BODY_SIZE)
                .followRedirects(false)
                .ignoreContentType(true)
                .ignoreHttpErrors(true);
        if (referrer != null && !referrer.trim().isEmpty()) {
            connection.referrer(referrer);
        }
        return connection;
    }

    private static Connection.Response request(
            String url,
            String referrer,
            boolean desktop,
            String accept,
            Map<String, String> formData
    ) throws IOException {
        checkCancelled();
        CookieManager cookieManager = CookieManager.getInstance();
        try {
            return execute(url, referrer, desktop, accept, formData, new CookieStore() {
                @Override
                public String get(String targetUrl) {
                    return cookieManager.getCookie(targetUrl);
                }

                @Override
                public void set(String targetUrl, String header) {
                    cookieManager.setCookie(targetUrl, header);
                }
            }, Connection::execute);
        } finally {
            cookieManager.flush();
        }
    }

    // Each redirect gets a fresh connection and cookies selected for that URL only.
    // Never let a transport copy a manually supplied Cookie header to the next host.
    static Connection.Response execute(
            String url,
            String referrer,
            boolean desktop,
            String accept,
            Map<String, String> formData,
            CookieStore cookies,
            ResponseFetcher fetcher
    ) throws IOException {
        URI original = webUri(url);
        URI current = original;
        String currentReferrer = referrer;
        boolean post = formData != null;
        for (int redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
            checkCancelled();
            String currentUrl = current.toString();
            Connection connection = baseConnection(currentUrl, currentReferrer, desktop)
                    .header("Accept", accept);
            if (post) {
                connection.method(Connection.Method.POST).header("X-User-Agent", NGA_APP_USER_AGENT);
                for (Map.Entry<String, String> entry : formData.entrySet()) {
                    connection.data(entry.getKey(), entry.getValue());
                }
            }
            String cookie = cookies.get(currentUrl);
            if (cookie != null && !cookie.trim().isEmpty()) {
                connection.header("Cookie", cookie);
            }

            checkCancelled();
            Connection.Response response;
            try {
                response = fetcher.fetch(connection);
            } catch (SocketTimeoutException error) {
                throw new IOException("连接超时，请稍后重试。", error);
            } catch (UnknownHostException error) {
                throw new IOException("无法解析站点地址，请检查网络连接。", error);
            }
            if (Thread.currentThread().isInterrupted()) {
                response.bodyStream().close();
                throw new InterruptedIOException("请求已取消。");
            }
            for (String header : response.headers("Set-Cookie")) {
                cookies.set(currentUrl, header);
            }

            int status = response.statusCode();
            boolean redirect = status == 301 || status == 302 || status == 303
                    || status == 307 || status == 308;
            if (!redirect && status < 400) {
                return response;
            }

            // The status and Location are enough. Don't buffer or decode the discarded page.
            response.bodyStream().close();
            if (status == 401) { throw new IOException(LOGIN_REQUIRED); }
            if (status == 403) {
                throw new IOException("原站拒绝访问（HTTP 403）。请在首页“会话管理”检查登录状态，或到原站确认权限。");
            }
            if (status == 429) { throw new IOException("请求过于频繁（HTTP 429），请稍后再试。"); }
            if (status >= 400) { throw new IOException("站点返回 HTTP " + status + "。"); }
            String location = response.header("Location");
            if (location == null || location.trim().isEmpty() || redirects == MAX_REDIRECTS) {
                throw new IOException("站点重定向无效或次数过多。请使用原站打开。");
            }
            URI next;
            try {
                next = webUri(HttpUrlResolver.resolve(current, location.trim()).toString());
            } catch (IllegalArgumentException error) {
                throw new IOException("站点返回了无效的重定向地址。", error);
            }
            if ("https".equalsIgnoreCase(current.getScheme())
                    && !"https".equalsIgnoreCase(next.getScheme())) {
                throw new IOException("已停止从 HTTPS 跳转到不安全连接。请使用原站打开。");
            }
            if (formData != null && !sameOrigin(original, next)) {
                throw new IOException("接口重定向到了其他站点。请使用原站打开。");
            }
            currentReferrer = sameOrigin(current, next) ? currentUrl : null;
            if (status == 301 || status == 302 || status == 303) {
                post = false;
            }
            current = next;
        }
        throw new IOException("站点重定向次数过多。");
    }

    private static void checkCancelled() throws InterruptedIOException {
        // A connector may try another endpoint after catching IOException. Keep the flag set
        // so a destroyed screen cannot start a redirect, fallback or another board request.
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("请求已取消。");
        }
    }

    private static URI webUri(String url) throws IOException {
        try {
            URI uri = URI.create(url);
            String scheme = uri.getScheme();
            if (("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))
                    && uri.getHost() != null && uri.getUserInfo() == null) {
                return uri;
            }
        } catch (IllegalArgumentException ignored) {
            // Report malformed and unsupported targets as a normal fetch failure.
        }
        throw new IOException("站点链接不是有效的 HTTP 或 HTTPS 地址。");
    }

    private static boolean sameOrigin(URI left, URI right) {
        return left.getScheme().equalsIgnoreCase(right.getScheme())
                && left.getHost().equalsIgnoreCase(right.getHost())
                && effectivePort(left) == effectivePort(right);
    }

    private static int effectivePort(URI uri) {
        return uri.getPort() >= 0 ? uri.getPort() : "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    interface CookieStore {
        String get(String url);

        void set(String url, String header);
    }

    interface ResponseFetcher {
        Connection.Response fetch(Connection connection) throws IOException;
    }

    static void throwIfAccessBlocked(Document document) throws IOException {
        String title = document.title() == null ? "" : document.title();
        // A visitor prompt or a discussion about logging in is not an access error.
        if (document.selectFirst("tbody[id^=normalthread_], #threadlist, .threadlist, "
                + ".t_f, [id^=postmessage_], .plc[id^=pid] .message, "
                + ".postcontent, [id^=postcontent], .post_content, .topic-body, article") != null) {
            return;
        }
        // S1 can return a verification screen with HTTP 200 and an empty title.
        if (document.getElementById("captcha-element") != null) {
            throw new SiteVerificationRequired();
        }
        Element notice = document.selectFirst("#messagetext, #messagetext_0, .alert_error, "
                + ".alert_error_login, .permission-denied, #errorbox");
        boolean promptPage = title.trim().startsWith("提示信息");
        String text = notice != null ? notice.text()
                : promptPage && document.body() != null ? document.body().text() : "";
        String normalized = text.toLowerCase(Locale.ROOT);
        String normalizedTitle = title.trim().toLowerCase(Locale.ROOT);
        boolean loginPage = (normalizedTitle.startsWith("登录") || normalizedTitle.startsWith("登陆")
                || normalizedTitle.startsWith("login") || normalizedTitle.startsWith("log in")
                || normalizedTitle.startsWith("sign in"))
                && document.selectFirst("form input[type=password]") != null;
        if (loginPage || text.contains("未登录")
                || text.contains("请登录")
                || text.contains("登录后访问")
                || text.contains("你可能需要")
                && text.contains("登录")
                || normalized.contains("login required")) {
            throw new IOException(LOGIN_REQUIRED);
        }
        if (promptPage) {
            throw new IOException("站点提示：" + concise(text));
        }
    }

    private static String concise(String text) {
        if (text == null) {
            return "页面不可访问。";
        }
        String cleaned = text.replace('\u00a0', ' ')
                .replaceAll("\\s+", " ")
                .trim();
        if (cleaned.isEmpty()) {
            return "页面不可访问。";
        }
        int titleIndex = cleaned.indexOf("提示信息");
        if (titleIndex >= 0) {
            cleaned = cleaned.substring(titleIndex + "提示信息".length()).trim();
        }
        int maxLength = 80;
        if (cleaned.length() > maxLength) {
            return cleaned.substring(0, maxLength) + "...";
        }
        return cleaned;
    }
}
