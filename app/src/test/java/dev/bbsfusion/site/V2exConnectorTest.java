package dev.bbsfusion.site;

import dev.bbsfusion.core.BoardDefinition;
import dev.bbsfusion.core.TopicDetail;
import dev.bbsfusion.core.TopicSummary;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class V2exConnectorTest {
    @Test
    public void titleOnlyTopicKeepsTheOpeningFloorAndAuthor() throws Exception {
        JSONObject topic = new JSONObject().put("title", "有没有推荐的书？")
                .put("content_rendered", "").put("content", "").put("replies", 1)
                .put("member", new JSONObject().put("username", "alice"));
        TopicDetail detail = V2exConnector.parseTopic(topic, new JSONArray().put(
                new JSONObject().put("content", "一本书")), "https://www.v2ex.com/t/1");
        assertEquals(2, detail.posts.size());
        assertEquals("alice", detail.posts.get(0).author);
        assertEquals("", detail.posts.get(0).content);
        assertEquals(1, detail.posts.get(0).floorNumber);
        assertEquals(2, detail.posts.get(1).floorNumber);
        assertEquals(1, detail.lastPage);
    }

    @Test
    public void missingReplyBodiesDoNotCertifyAnEarlierFloorAsTheLastOne() throws Exception {
        JSONObject topic = new JSONObject().put("title", "测试").put("replies", 2);
        JSONArray replies = new JSONArray().put(new JSONObject().put("content", "第二楼"))
                .put(new JSONObject().put("content", JSONObject.NULL));
        TopicDetail detail = V2exConnector.parseTopic(topic, replies, "https://www.v2ex.com/t/1");
        assertEquals(2, detail.posts.size());
        assertEquals(0, detail.lastPage);
    }

    @Test
    public void quoteAndImageOnlyRepliesDoNotRepeatTheRawMarkup() throws Exception {
        JSONObject topic = new JSONObject().put("title", "测试").put("replies", 2);
        JSONArray replies = new JSONArray()
                .put(new JSONObject().put("content_rendered", "<blockquote>某段话</blockquote>"))
                .put(new JSONObject().put("content_rendered", "<img src='/photo.jpg'>")
                        .put("content", "![](/photo.jpg)"));
        TopicDetail detail = V2exConnector.parseTopic(topic, replies, "https://www.v2ex.com/t/1");
        assertEquals(3, detail.posts.size());
        assertEquals("引用：某段话", detail.posts.get(1).replyContext);
        assertEquals("", detail.posts.get(2).content);
        assertEquals("https://www.v2ex.com/photo.jpg", detail.posts.get(2).imageUrls.get(0));
    }

    @Test
    public void retainsEveryReplyReturnedByTheApiBeyondEightyPosts() throws Exception {
        JSONObject topic = new JSONObject().put("title", "主题").put("content_rendered", "<p>主帖</p>");
        JSONArray replies = new JSONArray();
        for (int i = 1; i <= 100; i++) {
            replies.put(new JSONObject()
                    .put("content_rendered", "<p>回复 " + i + "</p>")
                    .put("member", new JSONObject().put("username", "user" + i)));
        }
        TopicDetail detail = V2exConnector.parseTopic(topic, replies, "https://www.v2ex.com/t/1");
        assertEquals(101, detail.posts.size());
        assertEquals("主帖", detail.posts.get(0).content);
        assertEquals("user100", detail.posts.get(100).author);
        assertEquals("回复 100", detail.posts.get(100).content);
    }

    @Test
    public void extractsTopicsFromPublicApi() throws Exception {
        JSONArray array = new JSONArray(
                "[{"
                        + "\"id\":123,"
                        + "\"title\":\"一个 V2EX 测试主题\","
                        + "\"url\":\"https://www.v2ex.com/t/123\","
                        + "\"last_touched\":1780915200,"
                        + "\"replies\":8,"
                        + "\"node\":{\"title\":\"程序员\"}"
                        + "}]"
        );
        BoardDefinition board = new BoardDefinition(
                "v2ex",
                "latest",
                "最新",
                "https://www.v2ex.com/recent",
                "https://www.v2ex.com/",
                "V2EX 最新"
        );

        List<TopicSummary> topics = V2exConnector.parseTopics(array, board);

        assertEquals(1, topics.size());
        assertEquals("一个 V2EX 测试主题", topics.get(0).title);
        assertEquals("https://www.v2ex.com/t/123", topics.get(0).url);
        assertTrue(topics.get(0).meta.contains("V2EX 程序员"));
        assertEquals(1780915200L * 1000L, topics.get(0).sortTimeMillis);
    }

    @Test
    public void extractsRenderedTextAndImages() {
        V2exConnector.ParsedContent content = V2exConnector.parsedContent(
                "第一行<br><img src=\"//cdn.v2ex.com/a.png\">第二行",
                ""
        );

        assertEquals("第一行\n第二行", content.text);
        assertEquals(1, content.imageUrls.size());
        assertEquals("https://cdn.v2ex.com/a.png", content.imageUrls.get(0));
    }

    @Test
    public void preservesRenderedParagraphBreaks() {
        V2exConnector.ParsedContent content = V2exConnector.parsedContent(
                "<p>第一段</p><p>第二段<br>第三行</p>",
                ""
        );

        assertEquals("第一段\n第二段\n第三行", content.text);
    }

    @Test
    public void keepsInlineEmojiLabelsInRenderedText() {
        V2exConnector.ParsedContent content = V2exConnector.parsedContent(
                "正文<img class=\"emoji\" src=\"/emoji/smile.png\" alt=\":smile:\">后续",
                ""
        );

        assertEquals("正文 :smile: 后续", content.text);
        assertEquals(0, content.imageUrls.size());
        assertEquals(1, content.inlineImages.size());
        assertEquals("https://www.v2ex.com/emoji/smile.png", content.inlineImages.get(0).sourceUrl);
    }

    @Test
    public void separatesBlockquoteFromRenderedText() {
        V2exConnector.ParsedContent content = V2exConnector.parsedContent(
                "<blockquote>被回复的内容</blockquote><p>回复正文</p>",
                ""
        );

        assertEquals("引用：被回复的内容", content.replyContext);
        assertEquals("回复正文", content.text);
    }

    @Test
    public void extractsTopicIdFromTopicUrl() {
        assertEquals("456", V2exConnector.topicIdFromUrl("https://www.v2ex.com/t/456#reply1"));
    }

    @Test
    public void extractsPostTimeMetadata() throws Exception {
        JSONObject item = new JSONObject("{\"created\":1780912200,\"last_modified\":1780915800}");

        assertEquals(
                "发表于 2026-6-8 17:50 · 编辑 2026-6-8 18:50",
                V2exConnector.postMeta(item)
        );
    }
}
