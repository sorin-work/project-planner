package com.projectplanner.label;

import com.projectplanner.activity.ActivityLog;
import com.projectplanner.common.ApiException;
import com.projectplanner.common.Fails;
import com.projectplanner.label.LabelDtos.LabelRequest;
import com.projectplanner.label.LabelDtos.LabelResponse;
import com.projectplanner.org.Membership;
import com.projectplanner.org.OrgAccess;
import com.projectplanner.org.Organisation;
import com.projectplanner.project.Project;
import io.quarkus.security.Authenticated;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceException;
import jakarta.transaction.Transactional;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;
import org.hibernate.exception.ConstraintViolationException;
import org.jboss.resteasy.reactive.ResponseStatus;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** The labels of an organisation. Putting them on a task is part of creating and changing the task. */
@Path("/api/orgs/{orgId}/labels")
@Authenticated
@Tag(name = "Labels")
public class LabelResource {

    /** The unique constraint on one name per organisation, from V41. */
    private static final String NAME_CONSTRAINT = "uq_labels_name";

    private final OrgAccess access;
    private final ActivityLog activity;
    private final EntityManager em;
    private final Clock clock;

    public LabelResource(OrgAccess access, ActivityLog activity, EntityManager em, Clock clock) {
        this.access = access;
        this.activity = activity;
        this.em = em;
        this.clock = clock;
    }

    @GET
    @Operation(summary = "List the labels",
            description = "For the team, by name, each with the number of tasks it is on. "
                    + "Client viewers see the labels on the tasks they can open, and not this list: a name can be about another client.")
    public List<LabelResponse> list(@PathParam("orgId") long orgId) {
        access.team(orgId);
        Map<Long, Long> counts = new HashMap<>();
        em.createQuery("select t.labelId, count(t) from TaskLabel t, Label l where l.id = t.labelId and l.organisationId = :org "
                        + "group by t.labelId", Object[].class)
                .setParameter("org", orgId)
                .getResultList()
                .forEach(row -> counts.put((Long) row[0], (Long) row[1]));
        return Label.<Label>list("organisationId = ?1 order by nameKey", orgId).stream()
                .map(l -> response(l, counts.getOrDefault(l.id, 0L))).toList();
    }

    @POST
    @Transactional
    @ResponseStatus(201)
    @Operation(summary = "Add a label", description = "For owners and managers.")
    @Fails(status = 409, code = "label_taken", when = "the organisation already has a label with this name, whatever the case")
    public LabelResponse create(@PathParam("orgId") long orgId, @Valid @NotNull LabelRequest request) {
        access.manager(orgId);
        lockLabels(orgId);
        Label label = new Label();
        label.organisationId = orgId;
        label.createdAt = Instant.now(clock);
        apply(label, request);
        write(label, label::persist);
        return response(label, 0);
    }

    @PUT
    @Path("/{labelId}")
    @Transactional
    @Operation(summary = "Change a label", description = "For owners and managers. It changes on every task that has it.")
    @Fails(status = 409, code = "label_taken", when = "the organisation already has a label with this name, whatever the case")
    public LabelResponse update(@PathParam("orgId") long orgId, @PathParam("labelId") long labelId,
                                @Valid @NotNull LabelRequest request) {
        Membership me = access.manager(orgId);
        lockLabels(orgId);
        Label label = labelIn(orgId, labelId);
        String before = label.name;
        apply(label, request);
        write(label, () -> { });
        if (!before.equals(label.name)) {
            activity.record(orgId, null, null, me.userId, "label.renamed", "Renamed the label " + before + " to " + label.name);
        }
        return response(label, tasksWith(labelId));
    }

    @DELETE
    @Path("/{labelId}")
    @Transactional
    @ResponseStatus(204)
    @Operation(summary = "Delete a label",
            description = "For owners and managers. It is taken off every task that has it. The tasks stay.")
    public void delete(@PathParam("orgId") long orgId, @PathParam("labelId") long labelId) {
        Membership me = access.manager(orgId);
        lockLabels(orgId);
        Label label = labelIn(orgId, labelId);
        lockProjectsWith(labelId);
        long tasks = tasksWith(labelId);
        label.delete();
        activity.record(orgId, null, null, me.userId, "label.deleted",
                "Deleted the label " + label.name + (tasks == 0 ? "" : ", which was on " + tasks + (tasks == 1 ? " task" : " tasks")));
    }

    /**
     * Label changes of one organisation happen one after the other: its row is locked, so the
     * check for a name that is taken sees what another request just added. The unique
     * constraint is still there, and {@link #write} answers it the same way.
     */
    private static void lockLabels(long orgId) {
        Organisation.findById(orgId, LockModeType.PESSIMISTIC_WRITE);
    }

    /**
     * Deleting a label takes it off tasks, and whatever writes to a task's rows has its
     * project's row first. In the order of their ids, as everything that locks several projects.
     */
    private static void lockProjectsWith(long labelId) {
        Project.find("id in (select t.projectId from Task t, TaskLabel l where l.taskId = t.id and l.labelId = ?1) order by id", labelId)
                .withLock(LockModeType.PESSIMISTIC_WRITE).list();
    }

    private static long tasksWith(long labelId) {
        return TaskLabel.count("labelId", labelId);
    }

    private static void apply(Label label, LabelRequest request) {
        boolean taken = Label.<Label>find("organisationId = ?1 and nameKey = ?2", label.organisationId, Label.keyOf(request.name()))
                .stream().anyMatch(l -> !Objects.equals(l.id, label.id));
        if (taken) {
            throw labelTaken(Label.tidy(request.name()));
        }
        label.setName(request.name());
        label.color = request.color();
    }

    /** Writes now, so that a name taken at the same moment is a 409 and not a failure at commit. */
    private void write(Label label, Runnable change) {
        try {
            change.run();
            em.flush();
        } catch (PersistenceException e) {
            for (Throwable cause = e; cause != null; cause = cause.getCause()) {
                String text = cause instanceof ConstraintViolationException violation && violation.getConstraintName() != null
                        ? violation.getConstraintName() : String.valueOf(cause.getMessage());
                if (text.toLowerCase(Locale.ROOT).contains(NAME_CONSTRAINT)) {
                    throw labelTaken(label.name);
                }
            }
            throw e;
        }
    }

    private static ApiException labelTaken(String name) {
        return ApiException.conflict("label_taken", "There is already a label called " + name);
    }

    private static Label labelIn(long orgId, long labelId) {
        Label label = Label.findById(labelId);
        if (label == null || !Objects.equals(label.organisationId, orgId)) {
            throw ApiException.notFound("Label");
        }
        return label;
    }

    private static LabelResponse response(Label label, long taskCount) {
        return new LabelResponse(label.id, label.name, label.color, taskCount);
    }
}
