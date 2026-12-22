package com.projectplanner.chat;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ChatTextTest {

    private static final String LINK = "https://planner.example.com/projects/1/list?task=2&org=3";

    @Test
    void slackGetsItsThreeCharactersEscapedAndNoMarkup() {
        Map<String, Object> body = ChatText.payload(ChatKind.SLACK, "Ann finished <!channel> R&D <@U123> *now* in <https://evil.test|Site>", LINK);
        assertThat(body).containsOnlyKeys("text", "mrkdwn").containsEntry("mrkdwn", false);
        assertThat(body.get("text")).isEqualTo("Ann finished &lt;!channel&gt; R&amp;D &lt;@U123&gt; *now* in &lt;https://evil.test|Site&gt;\n"
                + "https://planner.example.com/projects/1/list?task=2&amp;org=3");
    }

    @Test
    void anEscapeThatSomebodyTypedStaysWhatTheyTyped() {
        assertThat(ChatText.slack("&lt;!channel&gt;")).isEqualTo("&amp;lt;!channel&amp;gt;");
    }

    @Test
    void discordIsToldToMentionNobodyAndGetsNoMarkup() {
        Map<String, Object> body = ChatText.payload(ChatKind.DISCORD, "Ann finished @everyone <@123> **now** in [Site](https://evil.test) \\*", LINK);
        assertThat(body).containsOnlyKeys("content", "allowed_mentions", "flags")
                .containsEntry("allowed_mentions", Map.of("parse", List.of())).containsEntry("flags", 4);
        assertThat(body.get("content")).isEqualTo("Ann finished @everyone \\<@123\\> \\*\\*now\\*\\* in \\[Site\\](https://evil.test) \\\\\\*\n" + LINK);
    }

    @Test
    void mattermostReadsNoMentionInEitherSpelling() {
        String text = (String) ChatText.payload(ChatKind.MATTERMOST, "Ann finished @channel @all <!here> ![x](https://evil.test/p.png) in Site", LINK).get("text");
        assertThat(text).doesNotContain("@channel").doesNotContain("@all").doesNotContain("<!here").doesNotContain("![")
                .contains("@\u200Bchannel").endsWith("\n" + LINK);
    }

    @Test
    void aTitleCannotAddLinesOfItsOwn() {
        for (ChatKind kind : ChatKind.values()) {
            Map<String, Object> body = ChatText.payload(kind, "One\r\n\ntwo\u2028three\tfour\u0000", null);
            assertThat(body.get(kind == ChatKind.DISCORD ? "content" : "text")).as(kind.label()).isEqualTo("One two three four");
        }
    }

    @Test
    void aLongLineFitsEvenWhenEveryCharacterIsEscaped() {
        String line = ChatText.shorten("*".repeat(900), 500);
        assertThat(line).hasSize(500).endsWith("…");
        assertThat((String) ChatText.payload(ChatKind.DISCORD, line, LINK).get("content")).hasSizeLessThan(2000);
        assertThat(ChatText.shorten("abc", 3)).isEqualTo("abc");
        // Not half of a character that takes two.
        assertThat(ChatText.shorten("ab\uD83D\uDE80cd", 4)).isEqualTo("ab…");
    }
}
