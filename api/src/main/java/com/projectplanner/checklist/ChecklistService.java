package com.projectplanner.checklist;

import com.projectplanner.common.ApiException;
import com.projectplanner.org.Membership;
import com.projectplanner.task.Task;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.persistence.LockModeType;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Changes to the checklist of a task. Each one takes the task's row first and holds it to the
 * commit, and only then reads the items, so changes to one list happen one after the other: two
 * people who add or move at once never end on the same place, and a move never writes back an
 * item as it was before somebody ticked it.
 *
 * <p>The task's row is the only one taken here, besides the items under it. The project's row,
 * which comes before it in the order everywhere else, is left alone on purpose: nothing of the
 * project depends on a checklist, and a tick should not wait for somebody saving time. That is
 * safe as long as nothing here asks for a project, membership or organisation row afterwards,
 * which is one of the reasons why no line is written to the activity log.
 *
 * <p>The other is that the log would be nothing but ticks. An item remembers who ticked it and
 * when, which is what the log would have said.
 */
@ApplicationScoped
public class ChecklistService {

    /** The most items on one task. */
    public static final int MAX_ITEMS = 100;
    public static final int MAX_TEXT = 500;

    private final Clock clock;

    public ChecklistService(Clock clock) {
        this.clock = clock;
    }

    /** Adds the texts at the end, in their order. All of them or, when they do not fit, none. */
    public List<ChecklistItem> add(long taskId, List<String> texts) {
        lock(taskId);
        List<ChecklistItem> items = ChecklistItem.forTask(taskId);
        int room = MAX_ITEMS - items.size();
        if (texts.size() > room) {
            throw ApiException.conflict("checklist_full", "A checklist can have " + MAX_ITEMS + " items. "
                    + (room == 0 ? "This one is full." : room == 1 ? "There is room for one more." : "There is room for " + room + " more."));
        }
        int position = items.isEmpty() ? 0 : items.getLast().position + 1;
        List<ChecklistItem> added = new ArrayList<>();
        for (String text : texts) {
            ChecklistItem item = new ChecklistItem();
            item.taskId = taskId;
            item.text = oneLine(text);
            item.position = position++;
            item.persist();
            added.add(item);
        }
        return added;
    }

    /** Changes the text, the tick or both. Ticking what is ticked already keeps who did it first. */
    public ChecklistItem update(Membership me, long taskId, long itemId, String text, Boolean done) {
        lock(taskId);
        ChecklistItem item = item(itemId);
        if (text != null) {
            item.text = oneLine(text);
        }
        if (done != null && done != item.done) {
            item.done = done;
            item.doneBy = done ? me.userId : null;
            item.doneAt = done ? Instant.now(clock) : null;
        }
        return item;
    }

    /** Puts the item at {@code place}, counted from 0, or at the end when that is further. Gives the whole list in its new order. */
    public List<ChecklistItem> move(long taskId, long itemId, int place) {
        lock(taskId);
        ChecklistItem item = item(itemId);
        List<ChecklistItem> items = new ArrayList<>(ChecklistItem.forTask(taskId));
        items.remove(item);
        items.add(Math.min(place, items.size()), item);
        for (int i = 0; i < items.size(); i++) {
            items.get(i).position = i;
        }
        return items;
    }

    public void delete(long taskId, long itemId) {
        lock(taskId);
        item(itemId).delete();
    }

    /** Locks the task's row. The task can have been deleted since the caller looked at it. */
    private static void lock(long taskId) {
        if (Task.find("id", taskId).withLock(LockModeType.PESSIMISTIC_WRITE).list().isEmpty()) {
            throw ApiException.notFound("Task");
        }
    }

    /** Read only under the lock, and never before it: an item that is in the session already would not be read again. */
    private static ChecklistItem item(long itemId) {
        ChecklistItem item = ChecklistItem.findById(itemId);
        if (item == null) {
            throw ApiException.notFound("Checklist item");
        }
        return item;
    }

    /** An item is one line: line breaks, tabs and other control characters become a space. */
    private static String oneLine(String text) {
        return text.replaceAll("[\\x00-\\x20]+", " ").trim();
    }
}
