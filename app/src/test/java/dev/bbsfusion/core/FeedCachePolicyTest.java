package dev.bbsfusion.core;

import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

public final class FeedCachePolicyTest {
    private BoardDefinition board(String id, String url) {
        return new BoardDefinition("s1", id, id, url, "https://example.test", id);
    }

    @Test public void boardChangesInvalidateCacheEvenWithSameGroupId() {
        SubscriptionGroup original = new SubscriptionGroup("g", "Group", Arrays.asList(board("1", "https://example.test/1")));
        SubscriptionGroup changed = new SubscriptionGroup("g", "Group", Arrays.asList(board("2", "https://example.test/2")));
        assertNotEquals(FeedCachePolicy.key(original), FeedCachePolicy.key(changed));
        SubscriptionGroup newUrl = new SubscriptionGroup("g", "Group", Arrays.asList(board("1", "https://example.test/new")));
        assertNotEquals(FeedCachePolicy.key(original), FeedCachePolicy.key(newUrl));
    }

    @Test public void renamingOrReorderingDoesNotDiscardUnchangedFeed() {
        BoardDefinition a = board("a", "https://example.test/a");
        BoardDefinition b = board("b", "https://example.test/b");
        assertEquals(FeedCachePolicy.key(new SubscriptionGroup("g", "Before", Arrays.asList(a,b))),
                FeedCachePolicy.key(new SubscriptionGroup("g", "After", Arrays.asList(b,a))));
    }

    @Test public void failedRefreshKeepsOldContentAndUpdatesSuccessfulTopics() {
        TopicSummary old = new TopicSummary("s1", "old", "url", "", 1);
        TopicSummary updated = new TopicSummary("s1", "new", "url", "", 2);
        List<TopicSummary> previous = Collections.singletonList(old);
        assertEquals(previous, FeedCachePolicy.updated(previous, Collections.emptyList(), true));
        assertEquals(Collections.singletonList(updated), FeedCachePolicy.updated(previous, Collections.singletonList(updated), true));
        assertTrue(FeedCachePolicy.updated(previous, Collections.emptyList(), false).isEmpty());
    }

    @Test public void partialRefreshDoesNotReplaceNewerActivityWithAStaleOrUntimedDuplicate() {
        TopicSummary recent = new TopicSummary("s1", "recent", "url", "", 10);
        TopicSummary stale = new TopicSummary("s1", "stale", "url", "", 5);
        TopicSummary untimed = new TopicSummary("s1", "untimed", "url", "");
        TopicSummary other = new TopicSummary("nga", "other", "url", "", 9);
        List<TopicSummary> previous = Collections.singletonList(recent);
        assertEquals(Arrays.asList(recent, other),
                FeedCachePolicy.updated(previous, Arrays.asList(stale, other), true));
        assertEquals(previous, FeedCachePolicy.updated(previous, Collections.singletonList(untimed), true));
        assertEquals(Collections.singletonList(untimed),
                FeedCachePolicy.updated(previous, Collections.singletonList(untimed), false));
    }

    @Test public void s1ThreadKeysAreLimitedToRecognizedThreadUrlsOnTheForumHost() {
        String link = "https://stage1st.com/2b/thread-123-1-1.html";
        String forum = "https://stage1st.com/2b/forum.php?";
        String key = FeedCachePolicy.topicKey(new TopicSummary("s1", "", link, ""));
        assertNotEquals(key, FeedCachePolicy.topicKey(new TopicSummary("nga", "", link, "")));
        for (String other : Arrays.asList(link.replace("123", "1234"), link.replace("stage1st.com", "example.test"),
                forum + "mod=forumdisplay&tid=123", forum + "mod=viewthread&stid=123",
                forum + "mod=viewthread#&tid=123")) {
            assertNotEquals(key, FeedCachePolicy.topicKey(new TopicSummary("s1", "", other, "")));
        }
    }
}
