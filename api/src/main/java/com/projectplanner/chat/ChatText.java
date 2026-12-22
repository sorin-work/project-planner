package com.projectplanner.chat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns a line into what each chat takes. The line has titles and names in it that anybody
 * on the team typed, so it is shown as it was typed and does nothing: no mention wakes a
 * channel up, no markup hides where a link goes and no picture is loaded.
 */
final class ChatText {

    /** Keeps an "@" or "<" from joining what follows, and is not seen. */
    private static final String BREAK = "\u200B";
    private static final int DISCORD_SUPPRESS_EMBEDS = 1 << 2;

    private ChatText() {
    }

    /** The JSON body for a line and, when there is one, the link under it. */
    static Map<String, Object> payload(ChatKind kind, String line, String link) {
        String text = oneLine(line);
        Map<String, Object> body = new LinkedHashMap<>();
        switch (kind) {
            case SLACK -> {
                // Slack asks for these three and no others. Mentions are <!channel> and <@U123>, so they
                // end here; a plain @channel is only read as one with link_names, which is not sent.
                body.put("text", slack(text) + (link == null ? "" : "\n" + slack(link)));
                body.put("mrkdwn", false);
            }
            case DISCORD -> {
                body.put("content", markdown(text) + under(link));
                // Without this, an @everyone in a title is one.
                body.put("allowed_mentions", Map.of("parse", List.of()));
                body.put("flags", DISCORD_SUPPRESS_EMBEDS);
            }
            // Mattermost has no switch for mentions, and reads both @channel and Slack's <!channel>.
            case MATTERMOST -> body.put("text", markdown(text).replace("@", "@" + BREAK).replace("<", "<" + BREAK) + under(link));
        }
        return body;
    }

    private static String under(String link) {
        return link == null ? "" : "\n" + link;
    }

    static String slack(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** A backslash in front of everything Markdown gives a meaning. */
    static String markdown(String text) {
        return text.replaceAll("[\\\\`*_~|\\[\\]<>#]", "\\\\$0");
    }

    /** Line breaks and other control characters as spaces, so that a title cannot add lines of its own. */
    static String oneLine(String text) {
        return text.replaceAll("[\\p{Cntrl}\\u0085\\u2028\\u2029]+", " ").trim();
    }

    /** At most {@code max} characters, never half of a surrogate pair. */
    static String shorten(String text, int max) {
        if (text.length() <= max) {
            return text;
        }
        int end = max - 1;
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end) + "…";
    }
}
