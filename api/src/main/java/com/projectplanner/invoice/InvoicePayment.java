package com.projectplanner.invoice;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.time.LocalDate;

/** Money that arrived for an invoice, in cents of its currency. Added or removed, never changed. */
@Entity
@Table(name = "invoice_payments")
public class InvoicePayment extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "invoice_id", nullable = false)
    public Long invoiceId;

    @Column(name = "amount_cents", nullable = false)
    public long amountCents;

    /** The day the money arrived. */
    @Column(name = "paid_on", nullable = false)
    public LocalDate paidOn;

    public String note;

    @Column(name = "recorded_by")
    public Long recordedBy;

    @Column(name = "created_at", nullable = false)
    public Instant createdAt;
}
