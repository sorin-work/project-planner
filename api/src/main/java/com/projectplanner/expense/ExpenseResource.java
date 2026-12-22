package com.projectplanner.expense;

import com.projectplanner.auth.User;
import com.projectplanner.common.ApiException;
import com.projectplanner.common.CsvWriter;
import com.projectplanner.common.Fails;
import com.projectplanner.expense.ExpenseDtos.ExpenseRequest;
import com.projectplanner.expense.ExpenseDtos.ExpenseResponse;
import com.projectplanner.invoice.InvoiceMath;
import com.projectplanner.org.Membership;
import com.projectplanner.org.OrgAccess;
import com.projectplanner.org.Organisation;
import com.projectplanner.project.Project;
import com.projectplanner.project.ProjectService;
import io.quarkus.security.Authenticated;
import jakarta.transaction.Transactional;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.enums.SchemaType;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.parameters.Parameter;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;
import org.jboss.resteasy.reactive.ResponseStatus;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

@Path("/api")
@Authenticated
@Tag(name = "Expenses")
public class ExpenseResource {

    private final OrgAccess access;
    private final ExpenseService expenses;

    public ExpenseResource(OrgAccess access, ExpenseService expenses) {
        this.access = access;
        this.expenses = expenses;
    }

    @GET
    @Path("/projects/{projectId}/expenses")
    @Operation(summary = "The expenses of a project, newest first",
            description = "For the team: owners, managers and members, not client viewers. Members get their own expenses only. Amounts are in cents.")
    public List<ExpenseResponse> list(@PathParam("projectId") long projectId) {
        Project project = access.project(projectId);
        return expenses.list(access.team(project.organisationId), project);
    }

    @POST
    @Path("/projects/{projectId}/expenses")
    @Transactional
    @ResponseStatus(201)
    @Operation(summary = "Add an expense",
            description = "For the team: owners, managers and members, not client viewers. Your own, owners and managers anybody's with userId.")
    @Fails(status = 400, code = "project_done", when = "the project is finished")
    @Fails(status = 400, code = "date_in_future", when = "the date is more than seven days ahead")
    @Fails(status = 400, code = "unknown_member", when = "userId is not somebody on the team")
    public ExpenseResponse create(@PathParam("projectId") long projectId, @Valid @NotNull ExpenseRequest request) {
        Project project = access.project(projectId);
        return expenses.create(access.team(project.organisationId), project, request);
    }

    @PUT
    @Path("/projects/{projectId}/expenses/{expenseId}")
    @Transactional
    @Operation(summary = "Change an expense",
            description = "For the team: owners, managers and members, not client viewers. Your own only, owners and managers anybody's. Whose it is stays.")
    @Fails(status = 400, code = "project_done", when = "the project is finished")
    @Fails(status = 400, code = "date_in_future", when = "the date is more than seven days ahead")
    @Fails(status = 409, code = "invoiced", when = "the expense is on an invoice or a draft")
    public ExpenseResponse update(@PathParam("projectId") long projectId, @PathParam("expenseId") long expenseId,
                                  @Valid @NotNull ExpenseRequest request) {
        Project project = access.project(projectId);
        return expenses.update(access.team(project.organisationId), project, expenseId, request);
    }

    @DELETE
    @Path("/projects/{projectId}/expenses/{expenseId}")
    @Transactional
    @ResponseStatus(204)
    @Operation(summary = "Delete an expense",
            description = "For the team: owners, managers and members, not client viewers. Your own only, owners and managers anybody's.")
    @Fails(status = 409, code = "invoiced", when = "the expense is on an invoice or a draft")
    public void delete(@PathParam("projectId") long projectId, @PathParam("expenseId") long expenseId) {
        Project project = access.project(projectId);
        expenses.delete(access.team(project.organisationId), project, expenseId);
    }

    @GET
    @Path("/orgs/{orgId}/expenses.csv")
    @Produces("text/csv")
    @Operation(summary = "Expenses as CSV", description = "For owners and managers.")
    @APIResponse(responseCode = "200",
            description = "One row per expense under a header row, as an attachment, with the amounts in the organisation's currency.",
            content = @Content(mediaType = "text/csv", schema = @Schema(type = SchemaType.STRING)))
    @Fails(status = 400, code = "invalid_range", when = "from or to is missing, to is before from, or the range is longer than two years")
    public Response csv(@PathParam("orgId") long orgId,
                        @Parameter(required = true) @QueryParam("from") LocalDate from,
                        @Parameter(required = true) @QueryParam("to") LocalDate to,
                        @QueryParam("projectId") Long projectId) {
        Membership me = access.manager(orgId);
        if (from == null || to == null || to.isBefore(from) || from.plusYears(2).isBefore(to)) {
            throw ApiException.badRequest("invalid_range", "Pass a from and to date, with to on or after from and at most two years later");
        }
        List<Expense> found = projectId == null
                ? Expense.list("organisationId = ?1 and spentOn between ?2 and ?3 order by spentOn, id", me.organisationId, from, to)
                : Expense.list("organisationId = ?1 and spentOn between ?2 and ?3 and projectId = ?4 order by spentOn, id",
                        me.organisationId, from, to, access.projectIn(orgId, projectId).id);
        Map<Long, User> users = new HashMap<>();
        Map<Long, Project> projects = new HashMap<>();
        if (!found.isEmpty()) {
            User.<User>list("id in ?1", found.stream().map(e -> e.userId).collect(Collectors.toSet())).forEach(u -> users.put(u.id, u));
            Project.<Project>list("id in ?1", found.stream().map(e -> e.projectId).collect(Collectors.toSet()))
                    .forEach(p -> projects.put(p.id, p));
        }
        Map<Long, String> clients = ProjectService.clientNames(List.copyOf(projects.values()));
        String currency = Organisation.<Organisation>findById(orgId).currency;

        CsvWriter csv = new CsvWriter().row("date", "member", "email", "client", "project_code", "project", "category",
                "description", "amount", "currency", "billable", "invoiced");
        for (Expense e : found) {
            User user = users.get(e.userId);
            Project project = projects.get(e.projectId);
            csv.row(e.spentOn, user.name, user.email, project.clientId == null ? "" : clients.get(project.clientId), project.code,
                    project.name, e.category.name().toLowerCase(Locale.ROOT), e.description, InvoiceMath.amount(e.amountCents),
                    currency, e.billable ? "yes" : "no", e.invoiceLineId == null ? "no" : "yes");
        }
        return Response.ok(csv.toString())
                .header("Content-Disposition", "attachment; filename=\"expenses-" + from + "-to-" + to + ".csv\"").build();
    }
}
