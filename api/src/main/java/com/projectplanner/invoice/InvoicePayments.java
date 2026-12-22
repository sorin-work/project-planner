package com.projectplanner.invoice;

import com.projectplanner.activity.ActivityLog;
import com.projectplanner.auth.User;
import com.projectplanner.client.Client;
import com.projectplanner.common.ApiException;
import com.projectplanner.invoice.InvoiceDtos.PaymentRequest;
import com.projectplanner.invoice.InvoiceDtos.PaymentResponse;
import com.projectplanner.org.Membership;
import com.projectplanner.org.Organisation;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.persistence.LockModeType;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import static com.projectplanner.common.Text.blankToNull;

/**
 * The payments of issued invoices, and the due date.
 *
 * <p>Payments are rows next to the invoice, which itself never changes. Adding one takes the
 * organisation's row and then the invoice's, the order {@link InvoiceService} takes them in, so
 * two payments at the same moment see each other and never add up to more than the total, and
 * a payment and a credit note never pass each other.
 */
@ApplicationScoped
public class InvoicePayments {

    private final ActivityLog activity;
    private final Clock clock;

    public InvoicePayments(ActivityLog activity, Clock clock) {
        this.activity = activity;
        this.clock = clock;
    }

    /** What the payments make of one invoice. {@code state} is null for a draft and for a credit note. */
    public record Standing(PaymentState state, long paidCents, long openCents, long toPayBackCents) {

        static final Standing NONE = new Standing(null, 0, 0, 0);
    }

    static Standing standing(Invoice invoice, long paidCents, boolean cancelled, LocalDate today) {
        if (invoice.status != InvoiceStatus.ISSUED || invoice.kind != InvoiceKind.INVOICE) {
            return Standing.NONE;
        }
        return new Standing(PaymentRule.state(invoice.totalCents, paidCents, invoice.dueOn, cancelled, today), paidCents,
                PaymentRule.open(invoice.totalCents, paidCents, cancelled), PaymentRule.toPayBack(paidCents, cancelled));
    }

    public void add(Membership me, long invoiceId, PaymentRequest request) {
        Organisation org = Organisation.findById(me.organisationId, LockModeType.PESSIMISTIC_WRITE);
        Invoice invoice = locked(me, invoiceId);
        if (invoice.status != InvoiceStatus.ISSUED || invoice.kind != InvoiceKind.INVOICE) {
            throw ApiException.conflict("not_issued", "Only an issued invoice can be paid");
        }
        if (Invoice.count("creditsInvoiceId", invoice.id) > 0) {
            throw ApiException.conflict("already_credited", "This invoice was cancelled with a credit note");
        }
        LocalDate issuedOn = LocalDate.ofInstant(invoice.issuedAt, org.zone());
        // A deposit may arrive before the invoice. A year before it is a slip of the pen.
        if (request.paidOn().isAfter(org.today(clock)) || request.paidOn().isBefore(issuedOn.minusYears(1))) {
            throw ApiException.badRequest("invalid_payment_day",
                    "The day of a payment can't be in the future, nor more than a year before the invoice was issued");
        }
        if (request.amountCents() > PaymentRule.open(invoice.totalCents, paid(invoice.id), false)) {
            throw ApiException.conflict("more_than_open", "The payment is more than what is still open on this invoice");
        }
        InvoicePayment payment = new InvoicePayment();
        payment.invoiceId = invoice.id;
        payment.amountCents = request.amountCents();
        payment.paidOn = request.paidOn();
        payment.note = blankToNull(request.note());
        payment.recordedBy = me.userId;
        payment.createdAt = Instant.now(clock);
        payment.persist();
        // The whole team reads the activity, and amounts are for those who manage.
        activity.record(org.id, null, null, me.userId, "invoice.payment_added",
                "Added a payment of " + payment.paidOn + " to invoice " + invoice.number + " to " + invoice.clientName);
    }

    /**
     * Takes a payment back that was typed wrong, on a cancelled invoice too: otherwise it would
     * ask to pay back money that never arrived.
     */
    public void remove(Membership me, long invoiceId, long paymentId) {
        Organisation.findById(me.organisationId, LockModeType.PESSIMISTIC_WRITE);
        Invoice invoice = locked(me, invoiceId);
        InvoicePayment payment = InvoicePayment.findById(paymentId);
        if (payment == null || !Objects.equals(payment.invoiceId, invoice.id)) {
            throw ApiException.notFound("Payment");
        }
        payment.delete();
        activity.record(me.organisationId, null, null, me.userId, "invoice.payment_removed",
                "Removed the payment of " + payment.paidOn + " from invoice " + invoice.number + " to " + invoice.clientName);
    }

    /** The payments of an invoice in the order the money arrived, with who recorded each. */
    List<PaymentResponse> of(long invoiceId) {
        List<InvoicePayment> payments = InvoicePayment.list("invoiceId = ?1 order by paidOn, id", invoiceId);
        Map<Long, String> names = new HashMap<>();
        var ids = payments.stream().map(p -> p.recordedBy).filter(Objects::nonNull).collect(Collectors.toSet());
        if (!ids.isEmpty()) {
            User.<User>list("id in ?1", ids).forEach(u -> names.put(u.id, u.name));
        }
        return payments.stream().map(p -> new PaymentResponse(p.id, p.amountCents, p.paidOn, p.note,
                p.recordedBy == null ? null : names.get(p.recordedBy), p.createdAt)).toList();
    }

    /** What was paid on an invoice so far. */
    static long paid(long invoiceId) {
        return InvoicePayment.getEntityManager()
                .createQuery("select coalesce(sum(p.amountCents), 0) from InvoicePayment p where p.invoiceId = :invoice", Long.class)
                .setParameter("invoice", invoiceId).getSingleResult();
    }

    /** What was paid on each invoice of an organisation that has payments, in one query. */
    static Map<Long, Long> paidByInvoice(long organisationId) {
        Map<Long, Long> paid = new HashMap<>();
        InvoicePayment.getEntityManager()
                .createQuery("select p.invoiceId, sum(p.amountCents) from InvoicePayment p where p.invoiceId in"
                        + " (select i.id from Invoice i where i.organisationId = :org) group by p.invoiceId", Object[].class)
                .setParameter("org", organisationId).getResultList()
                .forEach(row -> paid.put((Long) row[0], ((Number) row[1]).longValue()));
        return paid;
    }

    /** The payment terms that hold for the client of an invoice today. */
    static Integer terms(Organisation org, Invoice invoice) {
        Client client = Client.findById(invoice.clientId);
        return PaymentRule.terms(org.paymentTermsDays, client == null ? null : client.paymentTermsDays);
    }

    /** A due date typed on a draft: today at the earliest, and no further off than the longest terms. */
    static LocalDate typedDueDate(LocalDate dueOn, LocalDate today) {
        if (dueOn.isBefore(today) || dueOn.isAfter(today.plusDays(PaymentRule.MAX_TERMS_DAYS))) {
            throw ApiException.badRequest("invalid_due_date", "The due date has to be today or later, and within a year");
        }
        return dueOn;
    }

    /** The due date an invoice gets for good when it is issued today: the one typed on the draft, or else the terms'. */
    static LocalDate dueDateAtIssue(Organisation org, Invoice invoice, LocalDate today) {
        if (invoice.dueOn == null) {
            return PaymentRule.dueOn(today, terms(org, invoice));
        }
        if (invoice.dueOn.isBefore(today)) {
            throw ApiException.conflict("due_date_passed", "The due date typed on this draft has passed. Change it or take it off first.");
        }
        return invoice.dueOn;
    }

    private static Invoice locked(Membership me, long invoiceId) {
        Invoice invoice = Invoice.findById(invoiceId, LockModeType.PESSIMISTIC_WRITE);
        if (invoice == null || !Objects.equals(invoice.organisationId, me.organisationId)) {
            throw ApiException.notFound("Invoice");
        }
        return invoice;
    }
}
