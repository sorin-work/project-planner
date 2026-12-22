package com.projectplanner.label;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import java.io.Serializable;

/** One label on one task. The row goes with either of them by the foreign keys. */
@Entity
@Table(name = "task_labels")
@IdClass(TaskLabel.Key.class)
public class TaskLabel extends PanacheEntityBase {

    @Id
    @Column(name = "task_id")
    public Long taskId;

    @Id
    @Column(name = "label_id")
    public Long labelId;

    public static TaskLabel of(long taskId, long labelId) {
        TaskLabel link = new TaskLabel();
        link.taskId = taskId;
        link.labelId = labelId;
        return link;
    }

    public record Key(Long taskId, Long labelId) implements Serializable {
    }
}
