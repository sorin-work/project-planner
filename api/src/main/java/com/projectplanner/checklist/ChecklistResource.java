package com.projectplanner.checklist;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.projectplanner.auth.User;
import com.projectplanner.common.ApiException;
import com.projectplanner.common.Fails;
import com.projectplanner.org.Membership;
import com.projectplanner.org.OrgAccess;
import com.projectplanner.task.Task;
import io.quarkus.security.Authenticated;
import jakarta.transaction.Transactional;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;
import org.jboss.resteasy.reactive.ResponseStatus;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Path("/api")
@Authenticated
@Tag(name = "Tasks")
public class ChecklistResource {

    private final OrgAccess access;
    private final ChecklistService checklists;

    public ChecklistResource(OrgAccess access, ChecklistService checklists) {
        this.access = access;
        this.checklists = checklists;
    }

    @GET
    @Path("/tasks/{taskId}/checklist")
    @Operation(summary = "List the checklist of a task", description = "In the order of the list. Client viewers see it too.")
    public List<ChecklistItemResponse> list(@PathParam("taskId") long taskId) {
        access.project(task(taskId).projectId);
        return toResponses(ChecklistItem.forTask(taskId));
    }

    @POST
    @Path("/tasks/{taskId}/checklist")
    @Transactional
    @ResponseStatus(201)
    @Operation(summary = "Add items to the checklist of a task",
            description = "For the team: owners, managers and members, not client viewers. One item or several, at the end of the list. "
                    + "Answers with the new items. Either all of them are added or none.")
    @Fails(status = 409, code = "checklist_full", when = "the task would have more than 100 items")
    public List<ChecklistItemResponse> add(@PathParam("taskId") long taskId, @Valid @NotNull AddChecklistItemsRequest request) {
        edit(taskId);
        return toResponses(checklists.add(taskId, request.items().stream().map(NewChecklistItem::text).toList()));
    }

    @PATCH
    @Path("/checklist-items/{itemId}")
    @Transactional
    @Operation(summary = "Tick a checklist item or change its text",
            description = "For the team: owners, managers and members, not client viewers. Only the fields that are sent change. "
                    + "An item that is ticked already keeps who ticked it first.")
    public ChecklistItemResponse update(@PathParam("itemId") long itemId, @Valid @NotNull UpdateChecklistItemRequest request) {
        long taskId = taskOf(itemId);
        Membership me = edit(taskId);
        return toResponses(List.of(checklists.update(me, taskId, itemId, request.text(), request.done()))).getFirst();
    }

    @POST
    @Path("/checklist-items/{itemId}/move")
    @Transactional
    @ResponseStatus(200)
    @Operation(summary = "Move a checklist item to another place in its list",
            description = "For the team: owners, managers and members, not client viewers. Answers with the whole list in its new order.")
    public List<ChecklistItemResponse> move(@PathParam("itemId") long itemId, @Valid @NotNull MoveChecklistItemRequest request) {
        long taskId = taskOf(itemId);
        edit(taskId);
        return toResponses(checklists.move(taskId, itemId, request.position()));
    }

    @DELETE
    @Path("/checklist-items/{itemId}")
    @Transactional
    @ResponseStatus(204)
    @Operation(summary = "Remove a checklist item",
            description = "For the team: owners, managers and members, not client viewers.")
    public void delete(@PathParam("itemId") long itemId) {
        long taskId = taskOf(itemId);
        edit(taskId);
        checklists.delete(taskId, itemId);
    }

    private Membership edit(long taskId) {
        return access.editProject(access.project(task(taskId).projectId));
    }

    private static Task task(long taskId) {
        Task task = Task.findById(taskId);
        if (task == null) {
            throw ApiException.notFound("Task");
        }
        return task;
    }

    /** The task of an item, without loading the item: it is only read once its list is locked. */
    private static long taskOf(long itemId) {
        return ChecklistItem.getEntityManager().createQuery("select i.taskId from ChecklistItem i where i.id = ?1", Long.class)
                .setParameter(1, itemId).getResultStream().findFirst().orElseThrow(() -> ApiException.notFound("Checklist item"));
    }

    private static List<ChecklistItemResponse> toResponses(List<ChecklistItem> items) {
        Set<Long> people = items.stream().map(i -> i.doneBy).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> names = new HashMap<>();
        if (!people.isEmpty()) {
            User.<User>list("id in ?1", people).forEach(u -> names.put(u.id, u.name));
        }
        return items.stream().map(i -> new ChecklistItemResponse(i.id, i.taskId, i.text, i.done, i.doneBy,
                i.doneBy == null ? null : names.get(i.doneBy), i.doneAt)).toList();
    }

    public record AddChecklistItemsRequest(@NotNull @Size(min = 1, max = ChecklistService.MAX_ITEMS) List<@NotNull @Valid NewChecklistItem> items) {
    }

    public record NewChecklistItem(@NotBlank @Size(max = ChecklistService.MAX_TEXT) String text) {
    }

    @Schema(description = "Only the fields that are sent change.")
    public record UpdateChecklistItemRequest(
            @Pattern(regexp = "(?s).*[^\\x00-\\x20].*", message = "must not be blank") @Size(max = ChecklistService.MAX_TEXT) String text,
            Boolean done) {
    }

    public record MoveChecklistItemRequest(
            @Schema(description = "The place in the list, counted from 0. One past the end is the end.") @NotNull @Min(0) Integer position) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "A field without a value is left out. Who ticked it and when are only there on an item that is done.")
    public record ChecklistItemResponse(long id, long taskId, String text, boolean done, Long doneById, String doneByName, Instant doneAt) {
    }
}
