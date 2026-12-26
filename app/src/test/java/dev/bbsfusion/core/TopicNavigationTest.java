package dev.bbsfusion.core;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

public final class TopicNavigationTest {
    @Test public void locatesARealFloorWhenItsNumberIsNotAnOffset() throws Exception {
        TopicDetail first = page(1, 3, 2, 1, 2);
        TopicDetail second = page(2, 3, 0, 8, 9);
        TopicDetail last = page(3, 3, 0, 11, 12);
        List<Integer> requests = new ArrayList<>();

        TopicDetail result = TopicNavigation.findFloor(first, 8, number -> {
            requests.add(number);
            return number == 2 ? second : last;
        });

        assertSame(second, result);
        assertEquals(Arrays.asList(3, 2), requests);
    }

    @Test public void rejectsDeletedFloorInsideAVisibleRange() {
        TopicDetail current = page(2, 91, 20, 40, 42);
        assertThrows(IOException.class, () -> TopicNavigation.findFloor(current, 41, number -> {
            throw new AssertionError("The current page already establishes the gap");
        }));
    }

    @Test public void missingFloorInsideEstimateDoesNotProbeUnrelatedPages() {
        List<Integer> pages = new ArrayList<>();
        assertThrows(IOException.class, () -> TopicNavigation.findFloor(
                page(1, 100, 20, 1, 2), 43, number -> {
                    pages.add(number);
                    return page(number, 100, 20, 41, 42, 44);
                }));
        assertEquals(List.of(3), pages);
    }

    @Test public void actualFloorOnCurrentPageBeatsTheEstimatedPage() throws Exception {
        TopicDetail current = page(2, 80, 20, 39, 40, 45);
        assertSame(current, TopicNavigation.findFloor(current, 45, number -> {
            throw new AssertionError("Already on the requested floor");
        }));
    }

    @Test public void firstFloorShortcutVerifiesTheReturnedOpener() throws Exception {
        TopicDetail current = page(7, 100, 0, 126, 127);
        TopicDetail first = page(1, 100, 0, 1, 2);
        assertSame(first, TopicNavigation.findFloor(current, 1, number -> {
            assertEquals(1, number);
            return first;
        }));
        assertThrows(IOException.class, () -> TopicNavigation.findFloor(current, 1,
                number -> page(1, 100, 0, 2, 3)));
        assertThrows(IOException.class, () -> TopicNavigation.findFloor(current, 1,
                number -> page(1, 100, 0)));
        assertThrows(IOException.class, () -> TopicNavigation.findFloor(current, 1,
                number -> page(1, 100, 0, 0)));
    }

    @Test public void unnumberedThreadCanReturnToItsFirstReadablePost() throws Exception {
        TopicDetail first = page(1, 3, 0, 0, 0);
        assertSame(first, TopicNavigation.findFloor(page(3, 3, 0, 0), 1, number -> first));
    }

    @Test public void unconfirmedEndMustNotReplaceTheReadingPage() {
        TopicDetail current = page(1, 5, 20, 1, 2);
        assertThrows(IOException.class, () -> TopicNavigation.findLastPage(current,
                number -> page(5, 0, 0, 81, 82)));
        assertThrows(IOException.class, () -> TopicNavigation.findLastPage(current, number ->
                new TopicDetail("Incomplete", "", current.posts, 3, false, 5, 0)));
    }

    @Test public void followsNextLinksUntilThereIsEvidenceOfTheEnd() throws Exception {
        TopicDetail first = new TopicDetail("Topic", "", page(1, 2, 0, 1).posts, 1, true);
        TopicDetail last = page(3, 3, 0, 83);
        assertSame(last, TopicNavigation.findLastPage(first,
                number -> number == 2 ? page(2, 3, 0, 41) : last));
    }

    @Test public void acceptsTheRealLastPageWhenTheSiteClampsAStalePageCount() throws Exception {
        TopicDetail current = page(2, 10, 20, 21, 22);
        TopicDetail last = page(2, 2, 20, 21, 22, 23);

        assertSame(last, TopicNavigation.findLastPage(current, number -> {
            assertEquals(10, number);
            return last;
        }));
    }

    private static TopicDetail page(int number, int total, int size, int... floors) {
        List<Post> posts = new ArrayList<>();
        for (int floor : floors) {
            posts.add(new Post("Author", "", "", "", "Reply", List.of(), List.of(), floor));
        }
        return new TopicDetail("Topic", "https://example.test/topic", posts, number,
                number < total, total, size);
    }
}
