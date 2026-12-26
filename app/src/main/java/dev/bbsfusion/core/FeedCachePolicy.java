package dev.bbsfusion.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class FeedCachePolicy {
    private static final Pattern S1_THREAD = Pattern.compile(
            "https://stage1st\\.com/2b/thread-(\\d+)-\\d+-\\d+\\.html(?:[?#].*)?");
    private static final String S1_VIEW = "https://stage1st.com/2b/forum.php?";
    private static final String NGA_VIEW = "https://bbs.nga.cn/read.php?";
    private static final Pattern THREAD_ID = Pattern.compile("tid=(\\d+)");
    private static final Pattern V2EX_THREAD = Pattern.compile(
            "https://(?:www\\.)?v2ex\\.com/t/(\\d+)/?(?:[?#].*)?");
    private static final Pattern LINUXDO_THREAD = Pattern.compile(
            "https://linux\\.do/t/(?:(?!\\d+/)[^/?#]+/)?(\\d+)(?:/\\d+)?/?(?:[?#].*)?");

    private FeedCachePolicy() {
    }

    /** Count fresh rows, not the old cache. A failed board must not stall a full batch. */
    public static int nextTarget(int requested, int fetched, boolean failed, int step, int limit) {
        return failed && fetched < requested ? requested : Math.min(limit, requested + step);
    }

    /** Preserve the first visible topic through a merge, even if its position or URL changed. */
    public static int positionAfterMerge(List<TopicSummary> previous, int first, List<TopicSummary> updated) {
        if (first < 0 || first >= previous.size() || updated.isEmpty()) { return 0; }
        String key = topicKey(previous.get(first));
        for (int i = 0; i < updated.size(); i++) {
            if (key.equals(topicKey(updated.get(i)))) { return i; }
        }
        return Math.min(first, updated.size() - 1);
    }

    public static String key(SubscriptionGroup group) {
        if (group == null) { return ""; }
        List<String> boards = new ArrayList<>();
        for (BoardDefinition board : group.boards) {
            boards.add(part(board.key()) + part(board.url) + part(board.referrer) + part(board.sourceLabel));
        }
        Collections.sort(boards);
        return part(group.id) + boards;
    }

    private static String part(String value) {
        return value.length() + ":" + value;
    }

    /** Stable identity for merging and restoring scroll positions. Keep the original URL for reading. */
    public static String topicKey(TopicSummary topic) {
        String url = topic.url;
        String id = null;
        if (url != null && "s1".equals(topic.siteId)) {
            id = url.startsWith(S1_VIEW) ? queryThreadId(url, S1_VIEW, true) : pathThreadId(url, S1_THREAD);
        } else if (url != null && "nga".equals(topic.siteId) && url.startsWith(NGA_VIEW)) {
            id = queryThreadId(url, NGA_VIEW, false);
        } else if (url != null && "v2ex".equals(topic.siteId)) {
            id = pathThreadId(url, V2EX_THREAD);
        } else if (url != null && "linuxdo".equals(topic.siteId)) {
            id = pathThreadId(url, LINUXDO_THREAD);
        }
        return topic.siteId + (id == null ? ":url:" + url : ":tid:" + id);
    }

    private static String pathThreadId(String url, Pattern pattern) {
        Matcher thread = pattern.matcher(url);
        return thread.matches() ? thread.group(1) : null;
    }

    private static String queryThreadId(String url, String prefix, boolean requireViewThread) {
        int end = url.indexOf('#');
        String query = url.substring(prefix.length(), end < 0 ? url.length() : end);
        boolean viewThread = false;
        String tid = null;
        for (String parameter : query.split("&")) {
            if ("mod=viewthread".equals(parameter)) { viewThread = true; }
            if (!parameter.startsWith("tid=")) { continue; }
            Matcher id = THREAD_ID.matcher(parameter);
            if (tid != null || !id.matches()) { return null; }
            tid = id.group(1);
        }
        return requireViewThread && !viewThread ? null : tid;
    }

    static void putNewest(Map<String, TopicSummary> byKey, String key, TopicSummary topic) {
        TopicSummary existing = byKey.get(key);
        if (existing == null || topic.sortTimeMillis >= existing.sortTimeMillis) {
            byKey.put(key, topic);
        }
    }

    /** Keep readable content during transient failures; successful refreshes can remove old topics. */
    public static List<TopicSummary> updated(List<TopicSummary> previous, List<TopicSummary> fetched,
                                              boolean hasFailures) {
        if (!hasFailures || previous == null || previous.isEmpty()) {
            return new ArrayList<>(fetched);
        }
        Map<String, TopicSummary> merged = new LinkedHashMap<>();
        for (TopicSummary topic : previous) { putNewest(merged, topicKey(topic), topic); }
        for (TopicSummary topic : fetched) { putNewest(merged, topicKey(topic), topic); }
        return FeedOrdering.order(new ArrayList<>(merged.values()));
    }
}
