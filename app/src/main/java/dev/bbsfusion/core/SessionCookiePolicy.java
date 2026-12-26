package dev.bbsfusion.core;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** Cookie deletion must match the stored domain and path, not only its name. */
public final class SessionCookiePolicy {
    private SessionCookiePolicy() { }

    /** CookieManager only returns cookies that match the host and request path. */
    public static Set<String> candidateUrls(ForumConnector connector) {
        Set<String> urls = new LinkedHashSet<>();
        for (String url : new String[]{connector.homeUrl(), connector.loginUrl()}) {
            if (url != null && !url.isEmpty()) {
                urls.add(url);
                urls.add(URI.create(url).resolve("/").toString());
            }
        }
        switch (connector.id()) {
            case "s1":
                urls.add(S1LegacyCookieMigration.FORUM_URL);
                urls.add(S1LegacyCookieMigration.IMAGE_URL);
                urls.add("https://stage1st.com/2b/forum.php");
                urls.add("https://www.stage1st.com/");
                urls.add("https://www.stage1st.com/2b/");
                break;
            case "nga":
                urls.add("https://bbs.nga.cn/app_api.php");
                urls.add("https://bbs.nga.cn/read.php");
                urls.add("https://ngabbs.com/");
                urls.add("https://ngabbs.com/app_api.php");
                urls.add("https://www.nga.cn/");
                urls.add("https://nga.178.com/");
                break;
            case "v2ex":
                urls.add("https://v2ex.com/");
                urls.add("https://v2ex.com/api/topics/latest.json");
                urls.add("https://v2ex.com/api/topics/show.json");
                urls.add("https://v2ex.com/api/replies/show.json");
                urls.add("https://v2ex.com/api/nodes/all.json");
                break;
            case "linuxdo":
                urls.add("https://linux.do/session/");
                urls.add("https://linux.do/t/");
                urls.add("https://linux.do/c/");
                urls.add("https://linux.do/latest.json");
                urls.add("https://linux.do/categories.json");
                break;
        }
        return urls;
    }

    public static final class Deletion {
        public final String url;
        public final String header;

        private Deletion(String url, String header) {
            this.url = url;
            this.header = header;
        }
    }

    public static List<Deletion> deletions(ForumConnector connector, Function<String, String> cookies) {
        List<Deletion> result = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String url : candidateUrls(connector)) {
            Set<String> visible = names(cookies.apply(url));
            if (visible.isEmpty()) {
                continue;
            }
            String host = URI.create(url).getHost();
            Set<String> domains = new LinkedHashSet<>();
            domains.add(""); // Host-only
            domains.add(host);
            int dot = host.indexOf('.');
            if (dot >= 0 && host.indexOf('.', dot + 1) >= 0) {
                domains.add(host.substring(dot + 1));
            }
            for (String path : pathsFor(url)) {
                for (String domain : domains) {
                    for (String name : visible) {
                        String expired = expiredCookie(name, path, domain);
                        // A parent-domain cookie can be visible on several subdomains. Host-only
                        // cookies have no Domain attribute, so include their host in the key.
                        String key = domain.isEmpty() ? host + ":" + expired : expired;
                        if (!expired.isEmpty() && seen.add(key)) {
                            result.add(new Deletion(url, expired));
                        }
                    }
                }
            }
        }
        return result;
    }

    public static Set<String> pathsFor(String url) {
        Set<String> paths = new LinkedHashSet<>();
        paths.add("/");
        try {
            String path = URI.create(url).getRawPath();
            if (path == null || !path.startsWith("/")) {
                return paths;
            }
            // Include both the explicit Path value and every possible default directory path.
            paths.add(path);
            for (int slash = path.indexOf('/', 1); slash >= 0; slash = path.indexOf('/', slash + 1)) {
                paths.add(path.substring(0, slash));
                paths.add(path.substring(0, slash + 1));
            }
        } catch (IllegalArgumentException ignored) {
            // The root remains safe for a malformed optional URL.
        }
        return paths;
    }

    public static Set<String> names(String header) {
        Set<String> names = new LinkedHashSet<>();
        if (header == null) {
            return names;
        }
        for (String part : header.split(";")) {
            int equals = part.indexOf('=');
            if (equals > 0) {
                String name = part.substring(0, equals).trim();
                if (name.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+")) {
                    names.add(name);
                }
            }
        }
        return names;
    }

    public static String expiredCookie(String name, String path, String domain) {
        if (name.startsWith("__Host-") && (!"/".equals(path) || !domain.isEmpty())) {
            return "";
        }
        return name + "=; Path=" + path
                + "; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Secure; HttpOnly"
                + (domain.isEmpty() ? "" : "; Domain=" + domain);
    }
}
