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

    @Test public void oneFailingBoardCannotBlockPaginationOfOtherBoards() {
        assertEquals(240, FeedCachePolicy.nextTarget(120, 120, true, 120, 480));
        assertEquals(240, FeedCachePolicy.nextTarget(240, 150, true, 120, 480));
        assertEquals(360, FeedCachePolicy.nextTarget(240, 150, false, 120, 480));
        assertEquals(480, FeedCachePolicy.nextTarget(480, 480, true, 120, 480));
    }

    @Test public void keepsScrolledTopicWhenEarlierRowsAreInsertedOrRemoved() {
        TopicSummary a = new TopicSummary("s1", "a", "https://stage1st.com/2b/thread-11-1-1.html", "");
        TopicSummary b = new TopicSummary("s1", "b", "https://stage1st.com/2b/thread-12-1-1.html", "");
        TopicSummary newerB = new TopicSummary("s1", "b2", "https://stage1st.com/2b/forum.php?mod=viewthread&tid=12", "");
        TopicSummary c = new TopicSummary("nga", "c", "https://bbs.nga.cn/read.php?tid=12", "");
        assertEquals(2, FeedCachePolicy.positionAfterMerge(Arrays.asList(a, b), 1, Arrays.asList(c, a, newerB)));
        assertEquals(0, FeedCachePolicy.positionAfterMerge(Arrays.asList(a, b), 1, Arrays.asList(newerB, c)));
        assertEquals(0, FeedCachePolicy.positionAfterMerge(Arrays.asList(a, b), 1, Collections.singletonList(a)));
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

    @Test public void partialRefreshMergesOfficialLinksWithDifferentSlugsPagesAndReplyFragments() {
        String[][] links = {
                {"v2ex", "https://www.v2ex.com/t/123#reply2", "https://v2ex.com/t/123?p=1#reply5"},
                {"linuxdo", "https://linux.do/t/topic/123", "https://linux.do/t/new-name/123/2"},
                {"linuxdo", "https://linux.do/t/123", "https://linux.do/t/topic/123?u=user"},
                {"nga", "https://bbs.nga.cn/read.php?tid=123", "https://bbs.nga.cn/read.php?fid=4&tid=123&page=2"}
        };
        for (String[] row : links) {
            TopicSummary old = new TopicSummary(row[0], "old", row[1], "", 100);
            TopicSummary latest = new TopicSummary(row[0], "latest", row[2], "", 200);
            assertEquals(row[0], Collections.singletonList(latest),
                    FeedCachePolicy.updated(Collections.singletonList(old), Collections.singletonList(latest), true));
            assertNotEquals(FeedCachePolicy.topicKey(old), FeedCachePolicy.topicKey(
                    new TopicSummary(row[0], "", row[2].replace("123", "124"), "")));
            assertNotEquals(FeedCachePolicy.topicKey(old), FeedCachePolicy.topicKey(
                    new TopicSummary(row[0], "", row[2].replace("https://", "https://example.test/"), "")));
        }
    }

    @Test public void ignoresTopicIdsInUnrelatedParametersAndPaths() {
        String url = "https://bbs.nga.cn/read.php?";
        String key = FeedCachePolicy.topicKey(new TopicSummary("nga", "", url + "tid=123", ""));
        for (String query : Arrays.asList("stid=123", "fid=12#&tid=123", "tid=123&tid=321")) {
            assertNotEquals(key, FeedCachePolicy.topicKey(new TopicSummary("nga", "", url + query, "")));
        }
        assertNotEquals(FeedCachePolicy.topicKey(new TopicSummary("linuxdo", "", "https://linux.do/t/123", "")),
                FeedCachePolicy.topicKey(new TopicSummary("linuxdo", "", "https://linux.do/t/456/123", "")));
    }
}
