package com.projectplanner.org;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

@Entity
@Table(name = "organisations")
public class Organisation extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(nullable = false)
    public String name;

    @Column(nullable = false)
    public String currency = "EUR";

    @Column(nullable = false)
    public String timezone = "UTC";

    @Column(name = "default_hourly_rate", nullable = false)
    public BigDecimal defaultHourlyRate = BigDecimal.ZERO;

    @Column(name = "created_at", nullable = false)
    public Instant createdAt;

    /** Remind people of last week's timesheet on the first working day of the week, without a manager clicking. */
    @Column(name = "auto_reminders", nullable = false)
    public boolean autoReminders;

    /** The day the automatic reminders last went out. */
    @Column(name = "reminders_sent_on")
    public LocalDate remindersSentOn;

    /** The day the daily look at the schedules of the active projects last ran. */
    @Column(name = "schedule_checked_on")
    public LocalDate scheduleCheckedOn;

    /** Days from issuing an invoice to its due date, for clients without terms of their own. Null is no due date. */
    @Column(name = "payment_terms_days")
    public Integer paymentTermsDays;

    /** The day the daily look for overdue invoices last ran. */
    @Column(name = "invoices_checked_on")
    public LocalDate invoicesCheckedOn;

    public ZoneId zone() {
        return ZoneId.of(timezone);
    }

    public LocalDate today(java.time.Clock clock) {
        return LocalDate.now(clock.withZone(zone()));
    }
}
