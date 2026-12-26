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
    private static final Pattern S1_VIEW_TID = Pattern.compile("tid=(\\d+)");

    private FeedCachePolicy() {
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

    // Discuz includes both the thread page and the referring board page in a thread URL.
    // Normalize only the identity used for merging. Keep the original link on TopicSummary.
    static String topicKey(TopicSummary topic) {
        if ("s1".equals(topic.siteId) && topic.url != null) {
            Matcher thread = S1_THREAD.matcher(topic.url);
            if (thread.matches()) { return "s1:tid:" + thread.group(1); }
            if (topic.url.startsWith(S1_VIEW)) {
                int end = topic.url.indexOf('#');
                String query = topic.url.substring(S1_VIEW.length(), end < 0 ? topic.url.length() : end);
                boolean viewThread = false;
                String tid = null;
                for (String parameter : query.split("&")) {
                    if ("mod=viewthread".equals(parameter)) { viewThread = true; }
                    Matcher id = S1_VIEW_TID.matcher(parameter);
                    if (id.matches()) { tid = id.group(1); }
                }
                if (viewThread && tid != null) { return "s1:tid:" + tid; }
            }
        }
        return topic.siteId + ":url:" + topic.url;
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
