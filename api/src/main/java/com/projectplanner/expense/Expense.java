package com.projectplanner.expense;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/** Money spent on a project, in cents of the organisation's currency. */
@Entity
@Table(name = "expenses")
public class Expense extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "organisation_id", nullable = false)
    public Long organisationId;

    @Column(name = "project_id", nullable = false)
    public Long projectId;

    /** Who spent it. */
    @Column(name = "user_id", nullable = false)
    public Long userId;

    @Column(name = "spent_on", nullable = false)
    public LocalDate spentOn;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    public ExpenseCategory category;

    @Column(nullable = false)
    public String description;

    @Column(name = "amount_cents", nullable = false)
    public long amountCents;

    @Column(nullable = false)
    public boolean billable;

    /** The invoice line this expense is billed on, if any. While it is on one, a draft's included, it does not change. */
    @Column(name = "invoice_line_id")
    public Long invoiceLineId;

    @Column(name = "created_at", nullable = false)
    public Instant createdAt;

    /** The billable expenses of each project that has any, in cents, in one grouped query. */
    public static Map<Long, Long> billableCents(Collection<Long> projectIds) {
        Map<Long, Long> cents = new HashMap<>();
        if (!projectIds.isEmpty()) {
            getEntityManager()
                    .createQuery("select e.projectId, sum(e.amountCents) from Expense e"
                            + " where e.projectId in :projects and e.billable = true group by e.projectId", Object[].class)
                    .setParameter("projects", projectIds)
                    .getResultList()
                    .forEach(r -> cents.put((Long) r[0], ((Number) r[1]).longValue()));
        }
        return cents;
    }
}
