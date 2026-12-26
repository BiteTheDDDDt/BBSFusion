package dev.bbsfusion.site;

import dev.bbsfusion.core.BoardDefinition;
import dev.bbsfusion.core.Poll;
import dev.bbsfusion.core.Post;
import dev.bbsfusion.core.TopicDetail;
import dev.bbsfusion.core.TopicSummary;

import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.Elements;

import java.net.URI;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.MonthDay;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ForumHtmlParsers {
    private static final ZoneId FORUM_ZONE = ZoneId.of("Asia/Shanghai");
    private static final Pattern S1_THREAD_ID = Pattern.compile("(?:[?&]tid=|thread-)(\\d+)");
    private static final Pattern NGA_THREAD_ID = Pattern.compile("[?&]tid=(\\d+)(?=&|$)");
    private static final Pattern NGA_READ_PATH = Pattern.compile("(?:^|/)read\\.php[?&]", Pattern.CASE_INSENSITIVE);
    private static final Pattern S1_BOARD_ID = Pattern.compile("(?:fid=|forum-)(-?\\d+)");
    private static final Pattern NGA_BOARD_ID = Pattern.compile("[?&](fid|stid)=(-?\\d+)(?=&|$)");
    private static final String TOPIC_PAGER = ".pg, .pages, .pagination, .pager, .pagebar, .pgbox";
    private static final Pattern FULL_TIME = Pattern.compile(
            "(20\\d{2})[-/](\\d{1,2})[-/](\\d{1,2})\\s+(\\d{1,2}):(\\d{2})(?::(\\d{2}))?"
    );
    private static final Pattern MONTH_DAY_TIME = Pattern.compile(
            "(\\d{1,2})[-/](\\d{1,2})\\s+(\\d{1,2}):(\\d{2})(?::(\\d{2}))?"
    );
    private static final Pattern CHINESE_DAY_TIME = Pattern.compile("(今天|昨天|前天)\\s*(\\d{1,2}):(\\d{2})(?::(\\d{2}))?");
    private static final Pattern RELATIVE_TIME = Pattern.compile("(\\d+)\\s*(秒|分钟|小时|天)前");

    private ForumHtmlParsers() {
    }

    public static List<TopicSummary> extractTopics(
            Document document,
            String siteId,
            String baseUrl,
            String sourceLabel
    ) {
        if ("s1".equals(siteId)) {
            List<TopicSummary> s1Topics = extractS1DesktopTopics(document, siteId, baseUrl, sourceLabel);
            if (!s1Topics.isEmpty()) {
                return s1Topics;
            }
        }

        List<TopicSummary> topics = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        for (Element anchor : document.select("a[href]")) {
            String href = anchor.attr("href");
            String text = clean(anchor.text());
            if (text.length() < 4 || isNavigationText(text)) {
                continue;
            }

            String absoluteUrl = absoluteUrl(anchor, href, baseUrl);
            if (!isTopicUrl(siteId, href, absoluteUrl)) {
                continue;
            }

            String key = topicKey(siteId, absoluteUrl);
            if (key.length() == 0 || !seen.add(key)) {
                continue;
            }

            String timeText = extractNearbyTimeText(anchor);
            long sortTimeMillis = parseTimeMillis(timeText);
            String meta = metaWithTime(sourceLabel, timeText);
            topics.add(new TopicSummary(siteId, text, absoluteUrl, meta, sortTimeMillis));
            if (topics.size() >= 80) {
                break;
            }
        }

        return topics;
    }

    private static List<TopicSummary> extractS1DesktopTopics(
            Document document,
            String siteId,
            String baseUrl,
            String sourceLabel
    ) {
        List<TopicSummary> topics = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        for (Element row : document.select("tbody[id^=normalthread_]")) {
            Element titleAnchor = row.selectFirst("th a.xst[href]");
            if (titleAnchor == null) {
                continue;
            }

            String title = clean(titleAnchor.text());
            // An xst link in a thread row is a title even when it is only a few characters.
            if (title.isEmpty()) {
                continue;
            }

            Element typeAnchor = row.selectFirst("th em a");
            if (typeAnchor != null) {
                String type = clean(typeAnchor.text());
                if (!type.isEmpty()) {
                    title = "[" + type + "] " + title;
                }
            }

            String absoluteUrl = absoluteUrl(titleAnchor, titleAnchor.attr("href"), baseUrl);
            String key = topicKey(siteId, absoluteUrl);
            if (key.length() == 0 || !seen.add(key)) {
                continue;
            }

            Elements byCells = row.select("td.by");
            String lastPostTime = "";
            long sortTimeMillis = 0L;
            if (!byCells.isEmpty()) {
                Element lastCell = byCells.last();
                Element exact = lastCell.selectFirst("em [title]");
                if (exact != null) {
                    sortTimeMillis = parseTimeMillis(exact.attr("title"));
                }
                Element timeElement = lastCell.selectFirst("em a, em span");
                if (timeElement == null) {
                    timeElement = lastCell.selectFirst("em");
                }
                if (timeElement != null) {
                    lastPostTime = clean(timeElement.text());
                }
            }
            if (sortTimeMillis == 0L) {
                sortTimeMillis = parseTimeMillis(lastPostTime);
            }
            String repliesText = extractS1ReplyCount(row);
            topics.add(new TopicSummary(
                    siteId,
                    title,
                    absoluteUrl,
                    metaWithTimeAndReplies(sourceLabel, lastPostTime, repliesText),
                    sortTimeMillis
            ));
            if (topics.size() >= 80) {
                break;
            }
        }

        return topics;
    }

    private static String extractS1ReplyCount(Element row) {
        Element replyElement = row.selectFirst("td.num a, .num a");
        if (replyElement == null) {
            replyElement = row.selectFirst("td.num, .num");
        }
        if (replyElement == null) {
            return "";
        }
        String text = clean(replyElement.text());
        Matcher matcher = Pattern.compile("\\d+").matcher(text);
        return matcher.find() ? matcher.group() : "";
    }

    public static TopicDetail extractTopic(Document document, String url) {
        return extractTopic(document, url, 1);
    }

    public static TopicDetail extractTopic(Document document, String url, int pageNumber) {
        String title = extractTitle(document);
        List<Post> posts = extractPosts(document);
        int actualPage = actualTopicPage(document, pageNumber);
        int lastPage = lastTopicPage(document, url, actualPage);
        boolean hasMore = lastPage > 0 ? actualPage < lastPage : hasNextPage(document, url, actualPage);
        return new TopicDetail(title, url, posts, actualPage, hasMore, lastPage,
                observedFirstPageSize(document, actualPage, hasMore));
    }

    public static List<BoardDefinition> extractBoards(
            Document document,
            String siteId,
            String baseUrl,
            String siteName
    ) {
        List<BoardDefinition> boards = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        for (Element anchor : document.select("a[href]")) {
            String href = anchor.attr("href");
            String text = cleanBoardTitle(anchor.text());
            if (text.length() < 2 || text.length() > 32 || isNavigationText(text)) {
                continue;
            }

            String absoluteUrl = absoluteUrl(anchor, href, baseUrl);
            String boardId = boardId(siteId, absoluteUrl);
            if (boardId.isEmpty() || !seen.add(siteId + ":" + boardId)) {
                continue;
            }

            String referrer = "s1".equals(siteId) ? "https://stage1st.com/2b/" : "https://bbs.nga.cn/";
            boards.add(new BoardDefinition(
                    siteId,
                    boardId,
                    text,
                    absoluteUrl,
                    referrer,
                    siteName + " " + text
            ));
        }

        return boards;
    }

    private static List<Post> extractPosts(Document document) {
        List<Post> posts = new ArrayList<>();
        Set<Element> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        String question = extractTitle(document);

        addStructuredPosts(posts, seen, document.select("div[id^=post_], table[id^=pid], .plc[id^=pid]"), question);
        addStructuredPosts(posts, seen, document.select(".postlist > div, .postrow, .post"), question);
        if (!posts.isEmpty()) {
            return posts;
        }

        String[] selectors = {
                ".t_f",
                "td.t_f",
                "[id^=postmessage_]",
                ".postmessage",
                ".message",
                ".postcontent",
                "[id^=postcontent]",
                ".post_content"
        };

        for (String selector : selectors) {
            Elements elements = document.select(selector);
            for (Element element : elements) {
                ParsedPostContent content = parsedPostContent(element);
                String text = content.text;
                List<String> imageUrls = extractPostImages(element);
                List<Poll> polls = PollParsers.discuzPollsBesideContent(element, question);
                if (text.isEmpty() && imageUrls.isEmpty()
                        && content.inlineImages.isEmpty() && content.replyContext.isEmpty()
                        && polls.isEmpty()) {
                    continue;
                }
                if (!seen.add(element)) {
                    continue;
                }
                posts.add(new Post(
                        "未知作者",
                        "",
                        "",
                        content.replyContext,
                        text,
                        imageUrls,
                        content.inlineImages,
                        extractPostFloor(element.closest("div[id^=post_], table[id^=pid], .plc[id^=pid], .postrow, .post")),
                        polls
                ));
            }
            if (!posts.isEmpty()) {
                return posts;
            }
        }

        // A page containing just a thread title and pager is an empty response,
        // not a readable reply that can confirm the end of the thread.
        if (document.selectFirst(TOPIC_PAGER) != null) {
            return posts;
        }
        Set<String> seenFallbackText = new HashSet<>();
        for (Element paragraph : document.select("article, p, div")) {
            String text = clean(paragraph.text());
            if (text.length() < 40 || !seenFallbackText.add(text)) {
                continue;
            }
            posts.add(new Post("未知作者", text));
            if (posts.size() >= 20) {
                break;
            }
        }

        if (posts.isEmpty() && document.body() != null) {
            String body = cleanMultiline(postTextWithLineBreaks(document.body()));
            if (!body.isEmpty()) {
                posts.add(new Post("页面正文", body));
            }
        }
        return posts;
    }

    private static void addStructuredPosts(
            List<Post> posts,
            Set<Element> seen,
            Elements containers,
            String question
    ) {
        for (Element container : containers) {
            Element contentElement = firstElement(container, new String[]{
                    "td.t_f",
                    "[id^=postmessage_]",
                    ".postmessage",
                    ".message",
                    ".postcontent",
                    "[id^=postcontent]",
                    ".post_content",
                    ".content"
            });
            boolean pollOnly = contentElement == null;
            if (pollOnly) {
                // A poll-only opener may omit postmessage entirely. Use the form as
                // its identity so nested desktop containers still produce one post.
                contentElement = container.selectFirst("form#poll, form[name=poll]");
            }
            if (contentElement == null || seen.contains(contentElement)) {
                continue;
            }

            List<Poll> polls = PollParsers.discuzPolls(container, question);
            ParsedPostContent parsedContent = pollOnly
                    ? new ParsedPostContent("", "", Collections.emptyList()) : parsedPostContent(contentElement);
            String content = parsedContent.text;
            List<String> imageUrls = pollOnly ? Collections.emptyList() : extractPostImages(contentElement);
            if (content.isEmpty() && imageUrls.isEmpty()
                    && parsedContent.inlineImages.isEmpty() && parsedContent.replyContext.isEmpty()
                    && polls.isEmpty()) {
                continue;
            }
            seen.add(contentElement);

            String author = extractPostAuthor(container);
            if (author.isEmpty()) {
                author = "未知作者";
            }
            String avatarUrl = extractPostAvatar(container);
            String meta = extractPostMeta(container);
            posts.add(new Post(
                    author,
                    avatarUrl,
                    meta,
                    parsedContent.replyContext,
                    content,
                    imageUrls,
                    parsedContent.inlineImages,
                    extractPostFloor(container),
                    polls
            ));
        }
    }

    private static int extractPostFloor(Element container) {
        if (container == null) {
            return 0;
        }
        // S1 desktop and mobile templates expose the same one-based floor labels.
        Element label = container.selectFirst(".pi > strong > a[id^=postnum], .authi > .mtit > .y");
        if (label == null) {
            return 0;
        }
        String text = clean(label.text());
        if ("楼主".equals(text)) {
            return 1;
        }
        Matcher number = Pattern.compile("^(\\d+)\\s*(?:#|楼)?$").matcher(text);
        return number.matches() ? positiveInt(number.group(1)) : 0;
    }

    private static int observedFirstPageSize(Document document, int page, boolean hasMore) {
        if (page != 1 || !hasMore) {
            return 0;
        }
        // Do not assume the site's default: members can use a different page size.
        // Only an entire ascending first page starting at the opening post establishes it.
        Set<Integer> seen = new HashSet<>();
        int expected = 1;
        for (Element container : document.select("div[id^=post_], table[id^=pid], .plc[id^=pid]")) {
            if (!container.id().matches("(?:post_|pid)\\d+")) {
                continue;
            }
            int floor = extractPostFloor(container);
            if (floor == 0) {
                return 0;
            }
            if (!seen.add(floor)) {
                continue; // Desktop outer post divs and nested pid tables identify the same post.
            }
            if (floor != expected++) {
                return 0;
            }
        }
        return expected > 2 ? expected - 1 : 0;
    }

    private static String extractPostAuthor(Element container) {
        Element authorElement = firstElement(container, new String[]{
                ".authi a.xw1",
                ".authi .z a",
                ".authi a",
                ".authi a[href*=space-uid]",
                ".authi a[href*=space-username]",
                "a[href*=home.php][href*=mod=space]",
                ".pls a.xw1",
                ".pls a[href*=space-uid]",
                ".pls a[href*=space-username]",
                "a[href*=space-uid]",
                "a[href*=space-username]",
                ".poster a",
                ".poster",
                ".author a",
                ".author",
                ".username a",
                ".username",
                "[class*=author] a",
                "[class*=author]"
        });
        if (authorElement == null) {
            return "";
        }
        String author = clean(authorElement.text());
        if (author.length() > 40) {
            return "";
        }
        return author;
    }

    private static String extractPostAvatar(Element container) {
        Element image = firstElement(container, new String[]{
                ".avatar img[src]",
                ".avatar img[data-src]",
                ".avatar img[data-original]",
                ".avt img[src]",
                ".pls .avatar img[src]",
                ".useravatar img[src]",
                "[class*=avatar] img[src]",
                "img[src*=avatar]"
        });
        return image == null ? "" : firstImageUrl(image);
    }

    private static String extractPostMeta(Element container) {
        String posted = extractPostTime(container);
        String edited = extractEditTime(container);
        if (posted.isEmpty()) {
            return edited;
        }
        if (edited.isEmpty() || posted.equals(edited)) {
            return posted;
        }
        return posted + " · " + edited;
    }

    private static String extractPostTime(Element container) {
        String[] selectors = {
                "time[datetime]",
                "em[id^=authorposton]",
                "[id^=authorposton]",
                ".authi em",
                ".pti .authi em",
                ".pi .authi em",
                ".authi span[title]",
                ".posttime",
                ".time"
        };
        for (String selector : selectors) {
            for (Element timeElement : container.select(selector)) {
                String datetime = clean(timeElement.attr("datetime"));
                if (!datetime.isEmpty()) {
                    return "发表于 " + datetime.replace('T', ' ').replaceAll("\\.\\d+Z?$", "");
                }
                String title = clean(timeElement.attr("title"));
                if (!title.isEmpty() && !extractLastTimeText(title).isEmpty()) {
                    return "发表于 " + title;
                }
                String text = cleanPostTimeLabel(timeElement.text());
                if (!text.isEmpty()) {
                    return text;
                }
            }
        }

        String time = extractLastTimeText(clean(container.select(".authi, .pti, .pi, [id^=authorposton]").text()));
        if (time.isEmpty()) {
            return "";
        }
        return "发表于 " + time;
    }

    private static String extractEditTime(Element container) {
        String text = clean(container.select(".pstatus, .editp, .post-edited").text());
        if (text.isEmpty()) {
            return "";
        }
        String time = extractLastTimeText(text);
        if (time.isEmpty()) {
            return text.length() > 50 ? "" : text;
        }
        return "编辑 " + time;
    }

    private static List<String> extractPostImages(Element contentElement) {
        List<String> imageUrls = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Element image : contentElement.select("img")) {
            if (isInlineEmoticon(image) || isInReplyBlock(image)) {
                continue;
            }
            String url = firstImageUrl(image);
            if (url.isEmpty() || isDecorativeImage(url) || !seen.add(url)) {
                continue;
            }
            imageUrls.add(url);
            if (imageUrls.size() >= 12) {
                break;
            }
        }
        return imageUrls;
    }

    private static String contentText(Element contentElement) {
        return parsedPostContent(contentElement).text;
    }

    private static ParsedPostContent parsedPostContent(Element contentElement) {
        Element copy = contentElement.clone();
        String replyContext = extractReplyContext(copy);
        copy.select(".quote, blockquote, .blockquote, .reply-to").remove();
        PollParsers.removeDiscuzPolls(copy);
        List<Post.InlineImage> inlineImages = new ArrayList<>();
        for (Element image : copy.select("img")) {
            String label = inlineImageLabel(image);
            if (label.isEmpty()) {
                image.remove();
            } else {
                String sourceUrl = firstImageUrl(image);
                if (!sourceUrl.isEmpty()) {
                    inlineImages.add(new Post.InlineImage(sourceUrl, label));
                }
                image.replaceWith(new TextNode(" " + label + " "));
            }
        }
        return new ParsedPostContent(cleanMultiline(postTextWithLineBreaks(copy)), replyContext, inlineImages);
    }

    private static String extractReplyContext(Element contentElement) {
        Element quote = contentElement.selectFirst(".quote blockquote, .quote, blockquote, .blockquote, .reply-to");
        if (quote == null) {
            return "";
        }
        String text = clean(quote.text());
        if (text.isEmpty()) {
            return "";
        }
        return "引用：" + abbreviate(text, 120);
    }

    private static boolean isInReplyBlock(Element element) {
        Element cursor = element;
        while (cursor != null) {
            String className = cursor.className().toLowerCase(Locale.ROOT);
            if ("blockquote".equals(cursor.tagName())
                    || className.contains("quote")
                    || className.contains("blockquote")
                    || className.contains("reply-to")) {
                return true;
            }
            cursor = cursor.parent();
        }
        return false;
    }

    private static String abbreviate(String text, int maxLength) {
        String value = clean(text);
        if (value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength).trim() + "...";
    }

    private static String firstImageUrl(Element image) {
        String[] attributes = {"zoomfile", "file", "data-original", "data-src", "src"};
        for (String attribute : attributes) {
            // jsoup resolves an explicitly empty attribute to the thread URL.
            if (image.attr(attribute).trim().isEmpty()) {
                continue;
            }
            String url = absoluteUrl(image, attribute);
            if (!url.isEmpty() && !isImagePlaceholder(url.toLowerCase(Locale.ROOT))) {
                return url;
            }
        }
        return "";
    }

    private static boolean isImagePlaceholder(String value) {
        return value.startsWith("data:")
                || value.contains("common/none.gif")
                || value.contains("common/back.gif");
    }

    private static boolean isDecorativeImage(String url) {
        String value = url.toLowerCase(Locale.ROOT);
        return value.contains("/static/image/smiley/")
                || value.contains("/image/smiley/")
                || value.contains("/smiley/")
                || value.contains("/avatar/")
                || value.contains("_avatar_");
    }

    private static boolean isInlineEmoticon(Element image) {
        String value = (
                firstImageUrl(image)
                        + " " + image.attr("class")
                        + " " + image.attr("smilieid")
                        + " " + image.attr("data-code")
        ).toLowerCase(Locale.ROOT);
        return value.contains("/static/image/smiley/")
                || value.contains("/image/smiley/")
                || value.contains("/smiley/")
                || value.contains("emoticon")
                || value.contains("emoji")
                || value.contains("smilie");
    }

    private static String inlineImageLabel(Element image) {
        if (!isInlineEmoticon(image)) {
            return "";
        }
        String label = firstNonEmpty(
                image.attr("alt"),
                image.attr("title"),
                image.attr("data-code"),
                image.attr("aria-label")
        );
        if (label.isEmpty()) {
            return "[表情]";
        }
        return clean(label);
    }

    private static String postTextWithLineBreaks(Element root) {
        StringBuilder builder = new StringBuilder();
        appendPostText(root, builder, true);
        return builder.toString();
    }

    private static void appendPostText(Node node, StringBuilder builder, boolean isRoot) {
        if (node instanceof TextNode) {
            builder.append(((TextNode) node).getWholeText());
            return;
        }
        if (!(node instanceof Element)) {
            return;
        }

        Element element = (Element) node;
        String tag = element.normalName();
        if ("br".equals(tag)) {
            appendLineBreak(builder);
            return;
        }

        boolean block = !isRoot && isPostBlockTag(tag);
        if (block) {
            appendLineBreak(builder);
        }
        for (Node child : element.childNodes()) {
            appendPostText(child, builder, false);
        }
        if (block) {
            appendLineBreak(builder);
        }
    }

    private static boolean isPostBlockTag(String tag) {
        return "p".equals(tag)
                || "div".equals(tag)
                || "section".equals(tag)
                || "article".equals(tag)
                || "blockquote".equals(tag)
                || "ul".equals(tag)
                || "ol".equals(tag)
                || "li".equals(tag)
                || "table".equals(tag)
                || "thead".equals(tag)
                || "tbody".equals(tag)
                || "tfoot".equals(tag)
                || "tr".equals(tag)
                || "td".equals(tag)
                || "th".equals(tag)
                || "pre".equals(tag)
                || tag.matches("h[1-6]");
    }

    private static void appendLineBreak(StringBuilder builder) {
        int length = builder.length();
        if (length == 0 || builder.charAt(length - 1) == '\n') {
            return;
        }
        builder.append('\n');
    }

    private static Element firstElement(Element root, String[] selectors) {
        for (String selector : selectors) {
            Element element = root.selectFirst(selector);
            if (element != null) {
                return element;
            }
        }
        return null;
    }

    private static String extractTitle(Document document) {
        String[] selectors = {
                "#thread_subject",
                "h1",
                ".ts .xw1",
                ".subject",
                ".thread-title"
        };

        for (String selector : selectors) {
            Element element = document.selectFirst(selector);
            if (element != null) {
                String text = clean(element.text());
                if (!text.isEmpty()) {
                    return text;
                }
            }
        }

        String title = clean(document.title());
        return title.isEmpty() ? "帖子详情" : title;
    }

    private static int actualTopicPage(Document document, int requestedPage) {
        for (Element label : document.select(".pg > strong, .pg input[name=custompage]")) {
            int page = positiveInt("input".equals(label.tagName()) ? label.val() : label.text());
            if (page > 0) {
                return page;
            }
        }
        return Math.max(1, requestedPage);
    }

    private static int lastTopicPage(Document document, String topicUrl, int actualPage) {
        int last = 0;
        Pattern count = Pattern.compile("(?:共\\s*|/\\s*)(\\d+)\\s*页");
        for (Element pager : document.select(TOPIC_PAGER)) {
            for (Element label : pager.select("span[title], label > span")) {
                Matcher total = count.matcher(label.attr("title") + " " + label.text());
                if (total.find()) {
                    last = Math.max(last, positiveInt(total.group(1)));
                }
            }
            for (Element anchor : pager.select("a[href]")) {
                String label = clean(anchor.text());
                if (anchor.hasClass("last") || "last".equalsIgnoreCase(anchor.attr("rel"))
                        || label.startsWith("...") || label.startsWith("…")
                        || "末页".equals(label) || "尾页".equals(label) || "最后一页".equals(label)) {
                    last = Math.max(last, linkedTopicPage(topicUrl,
                            absoluteUrl(anchor, anchor.attr("href"), topicUrl)));
                }
            }
        }
        return last >= actualPage ? last : 0;
    }

    private static int positiveInt(String value) {
        try {
            int number = Integer.parseInt(value.trim());
            return Math.max(0, number);
        } catch (NumberFormatException | NullPointerException ignored) {
            return 0;
        }
    }

    private static boolean hasNextPage(Document document, String topicUrl, int pageNumber) {
        for (Element anchor : document.select("a[href]")) {
            String text = clean(anchor.text());
            boolean nextLabel = "下一页".equals(text) || "下页".equals(text)
                    || "Next".equalsIgnoreCase(text) || anchor.hasClass("nxt")
                    || "next".equalsIgnoreCase(anchor.attr("rel"));
            boolean pagination = anchor.closest(".pg, .pgs, .page, .pages, .pagination, "
                    + ".pager, .pagebar, .pgbox") != null;
            if ((nextLabel || pagination) && isNextTopicPage(
                    topicUrl, absoluteUrl(anchor, anchor.attr("href"), topicUrl), pageNumber + 1)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isNextTopicPage(String topicUrl, String href, int nextPage) {
        return linkedTopicPage(topicUrl, href) == nextPage;
    }

    private static int linkedTopicPage(String topicUrl, String href) {
        try {
            URI current = URI.create(topicUrl);
            URI target = current.resolve(href);
            if (current.getHost() == null || target.getHost() == null
                    || !current.getHost().equalsIgnoreCase(target.getHost())
                    || !current.getScheme().equalsIgnoreCase(target.getScheme())
                    || current.getPort() != target.getPort()) {
                return 0;
            }
            Matcher currentId = S1_THREAD_ID.matcher(topicUrl);
            Matcher targetId = S1_THREAD_ID.matcher(target.toString());
            if (!currentId.find() || !targetId.find() || !currentId.group(1).equals(targetId.group(1))) {
                return 0;
            }
            Matcher page = Pattern.compile("thread-\\d+-(\\d+)-\\d+\\.html")
                    .matcher(target.getPath());
            if (!page.find()) {
                page = Pattern.compile("(?:^|&)page=(\\d+)(?:&|$)")
                        .matcher(target.getRawQuery() == null ? "" : target.getRawQuery());
                if (!page.find()) {
                    return 0;
                }
            }
            return positiveInt(page.group(1));
        } catch (IllegalArgumentException ignored) {
            return 0;
        }
    }

    private static boolean isTopicUrl(String siteId, String rawHref, String absoluteUrl) {
        String href = (rawHref + " " + absoluteUrl).toLowerCase(Locale.ROOT);
        if ("s1".equals(siteId)) {
            return href.contains("mod=viewthread")
                    || href.contains("thread-")
                    || href.contains("tid=");
        }
        if ("nga".equals(siteId)) {
            return NGA_READ_PATH.matcher(absoluteUrl).find() && !ngaThreadId(absoluteUrl).isEmpty();
        }
        return false;
    }

    private static String topicKey(String siteId, String absoluteUrl) {
        if ("nga".equals(siteId)) { return siteId + ":" + ngaThreadId(absoluteUrl); }
        Matcher matcher = S1_THREAD_ID.matcher(absoluteUrl);
        if (matcher.find()) {
            return siteId + ":" + matcher.group(1);
        }
        return siteId + ":" + absoluteUrl;
    }

    static String ngaThreadId(String url) {
        if (url == null) { return ""; }
        int fragment = url.indexOf('#');
        Matcher matcher = NGA_THREAD_ID.matcher(fragment < 0 ? url : url.substring(0, fragment));
        return matcher.find() ? matcher.group(1) : "";
    }

    private static String boardId(String siteId, String href) {
        int fragment = href.indexOf('#');
        String value = (fragment < 0 ? href : href.substring(0, fragment)).toLowerCase(Locale.ROOT);
        Matcher matcher;
        if ("s1".equals(siteId)) {
            if (value.contains("mod=viewthread") || value.contains("thread-")) {
                return "";
            }
            matcher = S1_BOARD_ID.matcher(value);
        } else if ("nga".equals(siteId)) {
            if (!ngaThreadId(value).isEmpty() || !value.contains("thread.php")) {
                return "";
            }
            matcher = NGA_BOARD_ID.matcher(value);
        } else {
            return "";
        }
        if (!matcher.find()) {
            return "";
        }
        if ("nga".equals(siteId) && "stid".equals(matcher.group(1))) {
            return "stid:" + matcher.group(2);
        }
        return "nga".equals(siteId) ? matcher.group(2) : matcher.group(1);
    }

    private static String absoluteUrl(Element anchor, String href, String baseUrl) {
        String abs = anchor.absUrl("href");
        if (!abs.isEmpty()) {
            return abs;
        }
        try {
            return URI.create(baseUrl).resolve(href).toString();
        } catch (IllegalArgumentException ignored) {
            return href;
        }
    }

    private static String absoluteUrl(Element element, String attribute) {
        String abs = element.absUrl(attribute);
        if (!abs.isEmpty()) {
            return abs;
        }
        String raw = element.attr(attribute).trim();
        if (raw.isEmpty()) {
            return "";
        }
        if (raw.startsWith("//")) {
            return "https:" + raw;
        }
        String baseUri = element.baseUri();
        if (baseUri == null || baseUri.isEmpty()) {
            return raw;
        }
        try {
            return URI.create(baseUri).resolve(raw).toString();
        } catch (IllegalArgumentException ignored) {
            return raw;
        }
    }

    private static String extractNearbyTimeText(Element anchor) {
        Element cursor = anchor;
        for (int i = 0; i < 5 && cursor != null; i++) {
            String time = extractLastTimeText(clean(cursor.text()));
            if (!time.isEmpty()) {
                return time;
            }
            cursor = cursor.parent();
        }
        return "";
    }

    private static String extractLastTimeText(String text) {
        String found = "";
        Matcher full = FULL_TIME.matcher(text);
        while (full.find()) {
            found = full.group();
        }
        if (!found.isEmpty()) {
            return found;
        }

        Matcher chineseDay = CHINESE_DAY_TIME.matcher(text);
        while (chineseDay.find()) {
            found = chineseDay.group();
        }
        if (!found.isEmpty()) {
            return found;
        }

        Matcher relative = RELATIVE_TIME.matcher(text);
        while (relative.find()) {
            found = relative.group();
        }
        if (!found.isEmpty()) {
            return found;
        }

        Matcher monthDay = MONTH_DAY_TIME.matcher(text);
        while (monthDay.find()) {
            found = monthDay.group();
        }
        return found;
    }

    static long parseTimeMillis(String text) {
        return parseTimeMillis(text, Clock.system(FORUM_ZONE));
    }

    static long parseTimeMillis(String text, Clock clock) {
        try {
            return parseValidTimeMillis(text, clock.withZone(FORUM_ZONE));
        } catch (DateTimeException | NumberFormatException | ArithmeticException ignored) {
            return 0L;
        }
    }

    private static long parseValidTimeMillis(String text, Clock clock) {
        String value = clean(text);
        if (value.isEmpty()) {
            return 0L;
        }

        Matcher full = FULL_TIME.matcher(value);
        if (full.find()) {
            LocalDate date = LocalDate.of(Integer.parseInt(full.group(1)),
                    Integer.parseInt(full.group(2)), Integer.parseInt(full.group(3)));
            return millis(date, full, 4);
        }

        Matcher chineseDay = CHINESE_DAY_TIME.matcher(value);
        if (chineseDay.find()) {
            LocalDate date = LocalDate.now(clock);
            String day = chineseDay.group(1);
            if ("昨天".equals(day)) {
                date = date.minusDays(1);
            } else if ("前天".equals(day)) {
                date = date.minusDays(2);
            }
            return millis(date, chineseDay, 2);
        }

        Matcher relative = RELATIVE_TIME.matcher(value);
        if (relative.find()) {
            long amount = Long.parseLong(relative.group(1));
            String unit = relative.group(2);
            long millis = 1000L;
            if ("分钟".equals(unit)) {
                millis = 60_000L;
            } else if ("小时".equals(unit)) {
                millis = 3_600_000L;
            } else if ("天".equals(unit)) {
                millis = 86_400_000L;
            }
            return Math.subtractExact(clock.millis(), Math.multiplyExact(amount, millis));
        }

        Matcher monthDay = MONTH_DAY_TIME.matcher(value);
        if (monthDay.find()) {
            LocalDate today = LocalDate.now(clock);
            MonthDay day = MonthDay.of(Integer.parseInt(monthDay.group(1)), Integer.parseInt(monthDay.group(2)));
            // A December reply without a year must not sort ahead of January's new posts.
            int year = day.isAfter(MonthDay.from(today)) ? today.getYear() - 1 : today.getYear();
            return millis(LocalDate.of(year, day.getMonth(), day.getDayOfMonth()), monthDay, 3);
        }

        return 0L;
    }

    private static long millis(LocalDate date, Matcher match, int hourGroup) {
        String seconds = match.group(hourGroup + 2);
        LocalTime time = LocalTime.of(Integer.parseInt(match.group(hourGroup)),
                Integer.parseInt(match.group(hourGroup + 1)), seconds == null ? 0 : Integer.parseInt(seconds));
        return date.atTime(time).atZone(FORUM_ZONE).toInstant().toEpochMilli();
    }

    private static String metaWithTime(String sourceLabel, String timeText) {
        String time = clean(timeText);
        if (time.isEmpty()) {
            return sourceLabel;
        }
        return sourceLabel + " · " + time;
    }

    private static String metaWithTimeAndReplies(String sourceLabel, String timeText, String repliesText) {
        String meta = metaWithTime(sourceLabel, timeText);
        String replies = clean(repliesText);
        if (replies.isEmpty()) {
            return meta;
        }
        return meta + " · " + replies + " 回复";
    }

    private static boolean isNavigationText(String text) {
        String value = text.trim();
        return "上一页".equals(value)
                || "下一页".equals(value)
                || "返回".equals(value)
                || "回复".equals(value)
                || "发表回复".equals(value)
                || "只看该作者".equals(value);
    }

    private static String cleanBoardTitle(String text) {
        String value = clean(text);
        return value.replaceAll("\\s*帖数:\\s*.*$", "")
                .replaceAll("\\s*今日:\\s*.*$", "")
                .trim();
    }

    private static String clean(String text) {
        if (text == null) {
            return "";
        }
        return text.replace('\u00a0', ' ')
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static String cleanMultiline(String text) {
        if (text == null) {
            return "";
        }
        return text.replace('\u00a0', ' ')
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .replaceAll("[ \\t\\x0B\\f]+", " ")
                .replaceAll("[ \\t]*\\n[ \\t]*", "\n")
                .replaceAll("\\n{2,}", "\n")
                .trim();
    }

    private static String firstNonEmpty(String... values) {
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) {
                return value.trim();
            }
        }
        return "";
    }

    private static String cleanPostTimeLabel(String text) {
        String value = clean(text);
        if (value.isEmpty()) {
            return "";
        }
        value = value.replaceFirst("^发表于\\s*", "发表于 ");
        if (value.startsWith("发表于 ")) {
            String time = extractLastTimeText(value);
            return time.isEmpty() ? "" : "发表于 " + time;
        }
        String time = extractLastTimeText(value);
        if (!time.isEmpty()) {
            return "发表于 " + time;
        }
        return "";
    }

    private static final class ParsedPostContent {
        final String text;
        final String replyContext;
        final List<Post.InlineImage> inlineImages;

        ParsedPostContent(String text, String replyContext, List<Post.InlineImage> inlineImages) {
            this.text = text;
            this.replyContext = replyContext;
            this.inlineImages = inlineImages;
        }
    }
}
