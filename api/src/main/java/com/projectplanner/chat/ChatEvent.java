package com.projectplanner.chat;

import java.util.EnumSet;
import java.util.Set;

/** What a channel can hear about. */
public enum ChatEvent {
    /** A task that is not a milestone was marked done. */
    TASK_DONE,
    MILESTONE_REACHED,
    /** A project went off track, or its plan now ends after its end date. */
    SCHEDULE,
    HOURS_BUDGET,
    /** Names the amount, so nobody gets it without having asked for it. */
    MONEY_BUDGET,
    /** Belongs to no project, so only a channel for all of them hears it. */
    TIMESHEET_SUBMITTED;

    /** What a new channel hears about when nothing was chosen. */
    static Set<ChatEvent> defaults(boolean oneProject) {
        Set<ChatEvent> events = EnumSet.complementOf(EnumSet.of(MONEY_BUDGET));
        if (oneProject) {
            events.remove(TIMESHEET_SUBMITTED);
        }
        return events;
    }
}
