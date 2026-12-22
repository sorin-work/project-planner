package com.projectplanner.chat;

/** Why a message did not arrive, as far as it can be told without repeating what the other side said. */
public enum ChatFailure {
    /** The webhook does not exist any more. */
    REMOVED,
    /** The chat does not take this message. Sending it again would not change that. */
    REFUSED,
    RATE_LIMITED,
    SERVER_ERROR,
    /** No connection, no trusted certificate or no answer in time. */
    UNREACHABLE,
    /** The stored address does not open: JWT_SECRET is another one than when it was saved. */
    UNREADABLE,
    /** The address is on a host this server does not call, any more. */
    NOT_ALLOWED;

    /** Only somebody who changes the channel can mend it, so it is switched off. */
    boolean switchesOff() {
        return this == REMOVED || this == UNREADABLE || this == NOT_ALLOWED;
    }

    /** Worth another try later, with the same message. */
    boolean passes() {
        return this == RATE_LIMITED || this == SERVER_ERROR || this == UNREACHABLE;
    }
}
