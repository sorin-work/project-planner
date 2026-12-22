package com.projectplanner.expense;

import com.projectplanner.support.Api;
import com.projectplanner.support.Api.Account;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;

@QuarkusTest
class ExpenseResourceTest {

    private static final LocalDate TODAY = LocalDate.now(ZoneOffset.UTC);
    /** Far enough back to be in the past in every time zone. */
    private static final LocalDate DAY = TODAY.minusDays(10);

    private record Team(Account owner, Account manager, Account member, Account other, Account viewer, long clientId) {
    }

    private static Team team() {
        Account owner = Api.signup("Olive Owner");
        Account manager = Api.signup("Mona Manager");
        Account member = Api.signup("Mats Member");
        Account other = Api.signup("Otto Other");
        Account viewer = Api.signup("Vera Viewer");
        long clientId = Api.createClient(owner, "Acme");
        Api.addMember(owner, manager, "MANAGER");
        Api.addMember(owner, member, "MEMBER");
        Api.addMember(owner, other, "MEMBER");
        Api.addMember(owner, viewer, "CLIENT", clientId);
        return new Team(owner, manager, member, other, viewer, clientId);
    }

    /** A project with only the budgets that are given. */
    private static long project(Account owner, String code, Long clientId, Integer budgetAmount, Integer rate, Long leadId) {
        Map<String, Object> body = body(code, "ACTIVE", clientId, budgetAmount, rate, leadId);
        return owner.as().body(body).post("/api/orgs/" + owner.orgId() + "/projects").then().statusCode(201)
                .extract().<Number>path("id").longValue();
    }

    private static Map<String, Object> body(String code, String status, Long clientId, Integer budgetAmount, Integer rate, Long leadId) {
        Map<String, Object> body = new HashMap<>(Map.of("name", "Project " + code, "code", code, "status", status));
        body.put("clientId", clientId);
        body.put("budgetAmount", budgetAmount);
        body.put("hourlyRate", rate);
        body.put("leadId", leadId);
        return body;
    }

    private static Map<String, Object> expense(LocalDate date, long cents, boolean billable, String description) {
        return new HashMap<>(Map.of("date", date.toString(), "category", "LICENCES", "description", description,
                "amountCents", cents, "billable", billable));
    }

    private static long add(Account who, long projectId, LocalDate date, long cents, boolean billable, String description) {
        return who.as().body(expense(date, cents, billable, description)).post(path(projectId)).then().statusCode(201)
                .extract().<Number>path("id").longValue();
    }

    private static String path(long projectId) {
        return "/api/projects/" + projectId + "/expenses";
    }

    private static List<String> alerts(Account who, String type) {
        return who.as().get("/api/notifications?limit=200").then().statusCode(200).extract().jsonPath()
                .getList("findAll { it.type == '" + type + "' }.message");
    }

    private static <T> List<T> together(Callable<T> one, Callable<T> two) {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<T> first = pool.submit(one);
            Future<T> second = pool.submit(two);
            return List.of(first.get(), second.get());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void membersSeeTheirOwnManagersAllAndClientsAndStrangersNothing() {
        Team t = team();
        long projectId = Api.createProject(t.owner(), "SEE", t.clientId());
        long mine = add(t.member(), projectId, DAY, 1_250, true, "Fonts");
        long theirs = add(t.other(), projectId, DAY.plusDays(1), 99_900, true, "A flight");
        long forMember = t.manager().as().body(with(expense(DAY.plusDays(2), 700, false, "Lunch"), "userId", t.member().userId()))
                .post(path(projectId)).then().statusCode(201)
                .body("userId", equalTo((int) t.member().userId())).body("userName", equalTo("Mats Member"))
                .extract().<Number>path("id").longValue();

        t.member().as().get(path(projectId)).then().statusCode(200)
                .body("id", contains((int) forMember, (int) mine)).body("userId", everyItem(equalTo((int) t.member().userId())))
                .body("[1].amountCents", equalTo(1250)).body("[1].billable", equalTo(true)).body("[1].invoiced", equalTo(false))
                .body("[1].date", equalTo(DAY.toString())).body("[1].category", equalTo("LICENCES"));
        t.manager().as().get(path(projectId)).then().statusCode(200).body("id", contains((int) forMember, (int) theirs, (int) mine));

        // An expense of somebody else is not there for a member, whatever they try with it.
        Map<String, Object> change = expense(DAY, 1, true, "Changed");
        t.member().as().body(change).put(path(projectId) + "/" + theirs).then().statusCode(404);
        t.member().as().delete(path(projectId) + "/" + theirs).then().statusCode(404);
        t.member().as().body(with(change, "userId", t.other().userId())).post(path(projectId)).then().statusCode(403);
        // Nor is one on another project.
        long elsewhere = Api.createProject(t.owner(), "ELSE");
        t.owner().as().delete(path(elsewhere) + "/" + theirs).then().statusCode(404);

        // The client viewer sees the project and none of its expenses, a stranger not even the project.
        Account stranger = Api.signup("Sid Stranger");
        for (var refused : Map.of(t.viewer(), 403, stranger, 404).entrySet()) {
            Account who = refused.getKey();
            int status = refused.getValue();
            who.as().get(path(projectId)).then().statusCode(status);
            who.as().body(change).post(path(projectId)).then().statusCode(status);
            who.as().body(change).put(path(projectId) + "/" + mine).then().statusCode(status);
            who.as().delete(path(projectId) + "/" + mine).then().statusCode(status);
            who.as().queryParam("from", DAY.toString()).queryParam("to", TODAY.toString())
                    .get("/api/orgs/" + t.owner().orgId() + "/expenses.csv").then().statusCode(status);
        }
        t.viewer().as().get(path(elsewhere)).then().statusCode(404);

        // Nobody can be given one who is not on the team.
        for (Account nobody : List.of(stranger, t.viewer())) {
            t.manager().as().body(with(change, "userId", nobody.userId())).post(path(projectId)).then().statusCode(400)
                    .body("code", equalTo("unknown_member"));
        }

        // A manager changes and deletes anybody's, and whose it is stays.
        t.manager().as().body(with(expense(DAY, 4_200, false, "Fonts, two"), "userId", t.manager().userId()))
                .put(path(projectId) + "/" + mine).then().statusCode(200)
                .body("userId", equalTo((int) t.member().userId())).body("amountCents", equalTo(4200)).body("billable", equalTo(false));
        t.manager().as().delete(path(projectId) + "/" + theirs).then().statusCode(204);
        t.member().as().delete(path(projectId) + "/" + mine).then().statusCode(204);
        t.owner().as().get(path(projectId)).then().body("id", contains((int) forMember));

        // The team reads in the activity that something was added, and neither what nor how much. The client reads nothing.
        List<String> feed = t.other().as().get("/api/orgs/" + t.owner().orgId() + "/activity").then().statusCode(200)
                .extract().jsonPath().getList("findAll { it.action.startsWith('expense.') }.summary");
        assertThat(feed).containsExactly("Deleted an expense on Project SEE", "Deleted an expense of Otto Other on Project SEE",
                "Changed an expense of Mats Member on Project SEE", "Added an expense of Mats Member on Project SEE",
                "Added an expense on Project SEE", "Added an expense on Project SEE");
        t.viewer().as().get("/api/projects/" + projectId + "/activity").then().statusCode(200)
                .body("findAll { it.action.startsWith('expense.') }", hasSize(0));
    }

    private static Map<String, Object> with(Map<String, Object> body, String key, Object value) {
        Map<String, Object> copy = new HashMap<>(body);
        copy.put(key, value);
        return copy;
    }

    @Test
    void anAmountIsMoreThanZeroTheDayIsAtMostAWeekAheadAndAFinishedProjectTakesNone() {
        Account owner = Api.signup("Vic Valid");
        long projectId = Api.createProject(owner, "VALID");
        for (long cents : new long[] {0, -1, 100_000_001}) {
            owner.as().body(expense(DAY, cents, true, "Fonts")).post(path(projectId)).then().statusCode(400)
                    .body("errors[0].field", equalTo("amountCents"));
        }
        add(owner, projectId, DAY, 1, true, "A cent");
        add(owner, projectId, DAY, 100_000_000, true, "A million");
        owner.as().body(expense(DAY, 100, true, "  ")).post(path(projectId)).then().statusCode(400);
        owner.as().body(with(expense(DAY, 100, true, "Fonts"), "category", "YACHTS")).post(path(projectId)).then().statusCode(400);

        LocalDate today = LocalDate.now(java.time.ZoneId.of(owner.as().get("/api/orgs/" + owner.orgId()).then().extract().path("timezone")));
        long ahead = add(owner, projectId, today.plusDays(7), 100, true, "Hotel next week");
        owner.as().body(expense(today.plusDays(9), 100, true, "Next year?")).post(path(projectId)).then().statusCode(400)
                .body("code", equalTo("date_in_future"));
        owner.as().body(expense(today.plusDays(9), 100, true, "Next year?")).put(path(projectId) + "/" + ahead).then().statusCode(400)
                .body("code", equalTo("date_in_future"));

        // Without the flag, client work is billable and internal work is not, and a change keeps what it was.
        Map<String, Object> plain = expense(DAY, 100, true, "Fonts");
        plain.remove("billable");
        long internal = owner.as().body(plain).post(path(projectId)).then().statusCode(201).body("billable", equalTo(false))
                .extract().<Number>path("id").longValue();
        owner.as().body(with(plain, "billable", true)).put(path(projectId) + "/" + internal).then().body("billable", equalTo(true));
        owner.as().body(plain).put(path(projectId) + "/" + internal).then().body("billable", equalTo(true));
        long forClient = Api.createProject(owner, "VALID-C", Api.createClient(owner, "Client"));
        owner.as().body(plain).post(path(forClient)).then().statusCode(201).body("billable", equalTo(true));

        owner.as().body(body("VALID", "DONE", null, null, null, null)).put("/api/projects/" + projectId).then().statusCode(200);
        owner.as().body(plain).post(path(projectId)).then().statusCode(400).body("code", equalTo("project_done"));
        owner.as().body(plain).put(path(projectId) + "/" + ahead).then().statusCode(400).body("code", equalTo("project_done"));
        owner.as().delete(path(projectId) + "/" + ahead).then().statusCode(204);
    }

    @Test
    void billableExpensesAreInTheBurnOfTheOverviewTheListAndTheDashboardAndNotInTheTimeReport() {
        Team t = team();
        String org = "/api/orgs/" + t.owner().orgId();
        long projectId = project(t.owner(), "BURN", t.clientId(), 1_000, 100, null);
        t.member().as().body(Map.of("projectId", projectId, "date", DAY.toString(), "minutes", 60)).post(org + "/time-entries")
                .then().statusCode(201);
        add(t.member(), projectId, DAY, 10_050, true, "Fonts");
        add(t.other(), projectId, DAY, 20_000, true, "Photos");
        add(t.other(), projectId, DAY, 50_000, false, "A chair");

        t.manager().as().get("/api/projects/" + projectId + "/health").then().statusCode(200)
                .body("budget.spentAmount", Api.num(400.5)).body("budget.expenseAmount", Api.num(300.5))
                .body("budget.remainingAmount", Api.num(599.5)).body("budget.amountBurnPct", Api.num(40.1))
                .body("budget.loggedHours", Api.num(1));
        t.manager().as().get(org + "/projects").then().statusCode(200).body("[0].health.amountBurnPct", Api.num(40.1));
        t.manager().as().get(org + "/dashboard").then().statusCode(200).body("activeProjects[0].health.amountBurnPct", Api.num(40.1));
        for (Account who : List.of(t.member(), t.viewer())) {
            who.as().get("/api/projects/" + projectId + "/health").then().statusCode(200)
                    .body("budget.spentAmount", nullValue()).body("budget.expenseAmount", nullValue()).body("budget.amountBurnPct", nullValue());
            who.as().get(org + "/projects").then().statusCode(200).body("[0].health.amountBurnPct", nullValue());
        }
        t.owner().as().queryParam("from", DAY.toString()).queryParam("to", TODAY.toString()).get(org + "/reports/time").then()
                .statusCode(200).body("total.minutes", equalTo(60)).body("total.billableAmount", Api.num(100));
    }

    /**
     * With a money budget and no hours budget the status goes by the money. If expenses moved it for
     * everybody, a member could add one and find the amount at which it turns, and so what others spent.
     */
    @Test
    void theStatusAMemberSeesDoesNotTurnWithExpenses() {
        Team t = team();
        String org = "/api/orgs/" + t.owner().orgId();
        // Led by a member, who hears when the project goes off track.
        long projectId = project(t.owner(), "HINT", t.clientId(), 1_000, 100, t.member().userId());
        String before = status(t.member(), projectId);
        assertThat(status(t.manager(), projectId)).isEqualTo(before).isNotEqualTo("OFF_TRACK");

        add(t.other(), projectId, DAY, 150_000, true, "A flight");
        assertThat(status(t.manager(), projectId)).isEqualTo("OFF_TRACK");
        assertThat(status(t.member(), projectId)).isEqualTo(before);
        assertThat(status(t.viewer(), projectId)).isEqualTo(before);
        t.member().as().get(org + "/projects").then().body("[0].health.status", equalTo(before));
        t.member().as().get(org + "/dashboard").then().body("activeProjects[0].health.status", equalTo(before));
        t.owner().as().get(org + "/projects").then().body("[0].health.status", equalTo("OFF_TRACK"));

        // Time logged afterwards makes the schedule alerts look: the lead still hears nothing, the owner heard of the money.
        t.member().as().body(Map.of("projectId", projectId, "date", DAY.toString(), "minutes", 15)).post(org + "/time-entries")
                .then().statusCode(201);
        assertThat(alerts(t.member(), "SCHEDULE_ALERT")).isEmpty();
        assertThat(alerts(t.member(), "BUDGET_ALERT")).isEmpty();
        assertThat(alerts(t.owner(), "BUDGET_ALERT")).containsExactly("Project HINT has used 150% of its money budget: 1500.00 of 1000.00 EUR");
    }

    private static String status(Account who, long projectId) {
        return who.as().get("/api/projects/" + projectId + "/health").then().statusCode(200).extract().path("status");
    }

    @Test
    void addingChangingAndDeletingMakesTheBudgetAlertsLookAgain() {
        Team t = team();
        long projectId = project(t.owner(), "ALERT", t.clientId(), 1_000, null, null);
        long id = add(t.member(), projectId, DAY, 79_000, true, "Photos");
        assertThat(alerts(t.owner(), "BUDGET_ALERT")).isEmpty();
        t.member().as().body(expense(DAY, 80_000, true, "Photos")).put(path(projectId) + "/" + id).then().statusCode(200);
        String at80 = "Project ALERT has used 80% of its money budget: 800.00 of 1000.00 EUR";
        assertThat(alerts(t.owner(), "BUDGET_ALERT")).containsExactly(at80);
        assertThat(alerts(t.member(), "BUDGET_ALERT")).isEmpty();

        // Deleted, the burn is back at nothing, so crossing the line again is news again. Not billable is as good as deleted.
        t.member().as().delete(path(projectId) + "/" + id).then().statusCode(204);
        long again = add(t.member(), projectId, DAY, 80_000, true, "Photos");
        assertThat(alerts(t.owner(), "BUDGET_ALERT")).containsExactly(at80, at80);
        t.member().as().body(expense(DAY, 80_000, false, "Photos")).put(path(projectId) + "/" + again).then().statusCode(200);

        // Two at the same moment, neither enough alone: exactly one alert for the line they cross together.
        together(() -> add(t.member(), projectId, DAY, 45_000, true, "One"), () -> add(t.other(), projectId, DAY, 45_000, true, "Two"));
        assertThat(alerts(t.owner(), "BUDGET_ALERT")).hasSize(3)
                .contains("Project ALERT has used 90% of its money budget: 900.00 of 1000.00 EUR");
    }

    @Test
    void aDraftTakesTheBillableExpensesOfThePeriodAndLocksThem() {
        Team t = team();
        Account owner = t.owner();
        String invoices = "/api/orgs/" + owner.orgId() + "/invoices";
        long hourly = project(owner, "HOUR", t.clientId(), null, 100, null);
        // A fixed price: its hours are not invoiced, its expenses are.
        long fixed = project(owner, "FIXED", t.clientId(), 5_000, null, null);
        long later = add(t.member(), hourly, DAY.plusDays(1), 2_000, true, "Photos");
        long earlier = add(t.other(), hourly, DAY, 1_999, true, "=1+1");
        long onFixed = add(t.member(), fixed, DAY, 30_000, true, "A flight");
        add(t.member(), hourly, DAY, 400, false, "Lunch");
        add(t.member(), hourly, DAY.minusDays(1), 500, true, "The day before");
        add(t.member(), hourly, DAY.plusDays(2), 600, true, "The day after");
        // An expense of another client's project is not theirs.
        add(t.member(), Api.createProject(owner, "ELSE", Api.createClient(owner, "Globex")), DAY, 700, true, "Globex");

        Map<String, Object> request = Map.of("clientId", t.clientId(), "from", DAY.toString(), "to", DAY.plusDays(1).toString(),
                "taxRatePercent", 10, "groupBy", "PERSON");
        var draft = owner.as().body(request).post(invoices).then().statusCode(201)
                .body("lines.description", contains("A flight", "=1+1", "Photos"))
                .body("lines.kind", everyItem(equalTo("EXPENSE")))
                .body("lines.date", contains(DAY.toString(), DAY.toString(), DAY.plusDays(1).toString()))
                .body("lines.amountCents", contains(30_000, 1_999, 2_000))
                .body("lines[0].projectId", equalTo((int) fixed))
                .body("lines[0].minutes", nullValue()).body("lines[0].rateCents", nullValue()).body("lines[0].personName", nullValue())
                .body("subtotalCents", equalTo(33_999)).body("taxCents", equalTo(3_400)).body("totalCents", equalTo(37_399))
                .body("leftOut[0].projectId", equalTo((int) fixed)).body("leftOut[0].reason", containsString("its hours"))
                .extract();
        long id = draft.<Number>path("id").longValue();
        String invoice = invoices + "/" + id;

        String csv = owner.as().get(invoice + "/lines.csv").then().statusCode(200).extract().asString();
        assertThat(csv.split("\r\n")[0]).endsWith("hours,rate,amount,currency,due,type,date");
        assertThat(csv.split("\r\n")[2]).endsWith("'=1+1,,,19.99,EUR,,expense," + DAY);

        // On a draft an expense is locked, for everybody, and its projects stay.
        Map<String, Object> change = expense(DAY, 1, true, "Changed");
        for (Account who : List.of(t.member(), owner)) {
            who.as().body(change).put(path(hourly) + "/" + later).then().statusCode(409).body("code", equalTo("invoiced"));
            who.as().delete(path(hourly) + "/" + later).then().statusCode(409).body("code", equalTo("invoiced"));
        }
        t.member().as().get(path(hourly)).then().body("find { it.id == " + later + " }.invoiced", equalTo(true));
        owner.as().delete("/api/projects/" + fixed).then().statusCode(409).body("code", equalTo("invoiced"));
        owner.as().body(request).post(invoices).then().statusCode(409).body("code", equalTo("nothing_to_invoice"));
        // It is still spent.
        owner.as().get("/api/projects/" + fixed + "/health").then().body("budget.spentAmount", Api.num(300));

        // A line taken off frees its expense, and only that one.
        Number line = draft.path("lines.find { it.description == 'Photos' }.id");
        owner.as().delete(invoice + "/lines/" + line).then().statusCode(200).body("subtotalCents", equalTo(31_999));
        t.member().as().body(expense(DAY.plusDays(1), 2_100, true, "Photos")).put(path(hourly) + "/" + later).then().statusCode(200);
        t.other().as().delete(path(hourly) + "/" + earlier).then().statusCode(409);

        // A draft that is deleted frees all of them.
        owner.as().delete(invoice).then().statusCode(204);
        long issued = owner.as().body(request).post(invoices).then().statusCode(201).body("subtotalCents", equalTo(34_099))
                .extract().<Number>path("id").longValue();
        owner.as().post(invoices + "/" + issued + "/issue").then().statusCode(200);
        t.member().as().delete(path(fixed) + "/" + onFixed).then().statusCode(409).body("code", equalTo("invoiced"));

        // So does a credit note, whose lines are the same with the amounts negated.
        owner.as().post(invoices + "/" + issued + "/credit").then().statusCode(201)
                .body("lines.kind", everyItem(equalTo("EXPENSE"))).body("lines.amountCents", contains(-30_000, -1_999, -2_100))
                .body("lines[0].date", equalTo(DAY.toString())).body("totalCents", equalTo(-37_509));
        t.member().as().delete(path(hourly) + "/" + later).then().statusCode(204);
        owner.as().body(request).post(invoices).then().statusCode(201).body("subtotalCents", equalTo(31_999));
        // The issued papers keep what they said, though one of their expenses has gone.
        owner.as().get(invoices + "/" + issued).then().body("lines", hasSize(3)).body("subtotalCents", equalTo(34_099));
        // The project was on an invoice, credited or not.
        owner.as().delete("/api/projects/" + fixed).then().statusCode(409);
    }

    @Test
    void twoDraftsAtTheSameMomentNeverShareAnExpense() {
        Account owner = Api.signup("Dora Draft");
        long clientId = Api.createClient(owner, "Acme");
        long projectId = project(owner, "TWICE", clientId, null, 100, null);
        add(owner, projectId, DAY, 5_000, true, "Photos");
        Map<String, Object> request = Map.of("clientId", clientId, "from", DAY.toString(), "to", DAY.toString());
        Callable<Integer> draft = () -> owner.as().body(request).post("/api/orgs/" + owner.orgId() + "/invoices").statusCode();
        assertThat(together(draft, draft)).containsExactlyInAnyOrder(201, 409);
    }

    @Test
    void anExpenseThatIsChangedWhileItIsInvoicedIsOnTheInvoiceAsItWasOrAsItIs() {
        Account owner = Api.signup("Rae Race");
        long clientId = Api.createClient(owner, "Acme");
        long projectId = project(owner, "RACE", clientId, 1_000, 100, null);
        for (int i = 0; i < 5; i++) {
            LocalDate day = DAY.plusDays(i);
            long id = add(owner, projectId, day, 1_000, true, "Photos");
            Map<String, Object> request = Map.of("clientId", clientId, "from", day.toString(), "to", day.toString());
            List<Integer> answers = together(
                    () -> owner.as().body(expense(day, 2_000, true, "Photos")).put(path(projectId) + "/" + id).statusCode(),
                    () -> owner.as().body(request).post("/api/orgs/" + owner.orgId() + "/invoices").then().statusCode(201)
                            .extract().<Integer>path("subtotalCents"));
            // Changed first, and the draft has the new amount; or refused, and it has the old one.
            assertThat(answers).isIn(List.of(200, 2_000), List.of(409, 1_000));
        }
    }

    @Test
    void theCsvIsForManagersAndForARangeAndACopyOfAProjectHasNoExpenses() {
        Team t = team();
        String csv = "/api/orgs/" + t.owner().orgId() + "/expenses.csv";
        long projectId = Api.createProject(t.owner(), "CSV", t.clientId());
        long internal = Api.createProject(t.owner(), "CSV-INT");
        add(t.member(), projectId, DAY, 1_999, true, "=HYPERLINK(\"http://evil\")");
        add(t.other(), internal, DAY.plusDays(1), 500, false, "Lunch, for three");
        add(t.other(), projectId, DAY.plusDays(2), 600, true, "Out of the range");

        String[] rows = t.manager().as().queryParam("from", DAY.toString()).queryParam("to", DAY.plusDays(1).toString()).get(csv)
                .then().statusCode(200).header("Content-Disposition", containsString("expenses-" + DAY + "-to-" + DAY.plusDays(1) + ".csv"))
                .extract().asString().split("\r\n");
        assertThat(rows).containsExactly(
                "date,member,email,client,project_code,project,category,description,amount,currency,billable,invoiced",
                DAY + ",Mats Member," + t.member().email() + ",Acme,CSV,Project CSV,licences,\"'=HYPERLINK(\"\"http://evil\"\")\",19.99,EUR,yes,no",
                DAY.plusDays(1) + ",Otto Other," + t.other().email() + ",,CSV-INT,Project CSV-INT,licences,\"Lunch, for three\",5.00,EUR,no,no");
        assertThat(t.manager().as().queryParam("from", DAY.toString()).queryParam("to", TODAY.toString()).queryParam("projectId", internal)
                .get(csv).then().statusCode(200).extract().asString().split("\r\n")).hasSize(2);

        t.member().as().queryParam("from", DAY.toString()).queryParam("to", TODAY.toString()).get(csv).then().statusCode(403);
        t.owner().as().queryParam("from", DAY.toString()).get(csv).then().statusCode(400).body("code", equalTo("invalid_range"));
        t.owner().as().queryParam("from", DAY.toString()).queryParam("to", DAY.minusDays(1).toString()).get(csv).then().statusCode(400);
        long foreign = Api.createProject(t.member(), "FOREIGN");
        t.owner().as().queryParam("from", DAY.toString()).queryParam("to", TODAY.toString()).queryParam("projectId", foreign).get(csv)
                .then().statusCode(404);

        long copy = t.owner().as().body(Map.of("name", "Copy", "code", "CSV-2", "startDate", TODAY.toString()))
                .post("/api/projects/" + projectId + "/duplicate").then().statusCode(201).extract().<Number>path("id").longValue();
        t.owner().as().get(path(copy)).then().statusCode(200).body("$", hasSize(0));
        // Nothing of it is on an invoice, so the project can go and takes its expenses along.
        t.owner().as().delete("/api/projects/" + projectId).then().statusCode(204);
        t.owner().as().queryParam("from", DAY.toString()).queryParam("to", TODAY.toString()).get(csv).then()
                .body(containsString("CSV-INT"));
        t.owner().as().get(path(internal)).then().body("description", containsInAnyOrder("Lunch, for three"));
    }
}
