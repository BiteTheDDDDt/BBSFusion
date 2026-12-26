package dev.bbsfusion.site;

import dev.bbsfusion.core.BoardCatalog;
import dev.bbsfusion.core.BoardDefinition;
import dev.bbsfusion.core.ForumConnector;
import dev.bbsfusion.core.Post;
import dev.bbsfusion.core.TopicDetail;
import dev.bbsfusion.core.TopicSummary;

import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.TextNode;

import java.io.IOException;
import java.net.URLEncoder;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class V2exConnector implements ForumConnector {
    private static final String HOME_URL = "https://www.v2ex.com/";
    private static final String API_BASE_URL = "https://v2ex.com";
    private static final String LOGIN_URL = "https://www.v2ex.com/signin";
    private static final String LATEST_API = API_BASE_URL + "/api/topics/latest.json";
    private static final String NODE_TOPICS_API = API_BASE_URL + "/api/topics/show.json?node_name=";
    private static final String TOPIC_API = API_BASE_URL + "/api/topics/show.json?id=";
    private static final String REPLIES_API = API_BASE_URL + "/api/replies/show.json?topic_id=";
    private static final String NODES_API = API_BASE_URL + "/api/nodes/all.json";
    private static final Pattern TOPIC_ID = Pattern.compile("(?:/t/|[?&]id=)(\\d+)");
    private static final DateTimeFormatter TIME_FORMATTER =
            DateTimeFormatter.ofPattern("M-d HH:mm").withZone(ZoneId.of("Asia/Shanghai"));
    private static final DateTimeFormatter POST_TIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-M-d HH:mm").withZone(ZoneId.of("Asia/Shanghai"));

    @Override
    public String id() {
        return "v2ex";
    }

    @Override
    public String name() {
        return "V2EX";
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
        String endpoint = "latest".equals(board.boardId)
                ? LATEST_API
                : NODE_TOPICS_API + urlEncode(board.boardId);
        return parseTopics(NetworkClient.getJsonArray(endpoint, board.referrer), board);
    }

    @Override
    public List<BoardDefinition> fetchAvailableBoards() throws IOException {
        List<BoardDefinition> boards = new ArrayList<>();
        for (BoardDefinition board : BoardCatalog.builtInBoards()) {
            if (id().equals(board.siteId)) {
                boards.add(board);
            }
        }

        JSONArray nodes;
        try {
            nodes = NetworkClient.getJsonArray(NODES_API, HOME_URL);
        } catch (IOException ignored) {
            return boards;
        }
        List<BoardDefinition> fetched = new ArrayList<>();
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject node = nodes.optJSONObject(i);
            if (node == null) {
                continue;
            }
            String name = node.optString("name", "").trim();
            String title = node.optString("title", "").trim();
            if (name.isEmpty() || title.isEmpty()) {
                continue;
            }
            fetched.add(new BoardDefinition(
                    id(),
                    name,
                    title,
                    "https://www.v2ex.com/go/" + name,
                    HOME_URL,
                    "V2EX " + title
            ));
        }
        return BoardCatalog.merge(boards, fetched);
    }

    @Override
    public TopicDetail fetchTopic(String url) throws IOException {
        String topicId = topicIdFromUrl(url);
        if (topicId.isEmpty()) {
            throw new IOException("V2EX 帖子链接缺少 topic id。");
        }

        JSONArray topicArray = NetworkClient.getJsonArray(TOPIC_API + topicId, HOME_URL);
        JSONObject topic = topicArray.length() == 0 ? null : topicArray.optJSONObject(0);
        JSONArray replies = NetworkClient.getJsonArray(REPLIES_API + topicId, HOME_URL);
        return parseTopic(topic, replies, url);
    }

    static TopicDetail parseTopic(JSONObject topic, JSONArray replies, String url) {
        List<Post> posts = new ArrayList<>();
        String title = topic == null || topic.isNull("title") ? "" : topic.optString("title", "").trim();
        if (topic != null) {
            ParsedContent content = parsedContent(topic);
            // The title is allowed to be the entire question. Keep the author's
            // opening floor without repeating the title in the body.
            if (!title.isEmpty() || !content.isEmpty()) {
                JSONObject member = topic.optJSONObject("member");
                posts.add(new Post(
                        memberName(member, "楼主"),
                        memberAvatar(member),
                        postMeta(topic),
                        content.replyContext,
                        content.text,
                        content.imageUrls,
                        content.inlineImages,
                        1
                ));
            }
        }

        int readableReplies = 0;
        for (int i = 0; i < replies.length(); i++) {
            JSONObject reply = replies.optJSONObject(i);
            if (reply == null) {
                continue;
            }
            ParsedContent content = parsedContent(reply);
            if (content.isEmpty()) {
                continue;
            }
            readableReplies++;
            JSONObject member = reply.optJSONObject("member");
            posts.add(new Post(
                    memberName(member, "未知作者"),
                    memberAvatar(member),
                    postMeta(reply),
                    content.replyContext,
                    content.text,
                    content.imageUrls,
                    content.inlineImages,
                    i + 2
            ));
        }

        int expectedReplies = topic == null ? -1 : topic.optInt("replies", -1);
        int lastPage = expectedReplies >= 0 && readableReplies >= expectedReplies
                && readableReplies == replies.length() ? 1 : 0;
        return new TopicDetail(title.isEmpty() ? "帖子详情" : title, url, posts, 1, false, lastPage, 0);
    }

    static List<TopicSummary> parseTopics(JSONArray array, BoardDefinition board) {
        List<TopicSummary> topics = new ArrayList<>();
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

            long timestamp = firstPositive(
                    item.optLong("last_touched", 0L),
                    item.optLong("last_modified", 0L),
                    item.optLong("created", 0L)
            );
            long sortTimeMillis = timestamp > 0L ? timestamp * 1000L : 0L;

            String label = board.sourceLabel;
            JSONObject node = item.optJSONObject("node");
            if ("latest".equals(board.boardId) && node != null) {
                String nodeTitle = node.optString("title", "").trim();
                if (!nodeTitle.isEmpty()) {
                    label = "V2EX " + nodeTitle;
                }
            }
            String meta = label;
            if (sortTimeMillis > 0L) {
                meta += " · " + TIME_FORMATTER.format(Instant.ofEpochMilli(sortTimeMillis));
            }
            int replies = item.optInt("replies", -1);
            if (replies >= 0) {
                meta += " · " + replies + " 回复";
            }

            String url = item.optString("url", "").trim();
            if (url.isEmpty()) {
                url = "https://www.v2ex.com/t/" + topicId;
            }
            topics.add(new TopicSummary("v2ex", title, normalizeUrl(url), meta, sortTimeMillis));
        }
        return topics;
    }

    static String topicIdFromUrl(String url) {
        if (url == null) {
            return "";
        }
        Matcher matcher = TOPIC_ID.matcher(url);
        return matcher.find() ? matcher.group(1) : "";
    }

    private static ParsedContent parsedContent(JSONObject post) {
        return parsedContent(post.isNull("content_rendered") ? "" : post.optString("content_rendered", ""),
                post.isNull("content") ? "" : post.optString("content", ""));
    }

    static ParsedContent parsedContent(String rendered, String fallback) {
        String html = rendered == null || rendered.trim().isEmpty() ? fallback : rendered;
        Document document = Jsoup.parse(html == null ? "" : html, HOME_URL);
        String replyContext = extractReplyContext(document);
        document.select("blockquote").remove();
        List<String> imageUrls = new ArrayList<>();
        List<Post.InlineImage> inlineImages = new ArrayList<>();
        for (Element image : document.select("img[src]")) {
            if (isInlineEmoji(image)) {
                String label = inlineEmojiLabel(image);
                String src = normalizeUrl(image.attr("src"));
                if (!src.isEmpty()) {
                    inlineImages.add(new Post.InlineImage(src, label));
                }
                image.replaceWith(new TextNode(" " + label + " "));
                continue;
            }
            String src = normalizeUrl(image.attr("src"));
            if (!src.isEmpty() && !imageUrls.contains(src)) {
                imageUrls.add(src);
            }
            image.remove();
        }
        String text = HtmlText.textWithLineBreaks(document.body());
        if (text.isEmpty() && imageUrls.isEmpty() && replyContext.isEmpty() && fallback != null) {
            text = HtmlText.cleanInline(fallback);
        }
        return new ParsedContent(text, replyContext, imageUrls, inlineImages);
    }

    private static String extractReplyContext(Document document) {
        Element quote = document.selectFirst("blockquote");
        if (quote == null) {
            return "";
        }
        String text = HtmlText.cleanInline(quote.text());
        if (text.isEmpty()) {
            return "";
        }
        return "引用：" + abbreviate(text, 120);
    }

    private static String abbreviate(String text, int maxLength) {
        if (text.length() <= maxLength) {
            return text;
        }
        return text.substring(0, maxLength).trim() + "...";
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

    private static String memberName(JSONObject member, String fallback) {
        if (member == null) {
            return fallback;
        }
        String username = member.optString("username", "").trim();
        return username.isEmpty() ? fallback : username;
    }

    private static String memberAvatar(JSONObject member) {
        if (member == null) {
            return "";
        }
        return normalizeUrl(firstNonEmpty(
                member.optString("avatar_large", ""),
                member.optString("avatar_normal", ""),
                member.optString("avatar_mini", "")
        ));
    }

    static String postMeta(JSONObject item) {
        long created = item.optLong("created", 0L);
        long modified = item.optLong("last_modified", 0L);
        String meta = "";
        if (created > 0L) {
            meta = "发表于 " + POST_TIME_FORMATTER.format(Instant.ofEpochSecond(created));
        }
        if (modified > 0L && modified > created + 60L) {
            String editText = "编辑 " + POST_TIME_FORMATTER.format(Instant.ofEpochSecond(modified));
            meta = meta.isEmpty() ? editText : meta + " · " + editText;
        }
        return meta;
    }

    private static String normalizeUrl(String url) {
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
            return "https://www.v2ex.com" + value;
        }
        return value;
    }

    private static long firstPositive(long... values) {
        for (long value : values) {
            if (value > 0L) {
                return value;
            }
        }
        return 0L;
    }

    private static String firstNonEmpty(String... values) {
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) {
                return value.trim();
            }
        }
        return "";
    }

    private static String urlEncode(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (Exception ignored) {
            return value;
        }
    }

    static final class ParsedContent {
        final String text;
        final String replyContext;
        final List<String> imageUrls;
        final List<Post.InlineImage> inlineImages;

        boolean isEmpty() {
            return text.isEmpty() && replyContext.isEmpty() && imageUrls.isEmpty() && inlineImages.isEmpty();
        }

        ParsedContent(
                String text,
                String replyContext,
                List<String> imageUrls,
                List<Post.InlineImage> inlineImages
        ) {
            this.text = text;
            this.replyContext = replyContext;
            this.imageUrls = imageUrls;
            this.inlineImages = inlineImages;
        }
    }
}
