package dev.bbsfusion.core;

import java.io.IOException;

/** Resolves a single user-initiated jump using the site's pagination and floor numbers. */
public final class TopicNavigation {
    private static final int MAX_FLOOR_PROBES = 32;
    private static final int MAX_END_PROBES = 6;

    private TopicNavigation() {}

    public interface PageFetcher {
        TopicDetail fetch(int page) throws IOException;
    }

    /** A completed search without a destination. Retrying the same request won't help. */
    public static final class DestinationUnavailable extends IOException {
        private DestinationUnavailable(String message) { super(message); }
    }

    public static TopicDetail findFloor(TopicDetail current, int floor, PageFetcher fetcher)
            throws IOException {
        if (floor <= 0) { throw new IOException("请输入有效的楼层号。"); }
        Location location = locate(current, floor);
        if (location == Location.FOUND) { return current; }
        if (floor == 1) {
            TopicDetail first = current.pageNumber == 1 ? current : fetcher.fetch(1);
            Location opener = locate(first, 1);
            // Only a wholly unnumbered thread can use reading order for the opener.
            if (first.pageNumber == 1 && !first.posts.isEmpty() && (opener == Location.FOUND
                    || opener == Location.UNKNOWN && location == Location.UNKNOWN)) {
                return first;
            }
            throw floorNotFound(1);
        }
        if (location == Location.GAP) { throw floorNotFound(floor); }
        if (current.lastPage == 0 && current.pageSize == 0) {
            if (!current.hasMore) { throw floorNotFound(floor); }
            throw new DestinationUnavailable("原站没有提供足够的分页信息，可在原站查找这一楼。");
        }

        // Floor numbers can have holes. Probe the estimated page first, then narrow
        // the search using the actual range of each page, including the current one.
        long low = location == Location.LATER ? current.pageNumber + 1L : 1;
        long high = location == Location.EARLIER ? current.pageNumber - 1L : current.lastPage;
        int estimate = current.pageSize == 0 ? 0 : (floor - 1) / current.pageSize + 1;
        if (current.lastPage == 0) {
            // Without a reliable upper bound, only try the one arithmetic estimate.
            low = high = estimate;
        }
        for (int i = 0; i < MAX_FLOOR_PROBES && low <= high; i++) {
            int page = (int) (i == 0 && estimate > 0
                    ? Math.min(high, Math.max(low, estimate)) : (low + high) / 2);
            if (page == current.pageNumber) { break; }
            TopicDetail result = fetcher.fetch(page);
            Location target = locate(result, floor);
            if (target == Location.FOUND) { return result; }
            if (result.pageNumber != page) { break; }
            if (target == Location.EARLIER) {
                high = page - 1L;
            } else if (target == Location.LATER) {
                low = page + 1L;
            } else { break; }
        }
        throw floorNotFound(floor);
    }

    public static TopicDetail findLastPage(TopicDetail current, PageFetcher fetcher)
            throws IOException {
        TopicDetail detail = current;
        for (int i = 0; i < MAX_END_PROBES && detail.hasMore; i++) {
            int page = detail.lastPage > detail.pageNumber ? detail.lastPage : detail.pageNumber + 1;
            if (page <= detail.pageNumber) { break; }
            TopicDetail next = fetcher.fetch(page);
            if (next.posts.isEmpty() || next.pageNumber < detail.pageNumber) { break; }
            if (next.pageNumber == detail.pageNumber && next.hasMore) { break; }
            detail = next;
        }
        if (detail.isConfirmedLastPage()) { return detail; }
        throw new DestinationUnavailable("无法确认末页，可在原站查看最后一楼。");
    }

    private enum Location { FOUND, EARLIER, LATER, GAP, UNKNOWN }

    private static Location locate(TopicDetail detail, int floor) {
        int first = Integer.MAX_VALUE;
        int last = 0;
        for (Post post : detail.posts) {
            int number = post.floorNumber;
            if (number == floor) { return Location.FOUND; }
            if (number > 0) {
                first = Math.min(first, number);
                last = Math.max(last, number);
            }
        }
        if (last == 0) { return Location.UNKNOWN; }
        if (floor < first) { return Location.EARLIER; }
        if (floor > last) { return Location.LATER; }
        return Location.GAP;
    }

    private static DestinationUnavailable floorNotFound(int floor) {
        return new DestinationUnavailable("未找到第 " + floor + " 楼。");
    }
}
