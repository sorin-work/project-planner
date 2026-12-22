package com.projectplanner.chat;

public enum ChatKind {
    SLACK("Slack"),
    MATTERMOST("Mattermost"),
    DISCORD("Discord");

    private final String label;

    ChatKind(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
