package com.projectplanner.invoice;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class PaymentRuleTest {

    private static final LocalDate DUE = LocalDate.of(2026, 3, 10);

    private static PaymentState state(long paid, LocalDate dueOn, boolean cancelled, LocalDate today) {
        return PaymentRule.state(10_000, paid, dueOn, cancelled, today);
    }

    @Test
    void beforeItIsDueAnInvoiceIsOpenPartlyPaidOrPaid() {
        assertThat(state(0, DUE, false, DUE.minusDays(5))).isEqualTo(PaymentState.OPEN);
        assertThat(state(1, DUE, false, DUE.minusDays(5))).isEqualTo(PaymentState.PARTLY_PAID);
        assertThat(state(9_999, DUE, false, DUE.minusDays(5))).isEqualTo(PaymentState.PARTLY_PAID);
        assertThat(state(10_000, DUE, false, DUE.minusDays(5))).isEqualTo(PaymentState.PAID);
    }

    @Test
    void itIsOverdueFromTheDayAfterItsDueDate() {
        assertThat(state(0, DUE, false, DUE)).as("the whole due date is left to pay").isEqualTo(PaymentState.OPEN);
        assertThat(state(0, DUE, false, DUE.plusDays(1))).isEqualTo(PaymentState.OVERDUE);
    }

    @Test
    void pastItsDueDateAndPaidInPartIsOverdueAndPaidIsPaid() {
        assertThat(state(4_000, DUE, false, DUE.plusDays(1))).isEqualTo(PaymentState.OVERDUE);
        assertThat(state(10_000, DUE, false, DUE.plusYears(1))).isEqualTo(PaymentState.PAID);
    }

    @Test
    void withoutADueDateItIsNeverOverdue() {
        assertThat(state(0, null, false, DUE.plusYears(10))).isEqualTo(PaymentState.OPEN);
        assertThat(state(1, null, false, DUE.plusYears(10))).isEqualTo(PaymentState.PARTLY_PAID);
    }

    @Test
    void aCancelledInvoiceIsCancelledWhateverWasPaidAndThePaymentsGoBack() {
        for (long paid : new long[] {0, 4_000, 10_000}) {
            assertThat(state(paid, DUE, true, DUE.plusDays(1))).isEqualTo(PaymentState.CANCELLED);
            assertThat(PaymentRule.open(10_000, paid, true)).isZero();
            assertThat(PaymentRule.toPayBack(paid, true)).isEqualTo(paid);
        }
        assertThat(PaymentRule.open(10_000, 4_000, false)).isEqualTo(6_000);
        assertThat(PaymentRule.toPayBack(4_000, false)).isZero();
    }

    @Test
    void anInvoiceOverNothingHasNothingOpen() {
        assertThat(PaymentRule.state(0, 0, DUE, false, DUE.plusDays(1))).isEqualTo(PaymentState.PAID);
    }

    @Test
    void theClientsTermsWinAndNoneIsNoDueDate() {
        assertThat(PaymentRule.terms(30, 14)).isEqualTo(14);
        assertThat(PaymentRule.terms(30, 0)).as("due at once is a choice too").isZero();
        assertThat(PaymentRule.terms(30, null)).isEqualTo(30);
        assertThat(PaymentRule.terms(null, null)).isNull();
        assertThat(PaymentRule.dueOn(LocalDate.of(2026, 1, 31), 30)).isEqualTo(LocalDate.of(2026, 3, 2));
        assertThat(PaymentRule.dueOn(DUE, 0)).isEqualTo(DUE);
        assertThat(PaymentRule.dueOn(DUE, null)).isNull();
    }
}
