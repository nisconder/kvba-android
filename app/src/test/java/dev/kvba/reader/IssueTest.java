package dev.kvba.reader;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

import org.junit.Test;

public class IssueTest {
    private static final String STORY = "<item><guid>brief-0123456789abcdef01234567</guid>"
            + "<pubDate>Fri, 18 Dec 2026 03:59:00 +0000</pubDate><category>待确认</category>"
            + "<title>界面与交互</title><description>快照中出现 2 个相关文件</description>"
            + "<content:encoded>&lt;p&gt;结果未知。&lt;/p&gt;&lt;p&gt;&lt;strong&gt;下一步&lt;/strong&gt;　检查 &amp;lt;标题&amp;gt;。&lt;/p&gt;"
            + "&lt;p&gt;依据　尚无结果。&lt;/p&gt;</content:encoded></item>";

    private static Issue parse(String items) throws Exception {
        return new Issue(("<rss version=\"2.0\" xmlns:content=\"http://purl.org/rss/1.0/modules/content/\">"
                + "<channel><title>试读 · 简报</title>" + items + "</channel></rss>").getBytes(UTF_8));
    }

    @Test public void notificationsOnlyForNewUnseenActionsAndDigests() throws Exception {
        var initial = parse(STORY);
        var closed = STORY.replace("待确认", "已复查");
        var change = STORY.replace("567</guid>", "568</guid>").replace("待确认", "进展汇总");
        var action = STORY.replace("567</guid>", "569</guid>");
        var learn = STORY.replace("567</guid>", "56a</guid>").replace("待确认", "学习");
        var latest = parse(action + closed + change + learn);
        java.util.Set<String> none = java.util.Set.of();
        assertTrue(initial.arrivals(null, none).isEmpty());
        assertTrue(latest.arrivals(latest, none).isEmpty());
        assertTrue(parse(closed).arrivals(initial, none).isEmpty());
        var delta = latest.arrivals(initial, none);
        assertEquals(2, delta.size());
        assertTrue(delta.get(0).pending());
        assertFalse(delta.get(1).pending());
        assertEquals(1, latest.arrivals(initial, java.util.Set.of(delta.get(0).getId())).size());
    }

    @Test public void arrivalsKeepFeedOrderAndTreatCorrectionsAsDistinctStories() throws Exception {
        var previous = parse(STORY);
        var first = STORY.replace("567</guid>", "567-c1</guid>");
        var second = STORY.replace("567</guid>", "567-c2</guid>");
        var third = STORY.replace("567</guid>", "567-c3</guid>");
        var latest = parse(second + first + third + STORY);
        var seen = java.util.Set.of(latest.stories.get(1).getId(), "old-id");
        for (var story : latest.stories) assertSame(story, latest.getById().get(story.getId()));
        assertEquals(java.util.List.of(latest.stories.get(0), latest.stories.get(2)),
                latest.arrivals(previous, seen));
        assertTrue(previous.arrivals(latest, java.util.Set.of()).isEmpty());
    }

    @Test public void localReaderPreservesOrderContentAndCorrection() throws Exception {
        assertTrue(parse("").stories.isEmpty());
        var issue = parse(STORY.replace("567</guid>", "567-c2</guid>") + STORY);
        assertEquals("试读", issue.name);
        assertEquals(2, issue.stories.size());
        assertTrue(issue.stories.get(0).correction());
        assertFalse(issue.stories.get(1).correction());
        var s = issue.stories.get(1);
        assertTrue(s.pending());
        assertEquals("界面与交互", s.title);
        assertEquals("结果未知。", s.teaser());
        assertEquals("下一步　检查 <标题>。", s.paragraphs[1]);
        assertTrue(s.time > 0);
    }

    @Test public void correctionResolvesOnlyItsOwnBaseEvenWhenTheGuidStartsWithC() throws Exception {
        var base = STORY.replace("brief-0", "brief-c");
        var update = base.replace("567</guid>", "567-c12</guid>");
        var issue = parse(STORY + update + base);
        assertSame(issue.stories.get(2), issue.originalOf(issue.stories.get(1)));
        assertNull(issue.originalOf(issue.stories.get(2)));
        assertNull(parse(update).originalOf(issue.stories.get(1)));
    }

    @Test public void digestKeepsBothFactsButListsOnlyTheFirstImpact() throws Exception {
        var story = parse(STORY.replace("待确认","进展汇总").replace("结果未知。","界面与交互。可以直接看解法。\n\n学习记录单独显示。")).stories.get(0);
        assertFalse(story.pending());
        assertEquals("可以直接看解法。", story.teaser());
        assertTrue(story.paragraphs[0].contains("学习记录单独显示。"));
    }

    @Test public void noExternalEntitiesMissingFieldsOrDuplicates() {
        assertThrows(Exception.class, () -> parse("<!DOCTYPE data SYSTEM 'file:///private'>"));
        assertThrows(Exception.class, () -> parse(STORY + STORY));
        assertThrows(Exception.class, () -> parse(STORY.replace("guid", "x")));
        assertThrows(Exception.class, () -> parse("<item><guid>invalid</guid></item>"));
        assertThrows(Exception.class, () -> parse("<tag>".repeat(2048)));
    }
    @Test public void failureTeaserFinishesTheFirstStepWhileTheArticleKeepsTheRest() throws Exception {
        var item = STORY.replace("界面与交互", "Rust 测试编译失败")
            .replace("检查 &amp;lt;标题&amp;gt;。", "查看第一处编译错误。修复后先重新编译，再运行用例。");
        var story = parse(item).stories.get(0);
        assertEquals("查看第一处编译错误。", story.teaser());
        assertTrue(story.paragraphs[1].endsWith("修复后先重新编译，再运行用例。"));
        assertEquals("查看编译日志", parse(item.replace("查看第一处编译错误。修复后先重新编译，再运行用例。", "查看编译日志"))
            .stories.get(0).teaser());
    }

    @Test public void failedChecksSurfaceTheFirstActionWithoutRewritingTheArticle() throws Exception {
        var item = STORY.replace("界面与交互", "类型检查失败");
        var alert = parse(item).stories.get(0);
        assertEquals("检查 <标题>。", alert.teaser());
        assertEquals("结果未知。", alert.paragraphs[0]);
        assertEquals("结果未知。", parse(item.replace("待确认","进展汇总")).stories.get(0).teaser());
        assertEquals("结果未知。", parse(item.replace("下一步","建议")).stories.get(0).teaser());
    }
}
