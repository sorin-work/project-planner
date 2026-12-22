package com.projectplanner.report;

import com.projectplanner.support.Api;
import com.projectplanner.support.Api.Account;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;

@QuarkusTest
class PortfolioResourceTest {

    private static long project(Account owner, String name, String status, Map<String, Object> more) {
        Map<String, Object> body = new HashMap<>(Map.of("name", name, "code", name.toUpperCase(), "status", status));
        body.putAll(more);
        Number id = owner.as().body(body).post("/api/orgs/" + owner.orgId() + "/projects").then().statusCode(201).extract().path("id");
        return id.longValue();
    }

    private static String path(Account owner) {
        return "/api/orgs/" + owner.orgId() + "/portfolio";
    }

    private static String of(String name) {
        return "projects.find { it.name == '" + name + "' }.";
    }

    @Test
    void aProjectGoesFromItsFirstStartToItsLastDueDate() {
        Account owner = Api.signup("Pat");
        long late = project(owner, "Late", "ACTIVE", Map.of("startDate", "2026-03-04", "endDate", "2026-03-13"));
        Api.createTask(owner, late, Map.of("title", "Early bird", "startDate", "2026-03-02", "dueDate", "2026-03-03"));
        Api.createTask(owner, late, Map.of("title", "Build", "startDate", "2026-03-05", "dueDate", "2026-03-18"));
        Api.createTask(owner, late, Map.of("title", "Someday"));
        // The project starts before its first task, and has no end date to be late for.
        long open = project(owner, "Open", "PLANNED", Map.of("startDate", "2026-04-01"));
        Api.createTask(owner, open, Map.of("title", "Plan", "startDate", "2026-04-06", "dueDate", "2026-04-10"));
        // A task with only a due date is on that day.
        long due = project(owner, "Due", "ACTIVE", Map.of());
        Api.createTask(owner, due, Map.of("title", "Send it", "dueDate", "2026-05-08"));

        owner.as().get(path(owner)).then().statusCode(200)
                .body("projects.name", contains("Due", "Late", "Open"))
                .body(of("Late") + "start", equalTo("2026-03-02"))
                .body(of("Late") + "forecastEnd", equalTo("2026-03-18"))
                .body(of("Late") + "plannedEnd", equalTo("2026-03-13"))
                .body(of("Late") + "endVarianceDays", equalTo(3))
                .body(of("Open") + "start", equalTo("2026-04-01"))
                .body(of("Open") + "forecastEnd", equalTo("2026-04-10"))
                .body(of("Open") + "plannedEnd", nullValue())
                .body(of("Open") + "endVarianceDays", nullValue())
                .body(of("Due") + "start", equalTo("2026-05-08"))
                .body(of("Due") + "forecastEnd", equalTo("2026-05-08"));
    }

    @Test
    void projectsWithoutDatesAndFinishedOnesAreThere() {
        Account owner = Api.signup("Quin");
        String empty = path(owner);
        owner.as().get(empty).then().statusCode(200).body("projects", empty()).body("today", equalTo(LocalDate.now(ZoneOffset.UTC).toString()));

        long bare = project(owner, "Bare", "PLANNED", Map.of());
        Api.createTask(owner, bare, Map.of("title", "Think"));
        project(owner, "Finished", "DONE", Map.of("startDate", "2025-01-06", "endDate", "2025-02-28"));

        owner.as().get(path(owner)).then().statusCode(200)
                .body("projects", hasSize(2))
                .body(of("Bare") + "start", nullValue())
                .body(of("Bare") + "plannedEnd", nullValue())
                .body(of("Bare") + "forecastEnd", nullValue())
                .body(of("Bare") + "health", equalTo("NOT_STARTED"))
                .body(of("Bare") + "milestones", empty())
                .body(of("Finished") + "status", equalTo("DONE"))
                .body(of("Finished") + "health", equalTo("DONE"))
                .body(of("Finished") + "start", equalTo("2025-01-06"))
                .body(of("Finished") + "plannedEnd", equalTo("2025-02-28"));
    }

    @Test
    void milestonesComeByDateWithWhatIsDone() {
        Account owner = Api.signup("Ro");
        long id = project(owner, "Site", "ACTIVE", Map.of());
        Api.createTask(owner, id, Map.of("title", "Launch", "milestone", true, "dueDate", "2026-06-12"));
        long signOff = Api.createTask(owner, id, Map.of("title", "Sign-off", "milestone", true, "dueDate", "2026-05-15"));
        Api.createTask(owner, id, Map.of("title", "Party", "milestone", true));
        Api.createTask(owner, id, Map.of("title", "Not one", "dueDate", "2026-05-20", "estimateHours", 4));
        owner.as().body(Map.of("status", "DONE")).patch("/api/tasks/" + signOff).then().statusCode(200);

        owner.as().get(path(owner)).then().statusCode(200)
                .body(of("Site") + "milestones.title", contains("Sign-off", "Launch"))
                .body(of("Site") + "milestones.date", contains("2026-05-15", "2026-06-12"))
                .body(of("Site") + "milestones.done", contains(true, false));
    }

    @Test
    void theHealthAndTheProgressAreThoseOfTheProjectList() {
        Account owner = Api.signup("Sam");
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        long id = project(owner, "Behind", "ACTIVE", Map.of("budgetHours", 10));
        long done = Api.createTask(owner, id, Map.of("title", "Done", "estimateHours", 30, "dueDate", today.minusDays(20).toString()));
        Api.createTask(owner, id, Map.of("title", "Overdue", "estimateHours", 10, "dueDate", today.minusDays(9).toString()));
        owner.as().body(Map.of("status", "DONE")).patch("/api/tasks/" + done).then().statusCode(200);

        String health = owner.as().get("/api/orgs/" + owner.orgId() + "/projects").then().statusCode(200).extract().path("[0].health.status");
        assertThat(health).isEqualTo("AT_RISK");
        owner.as().get(path(owner)).then().statusCode(200)
                .body(of("Behind") + "health", equalTo(health))
                .body(of("Behind") + "progressPct", Api.num(75));
    }

    @Test
    void aClientViewerSeesTheirClientsProjectsWithoutTheLeadAndNobodySeesHoursOrMoney() {
        Account owner = Api.signup("Tia");
        Account member = Api.signup("Uma");
        Account viewer = Api.signup("Vic");
        long acme = Api.createClient(owner, "Acme");
        long other = Api.createClient(owner, "Other");
        Api.addMember(owner, member, "MEMBER");
        Api.addMember(owner, viewer, "CLIENT", acme);
        Map<String, Object> led = Map.of("clientId", acme, "leadId", member.userId(), "budgetHours", 100, "budgetAmount", 9000, "hourlyRate", 90);
        project(owner, "Theirs", "ACTIVE", led);
        project(owner, "Foreign", "ACTIVE", Map.of("clientId", other));
        project(owner, "Internal", "ACTIVE", Map.of());

        for (Account who : new Account[] {owner, member}) {
            who.as().get(path(owner)).then().statusCode(200).body("projects", hasSize(3))
                    .body(of("Theirs") + "leadId", equalTo((int) member.userId())).body(of("Theirs") + "leadName", equalTo("Uma"));
        }
        // Every field a client viewer gets, by name: a new one has to be decided on here.
        Map<String, Object> seen = viewer.as().get(path(owner)).then().statusCode(200).body("projects", hasSize(1)).extract().path("projects[0]");
        assertThat(seen.keySet()).containsExactlyInAnyOrder("id", "code", "name", "color", "status", "clientId", "clientName",
                "progressPct", "health", "milestones");
        Map<String, Object> full = owner.as().get(path(owner)).then().extract().path("projects.find { it.name == 'Theirs' }");
        assertThat(full.keySet()).as("no hours and no money for anybody").containsExactlyInAnyOrder("id", "code", "name", "color", "status",
                "clientId", "clientName", "leadId", "leadName", "progressPct", "health", "milestones");
    }

    @Test
    void anotherOrganisationIsNotFoundAndNobodyGetsInWithoutSigningIn() {
        Account owner = Api.signup("Wes");
        Account stranger = Api.signup("Xia");
        project(owner, "Secret", "ACTIVE", Map.of());
        stranger.as().get(path(owner)).then().statusCode(404).body("code", equalTo("not_found"));
        io.restassured.RestAssured.given().get(path(owner)).then().statusCode(401);
    }
}
