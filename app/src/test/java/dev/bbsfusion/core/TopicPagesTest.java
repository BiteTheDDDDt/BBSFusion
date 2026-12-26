package dev.bbsfusion.core;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public final class TopicPagesTest {
    @Test public void tracksPageBoundariesInBothDirectionsThroughDeletedReplies() {
        TopicPages pages = new TopicPages();
        pages.replace(page(2, 41, 43));
        TopicDetail end = page(3, 81, 95);
        assertTrue(pages.append(end));
        pages.prepend(page(1, 1, 2, 40));
        assertEquals(7, pages.size());
        assertEquals(0, pages.startOf(1));
        assertEquals(3, pages.startOf(2));
        assertEquals(5, pages.startOf(3));
        assertEquals(-1, pages.startOf(4));
        assertEquals(1, pages.pageAt(2));
        assertEquals(2, pages.pageAt(3));
        assertEquals(3, pages.pageAt(6));
        assertEquals(-1, pages.positionForFloor(42));
        assertEquals(4, pages.positionForFloor(43));
        assertSame(end, pages.latest());
        pages.replace(page(3, 81, 95));
        assertEquals(-1, pages.startOf(1));
        assertEquals(3, pages.pageAt(0));
        assertEquals(-1, pages.positionForFloor(1));
    }

    @Test public void localFloorNumbersNeedTheOpenerAndNoSiteNumbers() {
        TopicPages pages = new TopicPages();
        pages.replace(page(2, 0, 0));
        assertEquals(0, pages.floorAt(0));
        pages.prepend(page(1, 0, 0, 0));
        assertEquals(4, pages.floorAt(3));
        pages.append(page(3, 85));
        assertEquals(0, pages.floorAt(3));
        assertEquals(5, pages.positionForFloor(85));
    }

    @Test public void rejectedPagesDoNotCorruptBoundaries() {
        TopicPages pages = new TopicPages();
        pages.replace(page(1, 1, 2));
        assertThrows(IllegalArgumentException.class, () -> pages.append(page(3, 82)));
        assertThrows(IllegalArgumentException.class, () -> pages.prepend(page(1, 1)));
        assertEquals(2, pages.size());
        assertEquals(-1, pages.startOf(2));
        assertEquals(1, pages.pageAt(1));
    }

    @Test public void repeatedFloorsAreDetectedWithoutComparingAuthorsOrReplyText() {
        TopicPages pages = new TopicPages();
        pages.replace(page(2, 41, 43));
        assertTrue(pages.repeatsLoadedFloors(page(3, 41, 43)));
        assertFalse(pages.repeatsLoadedFloors(page(3, 43, 81)));
        assertFalse(pages.repeatsLoadedFloors(page(1, 0, 0)));
        assertFalse(pages.repeatsLoadedFloors(page(3)));
    }

    private static TopicDetail page(int number, int... floors) {
        List<Post> posts = new ArrayList<>();
        for (int floor : floors) {
            posts.add(new Post("Author", "", "", "", "Reply", List.of(), List.of(), floor));
        }
        return new TopicDetail("Topic", "", posts, number, number < 3, 3, 0);
    }
}
