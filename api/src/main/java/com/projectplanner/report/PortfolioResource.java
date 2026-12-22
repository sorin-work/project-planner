package com.projectplanner.report;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.projectplanner.org.Membership;
import com.projectplanner.org.OrgAccess;
import com.projectplanner.org.Organisation;
import com.projectplanner.org.Role;
import com.projectplanner.project.Project;
import com.projectplanner.project.ProjectDtos.ProjectResponse;
import com.projectplanner.project.ProjectService;
import com.projectplanner.project.ProjectStatus;
import com.projectplanner.report.ProjectHealthService.ProjectHealth;
import com.projectplanner.task.Task;
import io.quarkus.security.Authenticated;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/** Every project as one line of dates, for the page that shows all of them on one timeline. */
@Path("/api/orgs/{orgId}/portfolio")
@Authenticated
@Tag(name = "Planning")
public class PortfolioResource {

    private final OrgAccess access;
    private final ProjectHealthService health;
    private final Clock clock;

    public PortfolioResource(OrgAccess access, ProjectHealthService health, Clock clock) {
        this.access = access;
        this.health = health;
        this.clock = clock;
    }

    @GET
    @Operation(summary = "The dates, health and milestones of every project",
            description = "By name, finished projects and projects without any date included. A client viewer only gets the "
                    + "projects of their client, without the leads.")
    public Portfolio get(@PathParam("orgId") long orgId) {
        Membership me = access.member(orgId);
        List<Project> projects = me.role == Role.CLIENT
                ? Project.list("organisationId = ?1 and clientId = ?2 order by name, id", orgId, me.clientId == null ? -1L : me.clientId)
                : Project.list("organisationId = ?1 order by name, id", orgId);
        // A fixed number of queries for any number of projects: the tasks are read once, for the health and for the dates here.
        Map<Long, List<Task>> tasks = ProjectHealthService.tasksOf(projects);
        Map<Long, ProjectHealth> healths = health.healths(orgId, projects, tasks, me, false);
        List<PortfolioProject> rows = ProjectService.toResponses(projects, false).stream()
                .map(p -> row(p, healths.get(p.id()), tasks.getOrDefault(p.id(), List.of()), me.role.isTeam()))
                .toList();
        return new Portfolio(Organisation.<Organisation>findById(orgId).today(clock), rows);
    }

    private static PortfolioProject row(ProjectResponse p, ProjectHealth health, List<Task> tasks, boolean team) {
        List<PortfolioMilestone> milestones = tasks.stream()
                .filter(t -> t.milestone && dayOf(t) != null)
                .sorted(Comparator.comparing(PortfolioResource::dayOf).thenComparing(t -> t.id))
                .map(t -> new PortfolioMilestone(t.id, t.title, dayOf(t), t.isDone()))
                .toList();
        return new PortfolioProject(p.id(), p.code(), p.name(), p.color(), p.status(), p.clientId(), p.clientName(),
                team ? p.leadId() : null, team ? p.leadName() : null, firstDay(p.startDate(), tasks), health.plannedEnd(),
                health.forecastEnd(), health.endVarianceDays(), health.progress().progressPct(), health.status(), milestones);
    }

    /** The first day anything of the project is on. A task that only has a due date is on that day, as on its timeline. */
    static LocalDate firstDay(LocalDate projectStart, List<Task> tasks) {
        return Stream.concat(Stream.of(Optional.ofNullable(projectStart)),
                        tasks.stream().flatMap(t -> Stream.of(Optional.ofNullable(t.startDate), Optional.ofNullable(t.dueDate))))
                .flatMap(Optional::stream)
                .min(Comparator.naturalOrder())
                .orElse(null);
    }

    private static LocalDate dayOf(Task milestone) {
        return milestone.dueDate != null ? milestone.dueDate : milestone.startDate;
    }

    public record Portfolio(@Schema(description = "Today in the organisation's time zone.") LocalDate today,
                            List<PortfolioProject> projects) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "A field without a value is left out.")
    public record PortfolioProject(long id, String code, String name, String color, ProjectStatus status,
                                   Long clientId, String clientName,
                                   @Schema(description = "Left out for client viewers.") Long leadId,
                                   @Schema(description = "Left out for client viewers.") String leadName,
                                   @Schema(description = "The first day anything is on: the start of the project or the first date of a task, "
                                           + "whichever is earlier.") LocalDate start,
                                   @Schema(description = "The end date of the project.") LocalDate plannedEnd,
                                   @Schema(description = "The last due date of a task.") LocalDate forecastEnd,
                                   @Schema(description = "Working days from plannedEnd to forecastEnd. Positive means the plan runs past the "
                                           + "end of the project.") Integer endVarianceDays,
                                   double progressPct, HealthStatus health,
                                   @Schema(description = "By date. A milestone without a date is not in the list.") List<PortfolioMilestone> milestones) {
    }

    public record PortfolioMilestone(long taskId, String title, LocalDate date, boolean done) {
    }
}
