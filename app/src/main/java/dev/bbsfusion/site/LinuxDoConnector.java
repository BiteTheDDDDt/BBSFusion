package dev.bbsfusion.site;

import dev.bbsfusion.core.BoardCatalog;
import dev.bbsfusion.core.BoardDefinition;
import dev.bbsfusion.core.ForumConnector;
import dev.bbsfusion.core.Post;
import dev.bbsfusion.core.Poll;
import dev.bbsfusion.core.TopicDetail;
import dev.bbsfusion.core.TopicSummary;

import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.TextNode;

import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class LinuxDoConnector implements ForumConnector {
    private static final String HOME_URL = "https://linux.do/latest";
    private static final String BASE_URL = "https://linux.do";
    private static final String LOGIN_URL = "https://linux.do/login";
    private static final String CATEGORIES_URL =
            "https://linux.do/categories.json?include_subcategories=true";
    private static final Pattern CATEGORY_ID = Pattern.compile("^c:([^:]+):(\\d+)$");
    // Both /t/201/4 and /t/slug/201/4 link to reply 4 of topic 201.
    private static final Pattern TOPIC_PATH = Pattern.compile(
            "^(https://linux\\.do/t/(?:(?!\\d+/)[^/?#]+/)?(\\d+))(?:/\\d+)?(?:\\.json|\\.rss)?/?(?:[?#].*)?$");
    private static final Pattern RSS_POST_COUNT = Pattern.compile("(\\d+)\\s*个帖子");
    private static final int POSTS_PAGE_SIZE = 20;
    private static final DateTimeFormatter TIME_FORMATTER =
            DateTimeFormatter.ofPattern("M-d HH:mm").withZone(ZoneId.of("Asia/Shanghai"));
    private static final DateTimeFormatter POST_TIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-M-d HH:mm").withZone(ZoneId.of("Asia/Shanghai"));

    @Override
    public String id() {
        return "linuxdo";
    }

    @Override
    public String name() {
        return "Linux.do";
    }

    @Override
    public String homeUrl() {
        return HOME_URL;
    }

    @Override
    public String loginUrl() {
        return LOGIN_URL;
    }

    @Override
    public List<TopicSummary> fetchTopics() throws IOException {
        return fetchTopics(BoardCatalog.defaultBoardForSite(id()));
    }

    @Override
    public List<TopicSummary> fetchTopics(BoardDefinition board) throws IOException {
        IOException jsonError = null;
        try {
            List<TopicSummary> topics = parseTopicsFromJson(
                    NetworkClient.getJsonObject(jsonUrlForBoard(board), board.referrer),
                    board
            );
            if (!topics.isEmpty()) {
                return topics;
            }
        } catch (IOException error) {
            jsonError = error;
        }

        try {
            List<TopicSummary> topics = parseTopicsFromRss(
                    NetworkClient.getXml(rssUrlForBoard(board), board.referrer),
                    board
            );
            if (!topics.isEmpty()) {
                return topics;
            }
        } catch (IOException ignored) {
            // Fall through to crawler HTML below.
        }

        try {
            Document document = NetworkClient.getDesktop(board.url, board.referrer);
            List<TopicSummary> topics = parseTopicsFromHtml(document, board);
            if (!topics.isEmpty()) {
                return topics;
            }
        } catch (IOException htmlError) {
            if (jsonError != null) {
                throw jsonError;
            }
            throw htmlError;
        }

        return new ArrayList<>();
    }

    @Override
    public List<BoardDefinition> fetchAvailableBoards() throws IOException {
        List<BoardDefinition> boards = new ArrayList<>();
        for (BoardDefinition board : BoardCatalog.builtInBoards()) {
            if (id().equals(board.siteId)) {
                boards.add(board);
            }
        }

        try {
            boards = BoardCatalog.merge(
                    boards,
                    parseBoardsFromJson(NetworkClient.getJsonObject(CATEGORIES_URL, HOME_URL))
            );
        } catch (IOException ignored) {
            try {
                Document document = NetworkClient.getDesktop("https://linux.do/categories?tl=en", HOME_URL);
                boards = BoardCatalog.merge(boards, parseBoardsFromHtml(document));
            } catch (IOException ignoredAgain) {
                return boards;
            }
        }
        return boards;
    }

    @Override
    public TopicDetail fetchTopic(String url) throws IOException {
        return fetchTopicPage(url, 1);
    }

    @Override
    public TopicDetail fetchTopicPage(String url, int page) throws IOException {
        int pageNumber = Math.max(1, page);
        IOException firstError = null;
        for (String jsonUrl : jsonUrlsForTopic(url)) {
            try {
                TopicDetail detail = fetchTopicPageFromJson(jsonUrl, url, pageNumber);
                if (!detail.posts.isEmpty() || pageNumber > 1 && !detail.hasMore) {
                    return detail;
                }
            } catch (IOException error) {
                if (firstError == null) {
                    firstError = error;
                }
            }
        }

        if (pageNumber > 1) {
            if (firstError != null) {
                throw firstError;
            }
            return new TopicDetail("帖子详情", url, new ArrayList<>(), pageNumber, false);
        }

        for (String rssUrl : rssUrlsForTopic(url)) {
            try {
                TopicDetail detail = parseTopicFromRss(NetworkClient.getXml(rssUrl, url), url);
                if (!detail.posts.isEmpty()) {
                    return detail;
                }
            } catch (IOException error) {
                if (firstError == null) {
                    firstError = error;
                }
            }
        }

        try {
            Document document = NetworkClient.getDesktop(url, HOME_URL);
            return parseTopicFromHtml(document, url);
        } catch (IOException htmlError) {
            if (firstError != null) {
                throw firstError;
            }
            throw htmlError;
        }
    }

    private TopicDetail fetchTopicPageFromJson(
            String jsonUrl,
            String topicUrl,
            int pageNumber
    ) throws IOException {
        JSONObject root = NetworkClient.getJsonObject(topicJsonRequestUrl(jsonUrl), topicUrl);
        return readStreamPage(root, topicUrl, pageNumber, missingIds -> {
            long responseId = root.optLong("id", 0L);
            String topicId = responseId > 0 ? String.valueOf(responseId)
                    : firstNonEmpty(topicIdFromUrl(topicUrl), topicIdFromUrl(jsonUrl));
            String postsUrl = postsJsonUrlForTopic(topicId, missingIds);
            if (postsUrl.isEmpty()) {
                throw new IOException("Linux.do 帖子链接缺少 topic id。");
            }
            JSONObject response = NetworkClient.getJsonObject(postsUrl, topicUrl);
            JSONObject stream = response.optJSONObject("post_stream");
            if (stream == null || stream.optJSONArray("posts") == null) {
                throw new IOException("Linux.do 接口未返回有效帖子数据。");
            }
            return stream.optJSONArray("posts");
        });
    }

    interface MissingPostsFetcher {
        JSONArray fetch(List<String> postIds) throws IOException;
    }

    static TopicDetail readStreamPage(JSONObject root, String topicUrl, int pageNumber,
            MissingPostsFetcher fetcher) throws IOException {
        JSONObject initialStream = root.optJSONObject("post_stream");
        if (initialStream == null || initialStream.optJSONArray("stream") == null
                || initialStream.optJSONArray("posts") == null) {
            throw new IOException("Linux.do 接口未返回有效帖子数据。");
        }
        JSONArray streamIds = streamIds(root);
        int lastPage = topicPageCount(root);
        if (lastPage == 0) {
            return parseTopicFromJson(root, topicUrl, 1);
        }
        // Discourse can preload more or fewer posts than one app page, or a window
        // around a linked reply. Only the stream determines which IDs belong on this page.
        int actualPage = Math.min(Math.max(1, pageNumber), lastPage);
        int start = (actualPage - 1) * POSTS_PAGE_SIZE;
        int end = (int) Math.min(streamIds.length(), start + (long) POSTS_PAGE_SIZE);
        Map<Long, JSONObject> available = new HashMap<>();
        indexPosts(initialStream.optJSONArray("posts"), available);
        List<String> missing = new ArrayList<>();
        for (int i = start; i < end; i++) {
            long id = streamIds.optLong(i, 0L);
            if (id <= 0L) {
                throw new IOException("Linux.do 接口未返回有效楼层编号。");
            }
            if (!available.containsKey(id)) { missing.add(String.valueOf(id)); }
        }
        if (!missing.isEmpty()) {
            indexPosts(fetcher.fetch(missing), available);
        }
        JSONArray page = new JSONArray();
        for (int i = start; i < end; i++) {
            JSONObject item = available.get(streamIds.optLong(i));
            if (item != null) { page.put(item); }
        }
        // Missing/inaccessible replies cannot establish the last readable floor.
        boolean hasMore = actualPage < lastPage;
        int confirmedPages = !hasMore && page.length() < end - start ? 0 : lastPage;
        return parseTopicPage(page, topicTitle(root), topicUrl, actualPage, hasMore, confirmedPages);
    }

    private static void indexPosts(JSONArray posts, Map<Long, JSONObject> byId) {
        for (int i = 0; i < posts.length(); i++) {
            JSONObject item = posts.optJSONObject(i);
            if (item != null && item.optLong("id") > 0L) {
                byId.put(item.optLong("id"), item);
            }
        }
    }

    static List<TopicSummary> parseTopicsFromJson(JSONObject root, BoardDefinition board) {
        List<TopicSummary> topics = new ArrayList<>();
        JSONObject topicList = root.optJSONObject("topic_list");
        JSONArray array = topicList == null ? null : topicList.optJSONArray("topics");
        if (array == null) {
            return topics;
        }

        Map<Integer, String> categories = categoryNames(root.optJSONObject("category_list"));
        for (int i = 0; i < array.length() && topics.size() < 80; i++) {
            JSONObject item = array.optJSONObject(i);
            if (item == null) {
                continue;
            }
            long topicId = item.optLong("id", 0L);
            String title = item.optString("title", "").trim();
            if (topicId == 0L || title.length() < 2) {
                continue;
            }

            long sortTimeMillis = parseInstantMillis(item.optString("bumped_at", ""));
            if (sortTimeMillis <= 0L) {
                sortTimeMillis = parseInstantMillis(item.optString("last_posted_at", ""));
            }
            if (sortTimeMillis <= 0L) {
                sortTimeMillis = parseInstantMillis(item.optString("created_at", ""));
            }
            String label = board.sourceLabel;
            if ("latest".equals(board.boardId)) {
                String categoryName = categories.get(item.optInt("category_id", -1));
                if (categoryName != null && !categoryName.isEmpty()) {
                    label = "Linux.do " + categoryName;
                }
            }

            String meta = label;
            if (sortTimeMillis > 0L) {
                meta += " · " + TIME_FORMATTER.format(Instant.ofEpochMilli(sortTimeMillis));
            }
            // Discourse counts all posts including the opener in posts_count.
            // reply_count is maintained separately and may be smaller.
            int postCount = item.optInt("posts_count", 0);
            int replies = postCount > 0 ? postCount - 1 : item.optInt("reply_count", -1);
            if (replies >= 0) {
                meta += " · " + replies + " 回复";
            }

            String slug = item.optString("slug", "topic").trim();
            if (slug.isEmpty()) {
                slug = "topic";
            }
            topics.add(new TopicSummary(
                    "linuxdo",
                    title,
                    BASE_URL + "/t/" + slug + "/" + topicId,
                    meta,
                    sortTimeMillis
            ));
        }
        return topics;
    }

    static List<TopicSummary> parseTopicsFromRss(Document document, BoardDefinition board) {
        List<TopicSummary> topics = new ArrayList<>();
        for (Element item : document.select("item")) {
            String title = clean(firstText(item, "title"));
            String url = clean(firstText(item, "link"));
            if (title.length() < 2 || url.isEmpty()) {
                continue;
            }

            long sortTimeMillis = parseRssDateMillis(firstText(item, "pubDate"));
            String label = board.sourceLabel;
            String category = clean(firstText(item, "category"));
            if ("latest".equals(board.boardId) && !category.isEmpty()) {
                label = "Linux.do " + category;
            }

            String meta = label;
            if (sortTimeMillis > 0L) {
                meta += " · " + TIME_FORMATTER.format(Instant.ofEpochMilli(sortTimeMillis));
            }
            int replies = repliesFromRssDescription(firstText(item, "description"));
            if (replies >= 0) {
                meta += " · " + replies + " 回复";
            }

            topics.add(new TopicSummary("linuxdo", title, absoluteLinuxDoUrl(url), meta, sortTimeMillis));
            if (topics.size() >= 80) {
                break;
            }
        }
        return topics;
    }

    static List<TopicSummary> parseTopicsFromHtml(Document document, BoardDefinition board) {
        List<TopicSummary> topics = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        for (Element anchor : document.select("a[href]")) {
            String href = anchor.attr("href").trim();
            if (!isTopicHref(href)) {
                continue;
            }
            String title = clean(anchor.text());
            if (title.length() < 2 || title.equalsIgnoreCase("next page")) {
                continue;
            }
            String url = absoluteLinuxDoUrl(href);
            String topicId = topicIdFromUrl(url);
            if (topicId.isEmpty() || seen.contains(topicId)) {
                continue;
            }
            seen.add(topicId);
            topics.add(new TopicSummary("linuxdo", title, url, board.sourceLabel));
            if (topics.size() >= 80) {
                break;
            }
        }
        return topics;
    }

    static List<BoardDefinition> parseBoardsFromJson(JSONObject root) {
        List<BoardDefinition> boards = new ArrayList<>();
        JSONObject categoryList = root.optJSONObject("category_list");
        JSONArray categories = categoryList == null ? null : categoryList.optJSONArray("categories");
        if (categories != null) {
            collectCategories(categories, boards);
        }
        return boards;
    }

    static List<BoardDefinition> parseBoardsFromHtml(Document document) {
        List<BoardDefinition> boards = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        for (Element anchor : document.select("a[href^=/c/], a[href^=https://linux.do/c/]")) {
            String href = anchor.attr("href").trim();
            String[] parts = categoryParts(href);
            if (parts == null || seen.contains(parts[1])) {
                continue;
            }
            String title = clean(anchor.text());
            if (title.length() < 2) {
                continue;
            }
            seen.add(parts[1]);
            boards.add(linuxDoBoard(parts[0], parts[1], title));
        }
        return boards;
    }

    static TopicDetail parseTopicFromJson(JSONObject root, String url) {
        return parseTopicFromJson(root, url, 1);
    }

    static TopicDetail parseTopicFromJson(JSONObject root, String url, int pageNumber) {
        return parseTopicFromJson(
                root,
                url,
                pageNumber,
                streamIds(root).length() > pageNumber * (long) POSTS_PAGE_SIZE,
                topicTitle(root)
        );
    }

    static TopicDetail parseTopicFromJson(
            JSONObject root,
            String url,
            int pageNumber,
            boolean hasMore,
            String titleFallback
    ) {
        String title = firstNonEmpty(topicTitle(root), titleFallback);
        JSONObject stream = root.optJSONObject("post_stream");
        JSONArray array = stream == null ? null : stream.optJSONArray("posts");
        return parseTopicPage(array, title, url, pageNumber, hasMore, topicPageCount(root));
    }

    private static TopicDetail parseTopicPage(JSONArray array, String title, String url, int pageNumber,
            boolean hasMore, int lastPage) {
        List<Post> posts = new ArrayList<>();
        if (array == null) {
            return new TopicDetail(title.isEmpty() ? "帖子详情" : title, url, posts, pageNumber, false);
        }

        for (JSONObject item : sortedJsonPosts(array)) {
            Post post = postFromJson(item);
            if (post != null) {
                posts.add(post);
            }
        }
        if (!hasMore && posts.size() < array.length()) { lastPage = 0; }
        // Stream positions are page offsets; post_number may have gaps and is not an offset.
        return new TopicDetail(title.isEmpty() ? "帖子详情" : title, url, posts, pageNumber,
                hasMore, lastPage, 0);
    }

    static TopicDetail parseTopicFromHtml(Document document, String url) {
        String title = clean(firstText(document, "h1", "title"));
        List<Post> posts = new ArrayList<>();
        Set<Element> seenContent = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Element container : document.select("article, .topic-body, .crawler-post")) {
            Element contentElement = firstElement(container, ".cooked", ".post", ".topic-body", "div");
            if (contentElement == null) {
                contentElement = container;
            }
            if (!seenContent.add(contentElement)) {
                continue;
            }
            ParsedContent content = parsedCooked(contentElement.html());
            if (content.isEmpty()) {
                continue;
            }
            String author = clean(firstText(container, ".creator a", ".names a", "a[href^=/u/]"));
            if (author.isEmpty()) {
                author = "未知作者";
            }
            String avatar = "";
            Element avatarElement = container.selectFirst("img.avatar[src], img[src*=user_avatar]");
            if (avatarElement != null) {
                avatar = absoluteLinuxDoUrl(avatarElement.attr("src"));
            }
            posts.add(new Post(
                    author,
                    avatar,
                    postMetaFromHtml(container),
                    content.replyContext,
                    content.text,
                    content.imageUrls,
                    content.inlineImages,
                    0,
                    content.polls
            ));
        }
        return new TopicDetail(title.isEmpty() ? "帖子详情" : title, url, posts);
    }

    static TopicDetail parseTopicFromRss(Document document, String url) {
        String title = clean(firstText(document, "channel > title", "title"));
        List<Post> posts = new ArrayList<>();
        Set<String> seenItems = new HashSet<>();

        ParsedContent topicDescription = parsedRssDescription(firstText(document, "channel > description"));
        Post descriptionPost = new Post(
                "主题",
                "",
                "",
                topicDescription.replyContext,
                topicDescription.text,
                topicDescription.imageUrls,
                topicDescription.inlineImages,
                0,
                topicDescription.polls
        );

        for (Element item : sortedRssItems(document)) {
            String itemKey = firstNonEmpty(firstText(item, "guid"), firstText(item, "link"));
            if (!itemKey.isEmpty() && !seenItems.add(itemKey)) {
                continue;
            }
            ParsedContent content = parsedRssDescription(firstText(item, "description"));
            if (content.isEmpty()) {
                continue;
            }
            String author = firstNonEmpty(
                    firstText(item, "dc\\:creator", "dc|creator", "creator", "author"),
                    "未知作者"
            );
            String meta = postMetaFromRssDate(firstText(item, "pubDate"));
            posts.add(new Post(
                    author,
                    "",
                    meta,
                    content.replyContext,
                    content.text,
                    content.imageUrls,
                    content.inlineImages,
                    0,
                    content.polls
            ));
        }
        // The channel description may repeat the opening post. Prefer its real
        // item (with author/time) while retaining different items with equal text.
        boolean descriptionAlreadyPresent = false;
        for (Post post : posts) {
            if (clean(post.content).equals(clean(descriptionPost.content))
                    && post.replyContext.equals(descriptionPost.replyContext)
                    && post.imageUrls.equals(descriptionPost.imageUrls)
                    && samePolls(post.polls, descriptionPost.polls)) {
                descriptionAlreadyPresent = true;
                break;
            }
        }
        if (!descriptionAlreadyPresent && !topicDescription.isEmpty()) {
            posts.add(0, descriptionPost);
        }
        return new TopicDetail(title.isEmpty() ? "帖子详情" : title, url, posts);
    }

    static String topicIdFromUrl(String url) {
        if (url == null) {
            return "";
        }
        Matcher matcher = TOPIC_PATH.matcher(absoluteLinuxDoUrl(url));
        return matcher.matches() ? matcher.group(2) : "";
    }

    static List<String> jsonUrlsForTopic(String url) {
        List<String> urls = new ArrayList<>();
        String primary = jsonUrlForTopic(url);
        if (!primary.isEmpty()) {
            urls.add(primary);
        }

        String topicId = topicIdFromUrl(url);
        if (!topicId.isEmpty()) {
            addIfMissing(urls, BASE_URL + "/t/" + topicId + ".json");
        }
        return urls;
    }

    static List<String> rssUrlsForTopic(String url) {
        List<String> urls = new ArrayList<>();
        String primary = rssUrlForTopic(url);
        if (!primary.isEmpty()) {
            urls.add(primary);
        }

        String topicId = topicIdFromUrl(url);
        if (!topicId.isEmpty()) {
            addIfMissing(urls, BASE_URL + "/t/" + topicId + ".rss");
        }
        return urls;
    }

    static String jsonUrlForTopic(String url) {
        Matcher matcher = TOPIC_PATH.matcher(absoluteLinuxDoUrl(url));
        return matcher.matches() ? matcher.group(1) + ".json" : "";
    }

    static String rssUrlForTopic(String url) {
        String jsonUrl = jsonUrlForTopic(url);
        if (jsonUrl.endsWith(".json")) {
            return jsonUrl.substring(0, jsonUrl.length() - ".json".length()) + ".rss";
        }
        return "";
    }

    static String topicJsonRequestUrl(String jsonUrl) {
        if (jsonUrl == null || jsonUrl.trim().isEmpty()) {
            return "";
        }
        String separator = jsonUrl.contains("?") ? "&" : "?";
        return jsonUrl + separator + "track_visit=false&forceLoad=true";
    }

    static String postsJsonUrlForTopic(String topicId, List<String> postIds) {
        if (topicId == null || topicId.trim().isEmpty() || postIds == null || postIds.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder(BASE_URL)
                .append("/t/")
                .append(topicId.trim())
                .append("/posts.json?include_suggested=false");
        for (String postId : postIds) {
            if (postId != null && !postId.trim().isEmpty()) {
                builder.append("&post_ids%5B%5D=").append(postId.trim());
            }
        }
        return builder.toString();
    }

    private static String topicTitle(JSONObject root) {
        return root == null ? "" : root.optString("title", "").trim();
    }

    private static JSONArray streamIds(JSONObject root) {
        JSONObject stream = root == null ? null : root.optJSONObject("post_stream");
        JSONArray ids = stream == null ? null : stream.optJSONArray("stream");
        return ids == null ? new JSONArray() : ids;
    }

    private static int topicPageCount(JSONObject root) {
        int count = streamIds(root).length();
        return count == 0 ? 0 : (count - 1) / POSTS_PAGE_SIZE + 1;
    }

    private static List<JSONObject> sortedJsonPosts(JSONArray array) {
        List<JSONObject> posts = new ArrayList<>();
        List<JSONObject> numbered = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            JSONObject item = array.optJSONObject(i);
            if (item != null) {
                posts.add(item);
                if (item.optInt("post_number", 0) > 0) {
                    numbered.add(item);
                }
            }
        }
        // Leave unnumbered rows in place. Switching between floor and input
        // index in the same comparator would violate transitivity.
        numbered.sort(Comparator.comparingInt(item -> item.optInt("post_number")));
        int next = 0;
        for (int i = 0; i < posts.size(); i++) {
            if (posts.get(i).optInt("post_number", 0) > 0) {
                posts.set(i, numbered.get(next++));
            }
        }
        return posts;
    }

    private static Post postFromJson(JSONObject item) {
        String cooked = item.isNull("cooked") ? "" : item.optString("cooked", "");
        ParsedContent content = parsedCooked(cooked);
        List<Poll> polls = parsedPollsFromJson(item.optJSONArray("polls"), cooked);
        if (polls.isEmpty()) {
            polls = content.polls;
        }
        if (content.isEmpty() && polls.isEmpty()) {
            return null;
        }
        String replyContext = content.replyContext;
        int replyTo = item.optInt("reply_to_post_number", 0);
        if (replyContext.isEmpty() && replyTo > 0) {
            replyContext = "回复 " + replyTo + "楼";
        }
        return new Post(
                firstNonEmpty(
                        item.optString("display_username", ""),
                        item.optString("username", ""),
                        item.optString("name", ""),
                        "未知作者"
                ),
                discourseAvatar(item.optString("avatar_template", "")),
                postMeta(item),
                replyContext,
                content.text,
                content.imageUrls,
                content.inlineImages,
                Math.max(0, item.optInt("post_number", 0)),
                polls
        );
    }

    private static List<Element> sortedRssItems(Document document) {
        List<Element> items = new ArrayList<>(document.select("item"));
        boolean allDated = !items.isEmpty();
        for (Element item : items) {
            if (parseRssDateMillis(firstText(item, "pubDate")) <= 0L) {
                allDated = false;
                break;
            }
        }
        if (allDated) {
            Collections.sort(items, Comparator.comparingLong(
                    item -> parseRssDateMillis(firstText(item, "pubDate"))
            ));
        }
        return items;
    }

    static String postMeta(JSONObject item) {
        long created = parseInstantMillis(firstNonEmpty(
                item.optString("created_at", ""),
                item.optString("createdAt", "")
        ));
        long updated = parseInstantMillis(firstNonEmpty(
                item.optString("updated_at", ""),
                item.optString("last_version_at", ""),
                item.optString("updatedAt", "")
        ));

        String meta = "";
        if (created > 0L) {
            meta = "发表于 " + POST_TIME_FORMATTER.format(Instant.ofEpochMilli(created));
        }
        if (updated > 0L && updated > created + 60_000L) {
            String editText = "编辑 " + POST_TIME_FORMATTER.format(Instant.ofEpochMilli(updated));
            meta = meta.isEmpty() ? editText : meta + " · " + editText;
        }
        return meta;
    }

    private static String postMetaFromHtml(Element container) {
        Element time = container.selectFirst("time[datetime]");
        if (time == null) {
            return "";
        }
        long millis = parseInstantMillis(time.attr("datetime"));
        if (millis <= 0L) {
            String text = clean(time.text());
            return text.isEmpty() ? "" : "发表于 " + text;
        }
        return "发表于 " + POST_TIME_FORMATTER.format(Instant.ofEpochMilli(millis));
    }

    private static String postMetaFromRssDate(String value) {
        long millis = parseRssDateMillis(value);
        if (millis <= 0L) {
            return "";
        }
        return "发表于 " + POST_TIME_FORMATTER.format(Instant.ofEpochMilli(millis));
    }

    private static String jsonUrlForBoard(BoardDefinition board) {
        if ("latest".equals(board.boardId)) {
            return BASE_URL + "/latest.json";
        }
        Matcher matcher = CATEGORY_ID.matcher(board.boardId);
        if (matcher.matches()) {
            return BASE_URL + "/c/" + matcher.group(1) + "/" + matcher.group(2) + ".json";
        }
        String url = board.url.endsWith("/") ? board.url.substring(0, board.url.length() - 1) : board.url;
        return url + ".json";
    }

    private static String rssUrlForBoard(BoardDefinition board) {
        if ("latest".equals(board.boardId)) {
            return BASE_URL + "/latest.rss";
        }
        Matcher matcher = CATEGORY_ID.matcher(board.boardId);
        if (matcher.matches()) {
            return BASE_URL + "/c/" + matcher.group(1) + "/" + matcher.group(2) + ".rss";
        }
        String url = board.url.endsWith("/") ? board.url.substring(0, board.url.length() - 1) : board.url;
        return url + ".rss";
    }

    private static void collectCategories(JSONArray categories, List<BoardDefinition> boards) {
        for (int i = 0; i < categories.length(); i++) {
            JSONObject category = categories.optJSONObject(i);
            if (category == null) {
                continue;
            }
            addCategory(category, boards);
            JSONArray subcategories = category.optJSONArray("subcategory_list");
            if (subcategories != null) {
                collectCategories(subcategories, boards);
            }
        }
    }

    private static void addCategory(JSONObject category, List<BoardDefinition> boards) {
        int categoryId = category.optInt("id", 0);
        String slug = category.optString("slug", "").trim();
        String name = category.optString("name", "").trim();
        if (categoryId <= 0 || slug.isEmpty() || name.isEmpty()) {
            return;
        }
        boards.add(linuxDoBoard(slug, String.valueOf(categoryId), name));
    }

    private static void addIfMissing(List<String> values, String value) {
        if (value == null || value.trim().isEmpty()) {
            return;
        }
        if (!values.contains(value)) {
            values.add(value);
        }
    }

    private static BoardDefinition linuxDoBoard(String slug, String categoryId, String title) {
        return new BoardDefinition(
                "linuxdo",
                "c:" + slug + ":" + categoryId,
                title,
                BASE_URL + "/c/" + slug + "/" + categoryId,
                BASE_URL + "/",
                "Linux.do " + title
        );
    }

    private static Map<Integer, String> categoryNames(JSONObject categoryList) {
        Map<Integer, String> names = new HashMap<>();
        JSONArray categories = categoryList == null ? null : categoryList.optJSONArray("categories");
        if (categories != null) {
            collectCategoryNames(categories, names);
        }
        return names;
    }

    private static void collectCategoryNames(JSONArray categories, Map<Integer, String> names) {
        for (int i = 0; i < categories.length(); i++) {
            JSONObject category = categories.optJSONObject(i);
            if (category == null) {
                continue;
            }
            int categoryId = category.optInt("id", 0);
            String name = category.optString("name", "").trim();
            if (categoryId > 0 && !name.isEmpty()) {
                names.put(categoryId, name);
            }
            JSONArray subcategories = category.optJSONArray("subcategory_list");
            if (subcategories != null) {
                collectCategoryNames(subcategories, names);
            }
        }
    }

    static ParsedContent parsedCooked(String html) {
        Document document = Jsoup.parse(html == null ? "" : html, BASE_URL + "/");
        String replyContext = extractReplyContext(document);
        document.select("aside.quote, blockquote").remove();
        List<Poll> polls = parsedPollsFromCooked(document);
        List<String> imageUrls = new ArrayList<>();
        List<Post.InlineImage> inlineImages = new ArrayList<>();
        for (Element image : document.select("img[src]")) {
            if (isInlineEmoji(image)) {
                String label = inlineEmojiLabel(image);
                String src = absoluteLinuxDoUrl(image.attr("src"));
                if (!src.isEmpty()) {
                    inlineImages.add(new Post.InlineImage(src, label));
                }
                image.replaceWith(new TextNode(" " + label + " "));
                continue;
            }
            String src = absoluteLinuxDoUrl(image.attr("src"));
            if (!src.isEmpty() && !imageUrls.contains(src)) {
                imageUrls.add(src);
            }
            image.remove();
        }
        String text = HtmlText.textWithLineBreaks(document.body());
        return new ParsedContent(text, replyContext, imageUrls, inlineImages, polls);
    }

    private static List<Poll> parsedPollsFromJson(JSONArray array, String cooked) {
        List<Poll> polls = new ArrayList<>();
        if (array == null) {
            return polls;
        }
        Document document = Jsoup.parse(cooked, BASE_URL + "/");
        document.select("aside.quote, blockquote").remove();
        Map<String, String> questions = new HashMap<>();
        for (Element element : document.select("div.poll[data-poll-name]")) {
            questions.put(element.attr("data-poll-name"), firstText(element, ".poll-title"));
        }
        for (int i = 0; i < array.length(); i++) {
            JSONObject poll = array.optJSONObject(i);
            JSONArray optionsJson = poll == null ? null : poll.optJSONArray("options");
            if (optionsJson == null) {
                continue;
            }
            List<Poll.Option> options = new ArrayList<>();
            boolean hasResults = false;
            for (int optionIndex = 0; optionIndex < optionsJson.length(); optionIndex++) {
                JSONObject option = optionsJson.optJSONObject(optionIndex);
                if (option == null) {
                    continue;
                }
                String text = pollText(option.optString("html", ""));
                if (text.isEmpty()) {
                    continue;
                }
                // Discourse's PollOptionSerializer omits votes when this reader cannot see results.
                // The cooked HTML has placeholder counts, so only this optional JSON field is used.
                String votes = option.has("votes") && !option.isNull("votes")
                        ? option.optString("votes", "").trim() : "";
                String result = votes.matches("[0-9]+") ? votes + " 票" : "";
                hasResults |= !result.isEmpty();
                options.add(new Poll.Option(text, result));
            }
            if (!options.isEmpty()) {
                String question = firstNonEmpty(pollText(poll.optString("title", "")),
                        questions.get(poll.optString("name", "")), "投票");
                polls.add(new Poll(question, pollStatus(poll.optString("type", ""),
                        poll.optString("status", ""), hasResults), options));
            }
        }
        return polls;
    }

    private static List<Poll> parsedPollsFromCooked(Document document) {
        List<Poll> polls = new ArrayList<>();
        for (Element element : document.select("div.poll")) {
            List<Poll.Option> options = new ArrayList<>();
            for (Element option : element.select(".poll-container li[data-poll-option-id]")) {
                String text = pollText(option.html());
                if (!text.isEmpty()) {
                    options.add(new Poll.Option(text, ""));
                }
            }
            if (!options.isEmpty()) {
                polls.add(new Poll(firstNonEmpty(firstText(element, ".poll-title"), "投票"),
                        pollStatus(element.attr("data-poll-type"), element.attr("data-poll-status"), false),
                        options));
                // Keep unrecognised content intact; remove only a structurally identified poll.
                element.remove();
            }
        }
        return polls;
    }

    private static String pollText(String html) {
        Document document = Jsoup.parse(html, BASE_URL + "/");
        document.select("script, style").remove();
        for (Element image : document.select("img")) {
            image.replaceWith(new TextNode(firstNonEmpty(image.attr("alt"), "[图片选项]")));
        }
        return HtmlText.textWithLineBreaks(document.body()).trim();
    }

    private static String pollStatus(String type, String status, boolean hasResults) {
        String mode = "multiple".equals(type) ? "多选" : "number".equals(type) ? "数值投票"
                : "ranked_choice".equals(type) ? "排序投票" : "regular".equals(type) ? "单选" : "";
        String state = "closed".equals(status) ? "投票已结束"
                : "open".equals(status) ? "投票进行中" : "";
        String result = hasResults ? "" : "结果请在原站查看";
        return String.join(" · ", nonEmptyParts(mode, state, result));
    }

    private static List<String> nonEmptyParts(String... values) {
        List<String> parts = new ArrayList<>();
        for (String value : values) {
            if (!value.isEmpty()) {
                parts.add(value);
            }
        }
        return parts;
    }

    private static boolean samePolls(List<Poll> left, List<Poll> right) {
        if (left.size() != right.size()) {
            return false;
        }
        for (int i = 0; i < left.size(); i++) {
            Poll a = left.get(i);
            Poll b = right.get(i);
            if (!a.question.equals(b.question) || !a.status.equals(b.status)
                    || a.options.size() != b.options.size()) {
                return false;
            }
            for (int j = 0; j < a.options.size(); j++) {
                if (!a.options.get(j).text.equals(b.options.get(j).text)
                        || !a.options.get(j).result.equals(b.options.get(j).result)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static ParsedContent parsedRssDescription(String html) {
        Document document = Jsoup.parse(html == null ? "" : html, BASE_URL + "/");
        for (Element anchor : document.select("a[href]")) {
            String text = clean(anchor.text()).toLowerCase(Locale.ROOT);
            if (text.equals("阅读完整话题") || text.equals("read full topic")
                    || text.equals("read full discussion")) {
                anchor.remove();
            }
        }
        return parsedCooked(document.body().html());
    }

    private static String extractReplyContext(Document document) {
        Element quote = document.selectFirst("aside.quote blockquote, aside.quote, blockquote");
        if (quote == null) {
            return "";
        }
        String text = clean(quote.text());
        if (text.isEmpty()) {
            return "";
        }
        return "引用：" + abbreviate(text, 120);
    }

    private static String abbreviate(String text, int maxLength) {
        String value = clean(text);
        if (value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength).trim() + "...";
    }

    private static boolean isInlineEmoji(Element image) {
        String value = (
                image.attr("src")
                        + " " + image.attr("class")
                        + " " + image.attr("alt")
                        + " " + image.attr("title")
        ).toLowerCase(Locale.ROOT);
        return value.contains("emoji")
                || value.contains("emoticon")
                || value.contains("twemoji")
                || value.contains("smiley");
    }

    private static String inlineEmojiLabel(Element image) {
        String label = firstNonEmpty(
                image.attr("alt"),
                image.attr("title"),
                image.attr("aria-label")
        );
        return label.isEmpty() ? "[表情]" : label;
    }

    private static String discourseAvatar(String template) {
        if (template == null) {
            return "";
        }
        return absoluteLinuxDoUrl(template.replace("{size}", "96"));
    }

    private static long parseInstantMillis(String value) {
        if (value == null || value.trim().isEmpty()) {
            return 0L;
        }
        try {
            return Instant.parse(value.trim()).toEpochMilli();
        } catch (Exception ignored) {
            return 0L;
        }
    }

    private static long parseRssDateMillis(String value) {
        if (value == null || value.trim().isEmpty()) {
            return 0L;
        }
        try {
            return ZonedDateTime.parse(value.trim(), DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant()
                    .toEpochMilli();
        } catch (Exception ignored) {
            return 0L;
        }
    }

    private static int repliesFromRssDescription(String description) {
        Matcher matcher = RSS_POST_COUNT.matcher(description == null ? "" : description);
        if (!matcher.find()) {
            return -1;
        }
        try {
            return Math.max(0, Integer.parseInt(matcher.group(1)) - 1);
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static boolean isTopicHref(String href) {
        return href.startsWith("/t/") || href.startsWith("https://linux.do/t/");
    }

    private static String[] categoryParts(String href) {
        String value = href;
        int query = value.indexOf('?');
        if (query >= 0) {
            value = value.substring(0, query);
        }
        value = value.replace("https://linux.do", "");
        String[] parts = value.split("/");
        if (parts.length < 4 || !"c".equals(parts[1])) {
            return null;
        }
        return new String[]{parts[2], parts[3]};
    }

    private static String absoluteLinuxDoUrl(String url) {
        if (url == null) {
            return "";
        }
        String value = url.trim();
        if (value.isEmpty()) {
            return "";
        }
        if (value.startsWith("https://") || value.startsWith("http://")) {
            return value;
        }
        if (value.startsWith("//")) {
            return "https:" + value;
        }
        if (value.startsWith("/")) {
            return BASE_URL + value;
        }
        return value;
    }

    private static Element firstElement(Element root, String... selectors) {
        for (String selector : selectors) {
            Element element = root.selectFirst(selector);
            if (element != null) {
                return element;
            }
        }
        return null;
    }

    private static String firstText(Element root, String... selectors) {
        for (String selector : selectors) {
            Element element = root.selectFirst(selector);
            if (element != null) {
                return element.text();
            }
        }
        return "";
    }

    private static String clean(String text) {
        if (text == null) {
            return "";
        }
        return text.replace('\u00a0', ' ').replaceAll("\\s+", " ").trim();
    }

    private static String firstNonEmpty(String... values) {
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) {
                return value.trim();
            }
        }
        return "";
    }

    static final class ParsedContent {
        final String text;
        final String replyContext;
        final List<String> imageUrls;
        final List<Post.InlineImage> inlineImages;
        final List<Poll> polls;

        boolean isEmpty() {
            return text.isEmpty() && replyContext.isEmpty() && imageUrls.isEmpty()
                    && inlineImages.isEmpty() && polls.isEmpty();
        }

        ParsedContent(
                String text,
                String replyContext,
                List<String> imageUrls,
                List<Post.InlineImage> inlineImages,
                List<Poll> polls
        ) {
            this.text = text;
            this.replyContext = replyContext;
            this.imageUrls = imageUrls;
            this.inlineImages = inlineImages;
            this.polls = polls;
        }
    }
}
