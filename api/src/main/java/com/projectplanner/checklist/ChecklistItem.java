package com.projectplanner.checklist;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** One line of a task's checklist. It has no dates, no assignee and no part in the plan. */
@Entity
@Table(name = "checklist_items")
public class ChecklistItem extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "task_id", nullable = false)
    public Long taskId;

    @Column(nullable = false, length = 500)
    public String text;

    @Column(nullable = false)
    public boolean done;

    /** Where it stands in the list. There can be gaps between two positions. */
    @Column(nullable = false)
    public int position;

    @Column(name = "done_by")
    public Long doneBy;

    @Column(name = "done_at")
    public Instant doneAt;

    public static List<ChecklistItem> forTask(long taskId) {
        return list("taskId = ?1 order by position, id", taskId);
    }

    /** How far a task's checklist is. */
    public record Counts(int done, int total) {
        public static final Counts NONE = new Counts(0, 0);
    }

    /** The counts of the tasks that have a checklist, in one grouped query however many tasks are asked for. */
    public static Map<Long, Counts> countsOf(Collection<Long> taskIds) {
        Map<Long, Counts> counts = new HashMap<>();
        if (taskIds.isEmpty()) {
            return counts;
        }
        getEntityManager()
                .createQuery("select i.taskId, sum(case when i.done = true then 1 else 0 end), count(i) from ChecklistItem i "
                        + "where i.taskId in :ids group by i.taskId", Object[].class)
                .setParameter("ids", taskIds)
                .getResultList()
                .forEach(row -> counts.put((Long) row[0], new Counts(((Number) row[1]).intValue(), ((Number) row[2]).intValue())));
        return counts;
    }
}
