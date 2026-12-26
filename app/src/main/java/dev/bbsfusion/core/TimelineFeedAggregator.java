package dev.bbsfusion.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class TimelineFeedAggregator {
    private static final int DEFAULT_TARGET_TOPIC_COUNT = 100;
    private static final int DEFAULT_MAX_PAGES_PER_SOURCE = 5;
    private static final int DEFAULT_MAX_VISIBLE_TOPIC_COUNT = 200;

    private TimelineFeedAggregator() {
    }

    public static Result load(List<BoardDefinition> boards, PageFetcher fetcher) {
        return load(
                boards,
                fetcher,
                DEFAULT_TARGET_TOPIC_COUNT,
                DEFAULT_MAX_PAGES_PER_SOURCE,
                DEFAULT_MAX_VISIBLE_TOPIC_COUNT
        );
    }

    public static Result load(
            List<BoardDefinition> boards,
            PageFetcher fetcher,
            int targetTopicCount,
            int maxPagesPerSource,
            int maxVisibleTopicCount
    ) {
        return newSession(boards).load(fetcher, targetTopicCount, maxPagesPerSource, maxVisibleTopicCount);
    }

    public static Session newSession(List<BoardDefinition> boards) {
        return new Session(boards);
    }

    /** Retains page cursors and fetched topics until the user explicitly refreshes the group. */
    public static final class Session {
        private final List<SourceState> sources = new ArrayList<>();
        private final Set<String> displayedKeys = new HashSet<>();

        private Session(List<BoardDefinition> boards) {
            if (boards == null) {
                return;
            }
            Map<String, BoardDefinition> uniqueBoards = new LinkedHashMap<>();
            for (BoardDefinition board : boards) {
                uniqueBoards.put(board.key(), board);
            }
            for (BoardDefinition board : uniqueBoards.values()) {
                sources.add(new SourceState(board));
            }
        }

        /** maxPagesPerSource limits additional requests in this call, not the lifetime of a source. */
        public synchronized Result load(
                PageFetcher fetcher,
                int targetTopicCount,
                int maxPagesPerSource,
                int maxVisibleTopicCount
        ) {
            List<String> failures = new ArrayList<>();
            Set<String> verificationSites = new LinkedHashSet<>();
            for (SourceState source : sources) {
                source.beginLoad(maxPagesPerSource);
                if (source.pagesFetched == 0 || source.retryPending) {
                    source.loadNext(fetcher, failures, verificationSites);
                }
            }

            long watermark;
            Map<String, TopicSummary> merged;
            while (true) {
                watermark = watermarkMillis(sources);
                // Merge first so an untimed copy cannot slip past a known date's cutoff.
                merged = mergeTopics(sources);
                int timed = 0;
                int untimed = 0;
                for (TopicSummary topic : merged.values()) {
                    if (topic.sortTimeMillis <= 0L) { untimed++; }
                    else if (topic.sortTimeMillis >= watermark) { timed++; }
                }
                if (timed >= targetTopicCount) {
                    break;
                }
                SourceState source = sourceBlockingWatermark(sources, watermark);
                if (source == null && timed + untimed < targetTopicCount) {
                    source = untimedSource(sources);
                }
                if (source == null) {
                    break;
                }
                source.loadNext(fetcher, failures, verificationSites);
            }

            // Recovery can raise the watermark until a busy board catches up. Keep
            // previously shown rows without counting them toward the next page target.
            List<TopicSummary> visible = new ArrayList<>();
            for (Map.Entry<String, TopicSummary> entry : merged.entrySet()) {
                TopicSummary topic = entry.getValue();
                if (topic.sortTimeMillis <= 0L || topic.sortTimeMillis >= watermark
                        || displayedKeys.contains(entry.getKey())) {
                    visible.add(topic);
                }
            }
            List<TopicSummary> ordered = FeedOrdering.order(visible);
            int visibleLimit = Math.max(0, maxVisibleTopicCount);
            if (ordered.size() > visibleLimit) {
                ordered = new ArrayList<>(ordered.subList(0, visibleLimit));
            }
            displayedKeys.clear();
            for (TopicSummary topic : ordered) { displayedKeys.add(FeedCachePolicy.topicKey(topic)); }
            boolean hasMore = merged.size() > ordered.size();
            for (SourceState source : sources) {
                // A request budget or a transient failure is not evidence that the site has ended.
                hasMore |= !source.exhausted;
            }
            return new Result(ordered, failures, watermark == Long.MIN_VALUE ? 0L : watermark, hasMore,
                    verificationSites.isEmpty() ? null : verificationSites.iterator().next());
        }
    }

    private static SourceState sourceBlockingWatermark(List<SourceState> sources, long watermark) {
        for (SourceState source : sources) {
            if (source.canLoadMore() && source.hasTimedTopics() && source.tailTimeMillis() == watermark) {
                return source;
            }
        }
        return null;
    }

    private static SourceState untimedSource(List<SourceState> sources) {
        for (SourceState source : sources) {
            if (source.canLoadMore() && !source.hasTimedTopics()) {
                return source;
            }
        }
        return null;
    }

    private static long watermarkMillis(List<SourceState> sources) {
        long watermark = Long.MIN_VALUE;
        for (SourceState source : sources) {
            // A failed source can no longer advance this batch's boundary. Keep its fetched
            // topics, let the others fill the feed and retry the failed page on explicit retry.
            if (source.exhausted || source.failedThisLoad || !source.hasTimedTopics()) {
                continue;
            }
            watermark = Math.max(watermark, source.tailTimeMillis());
        }
        return watermark;
    }

    private static Map<String, TopicSummary> mergeTopics(List<SourceState> sources) {
        Map<String, TopicSummary> byKey = new LinkedHashMap<>();
        for (SourceState source : sources) {
            for (Map.Entry<String, TopicSummary> entry : source.topicsByKey.entrySet()) {
                FeedCachePolicy.putNewest(byKey, entry.getKey(), entry.getValue());
            }
        }
        return byKey;
    }

    private static String concise(String message) {
        if (message == null || message.trim().isEmpty()) {
            return "未知错误";
        }
        String cleaned = message.replace('\u00a0', ' ').replaceAll("\\s+", " ").trim();
        int maxLength = 80;
        if (cleaned.length() > maxLength) {
            return cleaned.substring(0, maxLength) + "...";
        }
        return cleaned;
    }

    public interface PageFetcher {
        List<TopicSummary> fetch(BoardDefinition board, int page) throws Exception;
    }

    public static final class Result {
        public final List<TopicSummary> topics;
        public final List<String> failures;
        public final long watermarkMillis;
        public final boolean hasMore;
        public final String verificationSiteId;

        Result(List<TopicSummary> topics, List<String> failures, long watermarkMillis, boolean hasMore,
               String verificationSiteId) {
            this.topics = Collections.unmodifiableList(new ArrayList<>(topics));
            this.failures = Collections.unmodifiableList(new ArrayList<>(failures));
            this.watermarkMillis = watermarkMillis;
            this.hasMore = hasMore;
            this.verificationSiteId = verificationSiteId;
        }
    }

    private static final class SourceState {
        final BoardDefinition board;
        final Map<String, TopicSummary> topicsByKey = new LinkedHashMap<>();
        int pagesFetched;
        boolean exhausted;
        int remainingRequests;
        boolean failedThisLoad;
        boolean retryPending;
        long oldestPageTail = Long.MAX_VALUE;
        Set<String> previousPageKeys = Collections.emptySet();
        boolean previousPageOverlapped;

        SourceState(BoardDefinition board) {
            this.board = board;
        }

        void beginLoad(int maxPagesPerSource) {
            remainingRequests = Math.max(0, maxPagesPerSource);
            failedThisLoad = false;
        }

        boolean canLoadMore() {
            return !exhausted && !failedThisLoad && remainingRequests > 0
                    && !Thread.currentThread().isInterrupted();
        }

        boolean hasTimedTopics() {
            return tailTimeMillis() != Long.MIN_VALUE;
        }

        long tailTimeMillis() {
            // A reply can update a duplicate topic on a later page. That must not move
            // an already-covered timeline boundary forward and hide visible topics.
            return oldestPageTail == Long.MAX_VALUE ? Long.MIN_VALUE : oldestPageTail;
        }

        void loadNext(PageFetcher fetcher, List<String> failures, Set<String> verificationSites) {
            if (!canLoadMore()) {
                return;
            }
            // Don't keep requesting other boards on a site awaiting user verification.
            if (verificationSites.contains(board.siteId)) {
                failedThisLoad = true;
                retryPending = true;
                return;
            }

            int page = pagesFetched + 1;
            List<TopicSummary> pageTopics;
            remainingRequests--;
            try {
                pageTopics = fetcher.fetch(board, page);
            } catch (Exception error) {
                if (error instanceof SiteVerificationRequired) {
                    verificationSites.add(board.siteId);
                }
                failures.add(board.sourceLabel + " 第 " + page + " 页：" + concise(error.getMessage()));
                failedThisLoad = true;
                retryPending = true;
                return;
            }
            pagesFetched = page;
            retryPending = false;

            if (pageTopics == null || pageTopics.isEmpty()) {
                exhausted = true;
                return;
            }

            int previousSize = topicsByKey.size();
            long pageTail = Long.MAX_VALUE;
            Set<String> pageKeys = new LinkedHashSet<>();
            for (TopicSummary topic : pageTopics) {
                String key = FeedCachePolicy.topicKey(topic);
                pageKeys.add(key);
                // A pinned item at the top can be much older than the next page.
                // The last dated row is the point we actually paged down to.
                if (topic.sortTimeMillis > 0L) {
                    pageTail = topic.sortTimeMillis;
                }
                FeedCachePolicy.putNewest(topicsByKey, key, topic);
            }
            oldestPageTail = Math.min(oldestPageTail, pageTail);

            // A shifting page boundary can return a subset of already-read rows.
            // Allow one such overlap, but stop on a repeated page or a second overlap.
            boolean overlapped = topicsByKey.size() == previousSize;
            exhausted = overlapped && (previousPageOverlapped || pageKeys.equals(previousPageKeys));
            previousPageOverlapped = overlapped;
            previousPageKeys = pageKeys;
        }
    }
}
