package com.projectplanner.invoice;

import com.projectplanner.activity.ActivityEntry;
import com.projectplanner.mail.MailOutbox;
import com.projectplanner.notification.Notification;
import com.projectplanner.notification.NotificationMailer;
import com.projectplanner.notification.NotificationType;
import com.projectplanner.schedule.WorkCalendar;
import com.projectplanner.support.Api;
import com.projectplanner.support.Api.Account;
import com.projectplanner.support.Mailbox;
import com.projectplanner.support.TestClock;
import io.quarkus.mailer.Mail;
import io.quarkus.mailer.MockMailbox;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.ValidatableResponse;
import jakarta.inject.Inject;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;

@QuarkusTest
class InvoicePaymentTest {

    /** New organisations are in UTC. */
    private static final LocalDate TODAY = LocalDate.now(ZoneOffset.UTC);
    private static final LocalDate WEEK = WorkCalendar.weekStart(TODAY).minusWeeks(2);

    @Inject
    OverdueInvoices overdue;

    @Inject
    NotificationMailer mailer;

    @Inject
    MockMailbox mockMailbox;

    @Inject
    MailOutbox outbox;

    @Inject
    SessionFactory sessionFactory;

    @AfterEach
    void resetClock() {
        TestClock.reset();
    }

    /** An organisation with a client and a project at 100 an hour, and an hour of approved time on each of five days. */
    private record Shop(Account owner, long clientId, long projectId) {

        String path(String rest) {
            return "/api/orgs/" + owner.orgId() + "/invoices" + rest;
        }

        /** A draft of one of the five hours: 100.00. */
        long draft(int day) {
            return owner.as().body(Map.of("clientId", clientId, "from", WEEK.plusDays(day).toString(), "to", WEEK.plusDays(day).toString()))
                    .post(path("")).then().statusCode(201).body("totalCents", equalTo(10_000)).extract().<Number>path("id").longValue();
        }

        long issued(int day) {
            long id = draft(day);
            issue(id).statusCode(200);
            return id;
        }

        ValidatableResponse issue(long id) {
            return owner.as().post(path("/" + id + "/issue")).then();
        }

        ValidatableResponse get(long id) {
            return owner.as().get(path("/" + id)).then().statusCode(200);
        }

        ValidatableResponse pay(long id, long cents, LocalDate day) {
            return owner.as().body(Map.of("amountCents", cents, "paidOn", day.toString())).post(path("/" + id + "/payments")).then();
        }

        void orgTerms(Object days) {
            owner.as().body(Map.of("paymentTermsDays", days)).patch("/api/orgs/" + owner.orgId()).then().statusCode(200)
                    .body("paymentTermsDays", equalTo(days));
        }

        void clientTerms(Integer days) {
            Map<String, Object> body = new HashMap<>(Map.of("name", "Acme"));
            body.put("paymentTermsDays", days);
            owner.as().body(body).put("/api/orgs/" + owner.orgId() + "/clients/" + clientId).then().statusCode(200)
                    .body("paymentTermsDays", equalTo(days));
        }
    }

    private static Shop shop() {
        Account owner = Api.signup("Pia Paid");
        long clientId = Api.createClient(owner, "Acme");
        long projectId = owner.as().body(Map.of("name", "Shop", "code", "SHOP", "status", "ACTIVE", "clientId", clientId, "hourlyRate", 100))
                .post("/api/orgs/" + owner.orgId() + "/projects").then().statusCode(201).extract().<Number>path("id").longValue();
        for (int day = 0; day < 5; day++) {
            owner.as().body(Map.of("projectId", projectId, "date", WEEK.plusDays(day).toString(), "minutes", 60, "billable", true))
                    .post("/api/orgs/" + owner.orgId() + "/time-entries").then().statusCode(201);
        }
        Number sheet = owner.as().body(Map.of("weekStart", WEEK.toString())).post("/api/orgs/" + owner.orgId() + "/timesheets/submit")
                .then().statusCode(200).extract().path("timesheetId");
        owner.as().post("/api/orgs/" + owner.orgId() + "/timesheets/" + sheet + "/approve").then().statusCode(200);
        return new Shop(owner, clientId, projectId);
    }

    private static void inDays(int days) {
        TestClock.fix(Instant.now().plus(Duration.ofDays(days)));
    }

    private static List<Notification> toldTo(Account who) {
        return QuarkusTransaction.requiringNew().call(() -> Notification.<Notification>list("userId = ?1 and type = ?2 order by id",
                who.userId(), NotificationType.INVOICE_OVERDUE));
    }

    @Test
    void theDueDateIsFixedAtIssueFromTheTermsAndTheClientsWin() {
        Shop shop = shop();
        long without = shop.issued(0);
        shop.get(without).body("dueOn", nullValue()).body("state", equalTo("OPEN")).body("issuedOn", equalTo(TODAY.toString()));

        shop.orgTerms(30);
        long byOrganisation = shop.draft(1);
        shop.get(byOrganisation).body("dueOn", nullValue()).body("paymentTermsDays", equalTo(30)).body("state", nullValue());
        shop.issue(byOrganisation).statusCode(200).body("dueOn", equalTo(TODAY.plusDays(30).toString())).body("paymentTermsDays", nullValue());

        shop.clientTerms(0);
        long byClient = shop.issued(2);
        shop.get(byClient).body("dueOn", equalTo(TODAY.toString())).body("state", equalTo("OPEN"));

        // Terms that change later change no invoice.
        shop.clientTerms(null);
        shop.owner().as().body(Map.of("clearPaymentTerms", true)).patch("/api/orgs/" + shop.owner().orgId()).then().statusCode(200)
                .body("paymentTermsDays", nullValue());
        shop.get(byOrganisation).body("dueOn", equalTo(TODAY.plusDays(30).toString()));
        shop.get(byClient).body("dueOn", equalTo(TODAY.toString()));
        shop.get(without).body("dueOn", nullValue());

        for (int days : new int[] {-1, 366}) {
            shop.owner().as().body(Map.of("paymentTermsDays", days)).patch("/api/orgs/" + shop.owner().orgId()).then().statusCode(400);
            shop.owner().as().body(Map.of("name", "Acme", "paymentTermsDays", days))
                    .put("/api/orgs/" + shop.owner().orgId() + "/clients/" + shop.clientId()).then().statusCode(400);
        }
    }

    @Test
    void theDueDateCountsFromTheDayInTheOrganisationsZone() {
        Shop shop = shop();
        ZoneId auckland = ZoneId.of("Pacific/Auckland");
        shop.owner().as().body(Map.of("timezone", auckland.getId(), "paymentTermsDays", 1)).patch("/api/orgs/" + shop.owner().orgId())
                .then().statusCode(200);
        long id = shop.draft(0);
        // One in the afternoon in UTC is tomorrow in Auckland.
        TestClock.fix(TODAY.atTime(13, 0).toInstant(ZoneOffset.UTC));
        shop.issue(id).statusCode(200).body("issuedOn", equalTo(TODAY.plusDays(1).toString()))
                .body("dueOn", equalTo(TODAY.plusDays(2).toString()));
        // And money that arrives there today is not from the future.
        shop.pay(id, 100, TODAY.plusDays(1)).statusCode(201);
    }

    @Test
    void aDueDateTypedOnADraftWinsAndHasToHoldWhenItIsIssued() {
        Shop shop = shop();
        shop.orgTerms(30);
        long id = shop.draft(0);
        for (LocalDate wrong : List.of(TODAY.minusDays(1), TODAY.plusDays(366))) {
            shop.owner().as().body(Map.of("dueOn", wrong.toString())).patch(shop.path("/" + id)).then().statusCode(400)
                    .body("code", equalTo("invalid_due_date"));
        }
        shop.owner().as().body(Map.of("dueOn", TODAY.plusDays(3).toString())).patch(shop.path("/" + id)).then().statusCode(200)
                .body("dueOn", equalTo(TODAY.plusDays(3).toString())).body("paymentTermsDays", nullValue());
        // Another change of the draft keeps it.
        shop.owner().as().body(Map.of("notes", "Thanks")).patch(shop.path("/" + id)).then().statusCode(200)
                .body("dueOn", equalTo(TODAY.plusDays(3).toString()));

        inDays(4);
        shop.issue(id).statusCode(409).body("code", equalTo("due_date_passed"));
        shop.owner().as().body(Map.of("clearDueOn", true)).patch(shop.path("/" + id)).then().statusCode(200)
                .body("dueOn", nullValue()).body("paymentTermsDays", equalTo(30));
        shop.issue(id).statusCode(200).body("number", equalTo(1)).body("dueOn", equalTo(TODAY.plusDays(34).toString()));
        shop.owner().as().body(Map.of("dueOn", TODAY.plusDays(50).toString())).patch(shop.path("/" + id)).then().statusCode(409)
                .body("code", equalTo("not_draft"));
    }

    @Test
    void paymentsAddUpToTheTotalAndNeverPastIt() {
        Shop shop = shop();
        long id = shop.issued(0);
        shop.owner().as().body(Map.of("amountCents", 4_000, "paidOn", TODAY.minusDays(1).toString(), "note", "  First half ")).post(shop.path("/" + id + "/payments"))
                .then().statusCode(201).body("state", equalTo("PARTLY_PAID")).body("paidCents", equalTo(4_000))
                .body("openCents", equalTo(6_000)).body("payments", hasSize(1)).body("payments[0].note", equalTo("First half"))
                .body("payments[0].recordedByName", equalTo("Pia Paid")).body("totalCents", equalTo(10_000));

        shop.pay(id, 6_001, TODAY).statusCode(409).body("code", equalTo("more_than_open"));
        shop.pay(id, 0, TODAY).statusCode(400).body("code", equalTo("validation_failed"));
        shop.pay(id, -5, TODAY).statusCode(400);
        shop.owner().as().body(Map.of("paidOn", TODAY.toString())).post(shop.path("/" + id + "/payments")).then().statusCode(400);
        shop.pay(id, 100, TODAY.plusDays(1)).statusCode(400).body("code", equalTo("invalid_payment_day"));
        shop.pay(id, 100, TODAY.minusYears(1).minusDays(1)).statusCode(400).body("code", equalTo("invalid_payment_day"));

        // The rest, which arrived before the first one: listed by the day the money came.
        Number second = shop.pay(id, 6_000, TODAY.minusDays(2)).statusCode(201).body("state", equalTo("PAID")).body("openCents", equalTo(0))
                .body("payments.amountCents", contains(6_000, 4_000)).extract().path("payments[0].id");
        shop.pay(id, 1, TODAY).statusCode(409).body("code", equalTo("more_than_open"));

        shop.owner().as().delete(shop.path("/" + id + "/payments/" + second)).then().statusCode(200)
                .body("state", equalTo("PARTLY_PAID")).body("openCents", equalTo(6_000)).body("payments", hasSize(1));
        shop.owner().as().delete(shop.path("/" + id + "/payments/" + second)).then().statusCode(404);

        // The whole team reads the activity: it names the day and the invoice, and no amount.
        List<String> lines = QuarkusTransaction.requiringNew().call(() -> ActivityEntry.<ActivityEntry>list(
                "organisationId = ?1 and action like 'invoice.payment%' order by id", shop.owner().orgId()).stream().map(e -> e.summary).toList());
        assertThat(lines).containsExactly(
                "Added a payment of " + TODAY.minusDays(1) + " to invoice 1 to Acme",
                "Added a payment of " + TODAY.minusDays(2) + " to invoice 1 to Acme",
                "Removed the payment of " + TODAY.minusDays(2) + " from invoice 1 to Acme");
    }

    @Test
    void twoPaymentsAtTheSameMomentNeverPayTooMuch() throws Exception {
        Shop shop = shop();
        long id = shop.issued(0);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Integer> answers = new ArrayList<>();
        try {
            List<Future<Integer>> sent = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                sent.add(pool.submit(() -> {
                    start.await();
                    return shop.pay(id, 4_000, TODAY).extract().statusCode();
                }));
            }
            start.countDown();
            for (Future<Integer> f : sent) {
                answers.add(f.get());
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(answers).containsExactlyInAnyOrder(201, 201, 409, 409);
        shop.get(id).body("paidCents", equalTo(8_000)).body("openCents", equalTo(2_000));
    }

    @Test
    void onlyAnIssuedInvoiceThatStandsTakesAPayment() {
        Shop shop = shop();
        long draft = shop.draft(0);
        shop.pay(draft, 100, TODAY).statusCode(409).body("code", equalTo("not_issued"));

        long id = shop.issued(1);
        Number payment = shop.pay(id, 2_500, TODAY).statusCode(201).extract().path("payments[0].id");
        // The credit note mirrors the invoice, and both say what goes back to the client.
        Number note = shop.owner().as().post(shop.path("/" + id + "/credit")).then().statusCode(201)
                .body("totalCents", equalTo(-10_000)).body("toPayBackCents", equalTo(2_500)).body("state", nullValue())
                .body("openCents", equalTo(0)).body("dueOn", nullValue()).extract().path("id");
        shop.get(id).body("state", equalTo("CANCELLED")).body("openCents", equalTo(0)).body("toPayBackCents", equalTo(2_500))
                .body("paidCents", equalTo(2_500)).body("payments", hasSize(1));
        shop.pay(id, 100, TODAY).statusCode(409).body("code", equalTo("already_credited"));
        shop.pay(note.longValue(), 100, TODAY).statusCode(409).body("code", equalTo("not_issued"));

        // A payment that never was can still be taken off, and then nothing goes back.
        shop.owner().as().delete(shop.path("/" + id + "/payments/" + payment)).then().statusCode(200)
                .body("state", equalTo("CANCELLED")).body("toPayBackCents", equalTo(0));
        shop.get(note.longValue()).body("toPayBackCents", equalTo(0));
    }

    @Test
    void paymentsAndTermsAreForThoseWhoManage() {
        Shop shop = shop();
        shop.orgTerms(30);
        shop.clientTerms(10);
        long id = shop.issued(0);
        Number payment = shop.pay(id, 100, TODAY).statusCode(201).extract().path("payments[0].id");
        Account manager = Api.signup("Mia Manager");
        Account member = Api.signup("Max Member");
        Account viewer = Api.signup("Cy Client");
        Account stranger = Api.signup("Sue Stranger");
        Api.addMember(shop.owner(), manager, "MANAGER");
        Api.addMember(shop.owner(), member, "MEMBER");
        Api.addMember(shop.owner(), viewer, "CLIENT", shop.clientId());
        Map<String, Object> body = Map.of("amountCents", 100, "paidOn", TODAY.toString());
        String payments = shop.path("/" + id + "/payments");

        for (Account who : List.of(member, viewer)) {
            who.as().body(body).post(payments).then().statusCode(403);
            who.as().delete(payments + "/" + payment).then().statusCode(403);
            who.as().get("/api/orgs/" + shop.owner().orgId()).then().statusCode(200).body("paymentTermsDays", nullValue());
            who.as().get("/api/orgs/" + shop.owner().orgId() + "/clients").then().statusCode(200).body("[0].paymentTermsDays", nullValue());
            who.as().get("/api/orgs/" + shop.owner().orgId() + "/clients/" + shop.clientId()).then().statusCode(200)
                    .body("paymentTermsDays", nullValue());
        }
        stranger.as().body(body).post(payments).then().statusCode(404);
        stranger.as().delete(payments + "/" + payment).then().statusCode(404);
        // Nor through an organisation of their own.
        String own = "/api/orgs/" + stranger.orgId() + "/invoices/" + id + "/payments";
        stranger.as().body(body).post(own).then().statusCode(404);
        stranger.as().delete(own + "/" + payment).then().statusCode(404);
        // A payment is only found on its own invoice.
        shop.owner().as().delete(shop.path("/" + shop.issued(1) + "/payments/" + payment)).then().statusCode(404);

        manager.as().body(body).post(payments).then().statusCode(201).body("payments", hasSize(2));
        manager.as().get("/api/orgs/" + shop.owner().orgId() + "/clients").then().body("[0].paymentTermsDays", equalTo(10));
        shop.get(id).body("paidCents", equalTo(200));
    }

    @Test
    void theListHasTheStatesInAFixedNumberOfStatements() {
        Shop shop = shop();
        shop.orgTerms(5);
        long open = shop.issued(0);
        long before = listStatements(shop);
        long partly = shop.issued(1);
        long paid = shop.issued(2);
        long cancelled = shop.issued(3);
        long draft = shop.draft(4);
        shop.pay(partly, 3_000, TODAY).statusCode(201);
        shop.pay(partly, 1_000, TODAY).statusCode(201);
        shop.pay(paid, 10_000, TODAY).statusCode(201);
        shop.pay(cancelled, 500, TODAY).statusCode(201);
        shop.owner().as().post(shop.path("/" + cancelled + "/credit")).then().statusCode(201);

        String row = "find { it.id == %d }.";
        shop.owner().as().get(shop.path("")).then().statusCode(200)
                .body(row.formatted(open) + "state", equalTo("OPEN")).body(row.formatted(open) + "openCents", equalTo(10_000))
                .body(row.formatted(open) + "dueOn", equalTo(TODAY.plusDays(5).toString()))
                .body(row.formatted(partly) + "state", equalTo("PARTLY_PAID")).body(row.formatted(partly) + "openCents", equalTo(6_000))
                .body(row.formatted(partly) + "paidCents", equalTo(4_000))
                .body(row.formatted(paid) + "state", equalTo("PAID"))
                .body(row.formatted(cancelled) + "state", equalTo("CANCELLED")).body(row.formatted(cancelled) + "openCents", equalTo(0))
                .body(row.formatted(cancelled) + "toPayBackCents", equalTo(500))
                .body(row.formatted(draft) + "state", nullValue())
                .body("find { it.kind == 'CREDIT_NOTE' }.state", nullValue());
        // The session check, the membership, the invoices, the organisation for its date and the payments.
        assertThat(listStatements(shop)).isEqualTo(before).isLessThanOrEqualTo(5);

        inDays(6);
        shop.owner().as().get(shop.path("")).then().statusCode(200)
                .body(row.formatted(open) + "state", equalTo("OVERDUE")).body(row.formatted(partly) + "state", equalTo("OVERDUE"))
                .body(row.formatted(paid) + "state", equalTo("PAID")).body(row.formatted(cancelled) + "state", equalTo("CANCELLED"));
    }

    private long listStatements(Shop shop) {
        shop.owner().as().get(shop.path("")).then().statusCode(200);
        sessionFactory.getStatistics().clear();
        shop.owner().as().get(shop.path("")).then().statusCode(200);
        return sessionFactory.getStatistics().getPrepareStatementCount();
    }

    @Test
    void theCsvHasTheDueDate() {
        Shop shop = shop();
        shop.orgTerms(7);
        String[] lines = shop.owner().as().get(shop.path("/" + shop.issued(0) + "/lines.csv")).then().statusCode(200).extract().asString().split("\r\n");
        assertThat(lines[0]).endsWith(",currency,due,type,date");
        assertThat(lines[1]).endsWith(",EUR," + TODAY.plusDays(7) + ",time,");
    }

    @Test
    void anOverdueInvoiceIsToldOnceToThoseWhoManage() {
        Shop shop = shop();
        Account manager = Api.signup("Mia Manager");
        Account member = Api.signup("Max Member");
        Api.addMember(shop.owner(), manager, "MANAGER");
        Api.addMember(shop.owner(), member, "MEMBER");
        // Issued without a due date, as every invoice from before there were any: never overdue.
        shop.issued(4);
        shop.orgTerms(3);
        long late = shop.issued(0);
        shop.pay(late, 4_000, TODAY).statusCode(201);
        long paid = shop.issued(1);
        shop.pay(paid, 10_000, TODAY).statusCode(201);
        long cancelled = shop.issued(2);
        shop.owner().as().post(shop.path("/" + cancelled + "/credit")).then().statusCode(201);

        inDays(3);
        overdue.run();
        assertThat(toldTo(shop.owner())).as("on the due date itself").isEmpty();

        inDays(4);
        overdue.run();
        overdue.run();
        String message = "Invoice 2 to Acme was due on " + TODAY.plusDays(3) + " and is not fully paid";
        assertThat(toldTo(shop.owner())).singleElement().satisfies(n -> {
            assertThat(n.message).isEqualTo(message);
            assertThat(n.invoiceId).isEqualTo(late);
        });
        assertThat(toldTo(manager)).extracting(n -> n.message).containsExactly(message);
        assertThat(toldTo(member)).isEmpty();
        shop.owner().as().get("/api/notifications").then().statusCode(200).body("[0].type", equalTo("INVOICE_OVERDUE"))
                .body("[0].invoiceId", equalTo((int) late)).body("[0].actorName", nullValue());

        // Not again the next day, nor when it is paid and a payment is taken back.
        Number rest = shop.pay(late, 6_000, TODAY.plusDays(4)).statusCode(201).extract().path("payments[1].id");
        shop.owner().as().delete(shop.path("/" + late + "/payments/" + rest)).then().statusCode(200).body("state", equalTo("OVERDUE"));
        inDays(5);
        overdue.run();
        assertThat(toldTo(shop.owner())).hasSize(1);
    }

    @Test
    void anInvoiceThatStopsBeingPaidIsFoundByALaterPass() {
        Shop shop = shop();
        shop.orgTerms(0);
        long id = shop.issued(0);
        Number payment = shop.pay(id, 10_000, TODAY).statusCode(201).extract().path("payments[0].id");
        inDays(1);
        overdue.run();
        assertThat(toldTo(shop.owner())).isEmpty();
        shop.owner().as().delete(shop.path("/" + id + "/payments/" + payment)).then().statusCode(200);
        overdue.run();
        assertThat(toldTo(shop.owner())).as("today was looked at already").isEmpty();
        inDays(2);
        overdue.run();
        assertThat(toldTo(shop.owner())).hasSize(1);
    }

    @Test
    void theMailLeadsToTheInvoiceAndDoesNotGoToSomebodyWhoNoLongerManages() {
        Mailbox mailbox = new Mailbox(mockMailbox, outbox);
        Shop shop = shop();
        shop.orgTerms(0);
        Account former = Api.signup("Fay Former");
        Api.addMember(shop.owner(), former, "MANAGER");
        for (Account who : List.of(shop.owner(), former)) {
            who.as().body(Map.of("preferences", List.of(Map.of("type", "INVOICE_OVERDUE", "delivery", "EMAIL"))))
                    .put("/api/me/notification-preferences").then().statusCode(200);
        }
        long id = shop.issued(0);
        inDays(1);
        overdue.run();
        assertThat(toldTo(former)).hasSize(1);
        Number membership = shop.owner().as().get("/api/orgs/" + shop.owner().orgId() + "/members").then().extract()
                .path("find { it.userId == " + former.userId() + " }.id");
        shop.owner().as().body(Map.of("role", "MEMBER")).patch("/api/orgs/" + shop.owner().orgId() + "/members/" + membership)
                .then().statusCode(200);

        mailer.run();
        assertThat(notificationMails(mailbox, former)).isEmpty();
        assertThat(notificationMails(mailbox, shop.owner())).singleElement().satisfies(mail -> assertThat(mail.getText())
                .contains("An invoice is overdue.").contains("/invoices/" + id + "?org=" + shop.owner().orgId())
                .contains("Stop mails about overdue invoices").doesNotContain("Acme").doesNotContain("100.00"));
    }

    /** Without the mail that somebody was added to an organisation. */
    private static List<Mail> notificationMails(Mailbox mailbox, Account who) {
        return mailbox.to(who.email()).stream().filter(m -> m.getSubject().contains("notification")).toList();
    }
}
