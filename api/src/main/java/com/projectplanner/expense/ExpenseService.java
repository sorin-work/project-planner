package com.projectplanner.expense;

import com.projectplanner.activity.ActivityLog;
import com.projectplanner.auth.User;
import com.projectplanner.common.ApiException;
import com.projectplanner.expense.ExpenseDtos.ExpenseRequest;
import com.projectplanner.expense.ExpenseDtos.ExpenseResponse;
import com.projectplanner.org.Membership;
import com.projectplanner.org.Organisation;
import com.projectplanner.project.Project;
import com.projectplanner.project.ProjectStatus;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Event;
import jakarta.persistence.LockModeType;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * What a project cost apart from time. People have their own expenses, owners and managers
 * everybody's; an expense of somebody else does not exist for a member (404).
 *
 * <p>Every change takes the project's row first and then the expense's, the order an invoice
 * draft takes them in, so an expense that is being invoiced at this moment is either changed
 * before the draft reads it or refused after.
 */
@ApplicationScoped
public class ExpenseService {

    /** As for time: a trip that is paid ahead of the week is fine, a wrong year is not. */
    static final int MAX_DAYS_AHEAD = 7;

    private final Clock clock;
    private final ActivityLog activity;
    /** Says that a project's expenses have changed, for whoever watches the total (the budget alerts). */
    private final Event<ExpensesChanged> changed;

    public ExpenseService(Clock clock, ActivityLog activity, Event<ExpensesChanged> changed) {
        this.clock = clock;
        this.activity = activity;
        this.changed = changed;
    }

    /** The expenses of a project, newest first: all of them for who manages, otherwise the caller's own. */
    public List<ExpenseResponse> list(Membership me, Project project) {
        List<Expense> expenses = me.role.canManage()
                ? Expense.list("projectId = ?1 order by spentOn desc, id desc", project.id)
                : Expense.list("projectId = ?1 and userId = ?2 order by spentOn desc, id desc", project.id, me.userId);
        Map<Long, String> names = names(expenses);
        return expenses.stream().map(e -> toResponse(e, names.get(e.userId))).toList();
    }

    public ExpenseResponse create(Membership me, Project found, ExpenseRequest request) {
        long userId = whose(me, request.userId());
        Project project = open(found.id);
        Expense expense = new Expense();
        expense.organisationId = project.organisationId;
        expense.projectId = project.id;
        expense.userId = userId;
        // Client work is billable unless said otherwise, as for time.
        expense.billable = project.clientId != null;
        expense.createdAt = Instant.now(clock);
        apply(expense, request);
        expense.persist();
        return done(me, project, expense, "expense.added", "Added");
    }

    public ExpenseResponse update(Membership me, Project found, long expenseId, ExpenseRequest request) {
        Project project = open(found.id);
        Expense expense = editable(me, project, expenseId);
        apply(expense, request);
        return done(me, project, expense, "expense.changed", "Changed");
    }

    public void delete(Membership me, Project found, long expenseId) {
        Project project = Project.locked(found.id);
        Expense expense = editable(me, project, expenseId);
        expense.delete();
        done(me, project, expense, "expense.deleted", "Deleted");
    }

    private void apply(Expense expense, ExpenseRequest request) {
        LocalDate today = Organisation.<Organisation>findById(expense.organisationId).today(clock);
        if (request.date().isAfter(today.plusDays(MAX_DAYS_AHEAD))) {
            throw ApiException.badRequest("date_in_future", "An expense can be dated at most " + MAX_DAYS_AHEAD + " days ahead");
        }
        expense.spentOn = request.date();
        expense.category = request.category();
        expense.description = request.description().trim();
        expense.amountCents = request.amountCents();
        if (request.billable() != null) {
            expense.billable = request.billable();
        }
    }

    /**
     * Tells the alerts and the activity log. The entry has no amount, no category and no
     * description, since the whole team reads it, and no project id, which would put it in
     * the feed of the project, where a client viewer reads it.
     */
    private ExpenseResponse done(Membership me, Project project, Expense expense, String action, String verb) {
        changed.fire(new ExpensesChanged(project.id));
        String name = User.<User>findById(expense.userId).name;
        activity.record(project.organisationId, null, null, me.userId, action,
                verb + " an expense " + (Objects.equals(expense.userId, me.userId) ? "" : "of " + name + " ") + "on " + project.name);
        return toResponse(expense, name);
    }

    /** The project with its row locked, if it still takes expenses. */
    private static Project open(long projectId) {
        Project project = Project.locked(projectId);
        if (project.status == ProjectStatus.DONE) {
            throw ApiException.badRequest("project_done", project.name + " is finished; reopen it to change its expenses");
        }
        return project;
    }

    /** An expense the caller may change, with its row locked. The project's row is locked already. */
    private static Expense editable(Membership me, Project project, long expenseId) {
        Expense expense = Expense.findById(expenseId, LockModeType.PESSIMISTIC_WRITE);
        if (expense == null || !Objects.equals(expense.projectId, project.id)
                || !(me.role.canManage() || Objects.equals(expense.userId, me.userId))) {
            throw ApiException.notFound("Expense");
        }
        if (expense.invoiceLineId != null) {
            throw ApiException.conflict("invoiced", "This expense is on an invoice and can't be changed. It has to come off the draft,"
                    + " or the invoice has to be credited, first.");
        }
        return expense;
    }

    private static long whose(Membership me, Long userId) {
        if (userId == null || Objects.equals(userId, me.userId)) {
            return me.userId;
        }
        if (!me.role.canManage()) {
            throw ApiException.forbidden("You can only add your own expenses");
        }
        if (!Membership.find(me.organisationId, userId).map(m -> m.role.isTeam()).orElse(false)) {
            throw ApiException.badRequest("unknown_member", "Nobody on the team has this id");
        }
        return userId;
    }

    private static Map<Long, String> names(Collection<Expense> expenses) {
        Map<Long, String> names = new HashMap<>();
        if (!expenses.isEmpty()) {
            User.<User>list("id in ?1", expenses.stream().map(e -> e.userId).collect(Collectors.toSet()))
                    .forEach(u -> names.put(u.id, u.name));
        }
        return names;
    }

    private static ExpenseResponse toResponse(Expense e, String userName) {
        return new ExpenseResponse(e.id, e.projectId, e.userId, userName, e.spentOn, e.category, e.description, e.amountCents,
                e.billable, e.invoiceLineId != null);
    }
}
