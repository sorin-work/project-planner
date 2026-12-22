package com.projectplanner.label;

import com.projectplanner.common.ApiException;
import com.projectplanner.label.LabelDtos.TaskLabelResponse;
import com.projectplanner.project.Project;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Which labels are on which tasks. */
@ApplicationScoped
public class TaskLabels {

    private final EntityManager em;

    public TaskLabels(EntityManager em) {
        this.em = em;
    }

    /** The labels of all these tasks by task, each task's by name, in one query. A task without any is not in it. */
    public Map<Long, List<TaskLabelResponse>> of(Collection<Long> taskIds) {
        Map<Long, List<TaskLabelResponse>> labels = new HashMap<>();
        em.createQuery("select t.taskId, l.id, l.name, l.color from TaskLabel t, Label l "
                        + "where l.id = t.labelId and t.taskId in :ids order by l.nameKey", Object[].class)
                .setParameter("ids", taskIds)
                .getResultList()
                .forEach(row -> labels.computeIfAbsent((Long) row[0], k -> new ArrayList<>())
                        .add(new TaskLabelResponse((Long) row[1], (String) row[2], (LabelColor) row[3])));
        return labels;
    }

    /**
     * Gives a task exactly these labels. The caller holds the lock on the project's row, as for
     * every other write to a task, so two changes to one task do not mix.
     *
     * <p>The labels are locked against being deleted until this is committed. One that somebody
     * is deleting right now is waited for and then missing, which is told like any other id that
     * is not a label of the organisation, instead of failing on the foreign key.
     */
    public void set(Project project, long taskId, Collection<Long> labelIds) {
        Set<Long> wanted = new HashSet<>(labelIds);
        if (!wanted.isEmpty()) {
            List<Label> found = Label.<Label>find("organisationId = ?1 and id in ?2 order by id", project.organisationId, wanted)
                    .withLock(LockModeType.PESSIMISTIC_READ).list();
            if (found.size() != wanted.size()) {
                throw ApiException.badRequest("unknown_label", "One of these labels does not exist any more");
            }
        }
        for (TaskLabel link : TaskLabel.<TaskLabel>list("taskId", taskId)) {
            if (!wanted.remove(link.labelId)) {
                link.delete();
            }
        }
        wanted.forEach(labelId -> TaskLabel.of(taskId, labelId).persist());
    }
}
