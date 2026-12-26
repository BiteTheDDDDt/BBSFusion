package dev.bbsfusion.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** A contiguous range of pages. Deleted replies make page offsets differ from floor numbers. */
public final class TopicPages {
    private final List<Post> posts = new ArrayList<>();
    private final List<Integer> starts = new ArrayList<>();
    private int firstPage = 1;
    private TopicDetail latest;
    private boolean numbered;

    public int size() { return posts.size(); }
    public Post get(int position) { return posts.get(position); }
    public TopicDetail latest() { return latest; }
    public int firstPage() { return firstPage; }

    public int pageAt(int position) {
        if (starts.isEmpty() || position <= 0) { return firstPage; }
        int index = Collections.binarySearch(starts, position);
        return firstPage + (index >= 0 ? index : -index - 2);
    }

    public int startOf(int page) {
        int index = page - firstPage;
        return index >= 0 && index < starts.size() ? starts.get(index) : -1;
    }

    public int floorAt(int position) {
        if (numbered || firstPage != 1) { return posts.get(position).floorNumber; }
        return position + 1;
    }

    public int positionForFloor(int floor) {
        for (int i = 0; i < posts.size(); i++) {
            if (floorAt(i) == floor) { return i; }
        }
        return -1;
    }

    /** A forum may repeat the last block of replies without reporting the actual page number. */
    public boolean repeatsLoadedFloors(TopicDetail detail) {
        if (!numbered || detail.posts.isEmpty()) { return false; }
        Set<Integer> remaining = new HashSet<>();
        for (Post post : detail.posts) {
            if (post.floorNumber <= 0) { return false; }
            remaining.add(post.floorNumber);
        }
        for (Post post : posts) {
            if (remaining.remove(post.floorNumber) && remaining.isEmpty()) { return true; }
        }
        return false;
    }

    public void replace(TopicDetail detail) {
        starts.clear();
        starts.add(0);
        posts.clear();
        posts.addAll(detail.posts);
        numbered = detail.posts.stream().anyMatch(post -> post.floorNumber > 0);
        firstPage = detail.pageNumber;
        latest = detail;
    }

    public void prepend(TopicDetail detail) {
        if (detail.pageNumber != firstPage - 1 || detail.posts.isEmpty()) {
            throw new IllegalArgumentException("Expected the preceding page");
        }
        firstPage = detail.pageNumber;
        for (int i = 0; i < starts.size(); i++) { starts.set(i, starts.get(i) + detail.posts.size()); }
        starts.add(0, 0);
        posts.addAll(0, detail.posts);
        numbered |= detail.posts.stream().anyMatch(post -> post.floorNumber > 0);
    }

    public boolean append(TopicDetail detail) {
        if (detail.posts.isEmpty() || detail.pageNumber <= latest.pageNumber) {
            latest = new TopicDetail(latest.title, latest.url, latest.posts, latest.pageNumber,
                    false, detail.lastPage, latest.pageSize);
            return false;
        }
        if (detail.pageNumber != latest.pageNumber + 1) {
            throw new IllegalArgumentException("Expected the following page");
        }
        starts.add(posts.size());
        posts.addAll(detail.posts);
        numbered |= detail.posts.stream().anyMatch(post -> post.floorNumber > 0);
        latest = detail;
        return true;
    }
}
