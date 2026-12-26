package dev.bbsfusion.core;

import org.junit.Test;

import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;

public final class SessionCookiePolicyTest {
    @Test
    public void knownEndpointsCoverImageAndApiDirectoryCookies() {
        assertTrue(SessionCookiePolicy.candidateUrls(ConnectorRegistry.s1())
                .contains(S1LegacyCookieMigration.IMAGE_URL));
        Set<String> nga = SessionCookiePolicy.candidateUrls(ConnectorRegistry.nga());
        assertTrue(nga.contains("https://ngabbs.com/app_api.php"));
        assertTrue(nga.contains("https://bbs.nga.cn/app_api.php"));
        assertTrue(nga.contains("https://bbs.nga.cn/"));
        assertTrue(SessionCookiePolicy.candidateUrls(ConnectorRegistry.byId("v2ex"))
                .contains("https://v2ex.com/api/nodes/all.json"));
        assertTrue(SessionCookiePolicy.candidateUrls(ConnectorRegistry.byId("linuxdo"))
                .contains("https://linux.do/c/"));
    }

    @Test
    public void imageOnlyCookieIsClearedOnlyOnMatchingSiteAndPaths() {
        List<SessionCookiePolicy.Deletion> deletions = SessionCookiePolicy.deletions(
                ConnectorRegistry.s1(), url -> S1LegacyCookieMigration.IMAGE_URL.equals(url)
                        ? "image_pref=old_value" : null);
        assertFalse(deletions.isEmpty());
        assertTrue(deletions.stream().allMatch(item -> item.url.equals(S1LegacyCookieMigration.IMAGE_URL)
                && item.header.startsWith("image_pref=;") && !item.header.contains("old_value")));
        assertTrue(deletions.stream().anyMatch(item -> item.header.contains("Path=/forum;")
                && !item.header.contains("Domain=")));
        assertTrue(deletions.stream().anyMatch(item -> item.header.contains("Path=/forum/;")
                && item.header.contains("Domain=stage1st.com")));
    }

    @Test
    public void sharedDomainDeletionRunsOnceAndHostOnlyDeletionOncePerHost() {
        List<SessionCookiePolicy.Deletion> deletions = SessionCookiePolicy.deletions(
                ConnectorRegistry.s1(), url -> "pref=x; __Host-local=x");
        assertEquals(1, deletions.stream().filter(item -> item.header.equals(
                SessionCookiePolicy.expiredCookie("pref", "/", "stage1st.com"))).count());
        assertEquals(3, deletions.stream().filter(item -> item.header.equals(
                SessionCookiePolicy.expiredCookie("__Host-local", "/", ""))).count());
    }

    @Test
    public void deletionIncludesS1DirectoryAndDefaultCookiePaths() {
        Set<String> paths = SessionCookiePolicy.pathsFor("https://stage1st.com/2b/member.php?mod=logging");
        assertTrue(paths.contains("/"));
        assertTrue(paths.contains("/2b"));
        assertTrue(paths.contains("/2b/"));
        assertTrue(paths.contains("/2b/member.php"));
        assertFalse(paths.stream().anyMatch(path -> path.contains("?")));
        assertTrue(SessionCookiePolicy.pathsFor("https://v2ex.com/api/topics/show.json").contains("/api/topics"));
    }

    @Test
    public void cookieNamesAreDeduplicatedWithoutIncludingValues() {
        Set<String> names = SessionCookiePolicy.names("session=a=b; token=secret; session=other; invalid name=x");
        assertEquals(2, names.size());
        assertTrue(names.contains("session"));
        assertTrue(names.contains("token"));
    }

    @Test
    public void prefixedCookiesHaveValidDeletionAttributes() {
        String host = SessionCookiePolicy.expiredCookie("__Host-session", "/", "");
        assertTrue(host.contains("Secure"));
        assertTrue(host.contains("Max-Age=0"));
        assertFalse(host.contains("Domain="));
        assertEquals("", SessionCookiePolicy.expiredCookie("__Host-session", "/2b/", ""));
        assertEquals("", SessionCookiePolicy.expiredCookie("__Host-session", "/", "stage1st.com"));
        assertTrue(SessionCookiePolicy.expiredCookie("session", "/2b/", ".stage1st.com").contains("Path=/2b/"));
    }
}
