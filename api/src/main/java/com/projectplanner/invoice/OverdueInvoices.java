package com.projectplanner.invoice;

import com.projectplanner.notification.NotificationType;
import com.projectplanner.notification.Notifier;
import com.projectplanner.org.Membership;
import com.projectplanner.org.Organisation;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.persistence.LockModeType;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;

/**
 * Tells owners and managers when an invoice is overdue, once per invoice. Nothing happens on
 * the day an invoice becomes late, so a daily pass at the start of each organisation's day
 * looks, as {@link com.projectplanner.report.ScheduleAlerts} does for the plans.
 */
@ApplicationScoped
public class OverdueInvoices {

    private final Notifier notifier;
    private final Clock clock;

    public OverdueInvoices(Notifier notifier, Clock clock) {
        this.notifier = notifier;
        this.clock = clock;
    }

    @Scheduled(identity = "overdue-invoices", every = "60s", delayed = "50s",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void everyMinute() {
        run();
    }

    /** The daily pass, on the first run of each organisation's day. Answers how many invoices were announced. */
    @ActivateRequestContext
    public int run() {
        List<Organisation> organisations = QuarkusTransaction.requiringNew().call(() -> Organisation.<Organisation>listAll());
        int announced = 0;
        for (Organisation org : organisations) {
            LocalDate today = org.today(clock);
            if (org.invoicesCheckedOn != null && !org.invoicesCheckedOn.isBefore(today)) {
                continue;
            }
            announced += QuarkusTransaction.requiringNew().call(() -> pass(org.id, today));
        }
        return announced;
    }

    /**
     * One organisation's pass, if no other run took this day on already. The update of its row
     * holds off payments and credit notes until the end, so an invoice that is paid at this
     * moment is either seen as paid or was overdue first. What was announced, paid or cancelled
     * is left out by the query, so that the pass does not grow with the years.
     */
    private int pass(long organisationId, LocalDate today) {
        int claimed = Organisation.update("invoicesCheckedOn = ?1 where id = ?2 and (invoicesCheckedOn is null or invoicesCheckedOn < ?1)",
                today, organisationId);
        if (claimed == 0) {
            return 0;
        }
        List<Invoice> overdue = Invoice.<Invoice>find("from Invoice i where i.organisationId = ?1 and i.status = ?2 and i.kind = ?3"
                        + " and i.dueOn < ?4 and i.overdueAnnounced = false"
                        + " and not exists (select n.id from Invoice n where n.creditsInvoiceId = i.id)"
                        + " and i.totalCents > (select coalesce(sum(p.amountCents), 0) from InvoicePayment p where p.invoiceId = i.id)"
                        + " order by i.id", organisationId, InvoiceStatus.ISSUED, InvoiceKind.INVOICE, today)
                .withLock(LockModeType.PESSIMISTIC_WRITE).list();
        if (overdue.isEmpty()) {
            return 0;
        }
        List<Long> managers = Membership.forOrganisation(organisationId).stream()
                .filter(m -> m.role.canManage()).map(m -> m.userId).toList();
        for (Invoice invoice : overdue) {
            invoice.overdueAnnounced = true;
            // Without an actor: whoever issued it hears of it too.
            notifier.notifyAllAboutInvoice(managers, organisationId, NotificationType.INVOICE_OVERDUE, message(invoice), invoice.id);
        }
        return overdue.size();
    }

    /** No amount: a message stays in the inbox of somebody who no longer manages. The invoice's page has it. */
    static String message(Invoice invoice) {
        return "Invoice " + invoice.number + " to " + invoice.clientName + " was due on " + invoice.dueOn + " and is not fully paid";
    }
}
