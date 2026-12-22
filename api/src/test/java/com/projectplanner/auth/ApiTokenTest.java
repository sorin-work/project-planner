package com.projectplanner.auth;

import com.projectplanner.mail.LinkToken;
import com.projectplanner.support.Api;
import com.projectplanner.support.Api.Account;
import com.projectplanner.support.TestClock;
import io.quarkus.arc.Arc;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import io.restassured.response.ExtractableResponse;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.ws.rs.HttpMethod;
import jakarta.ws.rs.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;

@QuarkusTest
class ApiTokenTest {

    @AfterEach
    void resetClock() {
        TestClock.reset();
    }

    private record Token(long id, String value) {
        RequestSpecification as() {
            return given().header("Authorization", "Bearer " + value).contentType(ContentType.JSON);
        }
    }

    private static Token create(Account who, boolean readOnly) {
        return create(who, readOnly, 30);
    }

    private static Token create(Account who, boolean readOnly, int days) {
        ExtractableResponse<Response> created = who.as()
                .body(Map.of("name", "Calendar script", "readOnly", readOnly, "expiresInDays", days))
                .post("/api/me/tokens").then().statusCode(201).extract();
        return new Token(((Number) created.path("details.id")).longValue(), created.path("token"));
    }

    private static ApiToken row(long id) {
        return QuarkusTransaction.requiringNew().call(() -> ApiToken.findById(id));
    }

    @Test
    void aTokenActsAsThePersonAndIsShownOnce() {
        Account ada = Api.signup("Ada Token");
        ExtractableResponse<Response> created = ada.as()
                .body(Map.of("name", "  Calendar script ", "readOnly", false, "expiresInDays", 90))
                .post("/api/me/tokens").then().statusCode(201)
                .body("details.name", equalTo("Calendar script"))
                .body("details.readOnly", equalTo(false))
                .body("details.lastUsedAt", equalTo(null)).extract();
        String value = created.path("token");
        assertThat(value).matches("pp_[A-Za-z0-9_-]{43}");
        assertThat(created.<String>path("details.lastFour")).isEqualTo(value.substring(value.length() - 4));
        Instant createdAt = Instant.parse(created.path("details.createdAt"));
        assertThat(Instant.parse(created.path("details.expiresAt"))).isEqualTo(createdAt.plus(90, ChronoUnit.DAYS));

        ada.as().get("/api/me/tokens").then().statusCode(200).body("$", hasSize(1))
                .body("[0].name", equalTo("Calendar script")).body(not(containsString(value)));
        ApiToken row = row(((Number) created.path("details.id")).longValue());
        assertThat(row.tokenHash).isEqualTo(LinkToken.hash(value)).doesNotContain(value);

        Token token = new Token(row.id, value);
        token.as().get("/api/me").then().statusCode(200).body("user.email", equalTo(ada.email()));
        long projectId = ((Number) token.as().body(Map.of("name", "By script", "code", "SCRIPT", "status", "ACTIVE"))
                .post("/api/orgs/" + ada.orgId() + "/projects").then().statusCode(201).extract().path("id")).longValue();
        ada.as().get("/api/projects/" + projectId + "/activity").then().statusCode(200)
                .body("[0].actorId", equalTo((int) ada.userId()));
        // The scheme is not case sensitive, for a login token neither.
        given().header("Authorization", "bearer " + value).get("/api/me").then().statusCode(200);
    }

    @Test
    void aTokenSeesWhatThePersonSees() {
        Account owner = Api.signup("Owen Token");
        Account viewer = Api.signup("Vera Token");
        Account stranger = Api.signup("Sten Token");
        long mine = Api.createClient(owner, "Theirs");
        Api.addMember(owner, viewer, "CLIENT", mine);
        long visible = Api.createProject(owner, "SEEN", mine);
        long hidden = Api.createProject(owner, "HIDDEN");
        Token token = create(viewer, false);

        token.as().get("/api/projects/" + visible).then().statusCode(200);
        token.as().get("/api/projects/" + hidden).then().statusCode(404);
        token.as().body(Map.of("title", "No")).post("/api/projects/" + visible + "/tasks").then().statusCode(403)
                .body("code", equalTo("forbidden"));
        create(stranger, false).as().get("/api/orgs/" + owner.orgId()).then().statusCode(404);

        // Removed from the organisation: the token still signs in and finds nothing there.
        long memberId = QuarkusTransaction.requiringNew().call(() -> com.projectplanner.org.Membership
                .find(owner.orgId(), viewer.userId()).orElseThrow().id);
        owner.as().delete("/api/orgs/" + owner.orgId() + "/members/" + memberId).then().statusCode(204);
        token.as().get("/api/projects/" + visible).then().statusCode(404);
        token.as().get("/api/orgs/" + owner.orgId()).then().statusCode(404);
        token.as().get("/api/me").then().statusCode(200);
    }

    @Test
    void aReadOnlyTokenIsRefusedOnEverythingButReads() {
        Account rob = Api.signup("Rob Token");
        long projectId = Api.createProject(rob, "READ");
        Token token = create(rob, true);
        String org = "/api/orgs/" + rob.orgId();

        token.as().get(org + "/projects").then().statusCode(200).body("$", hasSize(1));
        token.as().head(org + "/projects").then().statusCode(200);

        List<Response> writes = List.of(
                token.as().body(Map.of("title", "No")).post("/api/projects/" + projectId + "/tasks"),
                token.as().body(Map.of("name", "No")).patch(org),
                token.as().body(Map.of("name", "No")).patch("/api/me"),
                token.as().body(Map.of("preferences", List.of())).put("/api/me/notification-preferences"),
                token.as().delete("/api/projects/" + projectId),
                token.as().body("not json").post(org + "/time-entries"),
                // These change nothing, and are refused by their method like the rest.
                token.as().body(Map.of("picks", List.of())).post(org + "/search/recent"),
                token.as().post("/api/attachments/1/link"));
        for (Response write : writes) {
            write.then().statusCode(403).contentType(ContentType.JSON)
                    .body("status", equalTo(403)).body("code", equalTo("read_only_token"));
        }
        rob.as().get("/api/projects/" + projectId).then().statusCode(200);
        rob.as().get("/api/me").then().body("user.name", equalTo("Rob Token"));
        // The same calls get through with a token that may write.
        create(rob, false).as().body(Map.of("picks", List.of())).post(org + "/search/recent").then().statusCode(200);
    }

    @Test
    void noTokenReachesTheAccountItself() {
        Account sue = Api.signup("Sue Token");
        for (boolean readOnly : new boolean[] {true, false}) {
            Token token = create(sue, readOnly);
            List<Response> refused = List.of(
                    token.as().body(Map.of("currentPassword", "correct-horse", "newPassword", "taken-over-1")).post("/api/me/password"),
                    token.as().get("/api/me/tokens"),
                    token.as().body(Map.of("name", "Another", "readOnly", false, "expiresInDays", 365)).post("/api/me/tokens"),
                    token.as().delete("/api/me/tokens/" + token.id()));
            for (Response response : refused) {
                response.then().statusCode(403).body("code", equalTo("token_not_allowed"));
            }
        }
        sue.as().get("/api/me/tokens").then().statusCode(200).body("$", hasSize(2));
    }

    /**
     * Whatever is under /api/me is about the account, so a new endpoint there is out of reach of
     * a token unless it is put on this list on purpose. One about signing in gets {@link SignInOnly}.
     */
    @Test
    void whatIsAboutTheAccountIsForASignInUnlessListedHere() {
        Set<String> open = new TreeSet<>();
        Arc.container().beanManager().getBeans(Object.class, Any.Literal.INSTANCE).stream()
                .map(Bean::getBeanClass)
                .filter(type -> type.isAnnotationPresent(Path.class))
                .forEach(type -> {
                    for (Method method : type.getDeclaredMethods()) {
                        boolean answers = Arrays.stream(method.getAnnotations())
                                .anyMatch(a -> a.annotationType().isAnnotationPresent(HttpMethod.class));
                        Path path = method.getAnnotation(Path.class);
                        String full = type.getAnnotation(Path.class).value() + (path == null ? "" : "/" + path.value());
                        if (answers && full.replaceAll("/+", "/").matches("/?api/me(/.*)?")
                                && !method.isAnnotationPresent(SignInOnly.class) && !type.isAnnotationPresent(SignInOnly.class)) {
                            open.add(type.getSimpleName() + "." + method.getName());
                        }
                    }
                });
        assertThat(open).containsExactlyInAnyOrder("MeResource.me", "MeResource.update",
                "NotificationPreferenceResource.get", "NotificationPreferenceResource.update");
    }

    @Test
    void expiredRevokedAndUnknownTokensAnswerTheSame() {
        Account eve = Api.signup("Eve Token");
        Token expired = create(eve, false, 1);
        Token revoked = create(eve, false);
        eve.as().delete("/api/me/tokens/" + revoked.id()).then().statusCode(204);
        eve.as().delete("/api/me/tokens/" + revoked.id()).then().statusCode(404);

        Instant expiresAt = row(expired.id()).expiresAt;
        TestClock.fix(expiresAt.minusSeconds(1));
        expired.as().get("/api/me").then().statusCode(200);
        TestClock.fix(expiresAt);
        String first = refused(expired);
        assertThat(refused(revoked)).isEqualTo(first);
        assertThat(refused(new Token(0, "pp_" + "x".repeat(43)))).isEqualTo(first);
        assertThat(refused(new Token(0, "pp_"))).isEqualTo(first);
        assertThat(refused(new Token(0, revoked.value() + ".a.b"))).isEqualTo(first);
        // Before the body is looked at, as for a session that is over.
        expired.as().body("not json").post("/api/orgs/" + eve.orgId() + "/projects").then().statusCode(401);
        // It stays on the list, as expired, until its owner takes it off.
        eve.as().get("/api/me/tokens").then().body("id", equalTo(List.of((int) expired.id())));
    }

    private static String refused(Token token) {
        return token.as().get("/api/me").then().statusCode(401).contentType(ContentType.JSON)
                .body("status", equalTo(401)).body("code", equalTo("unauthorized")).extract().body().asString();
    }

    @Test
    void nobodyRevokesTheTokenOfSomebodyElse() {
        Account owner = Api.signup("Olga Token");
        Account member = Api.signup("Milo Token");
        Api.addMember(owner, member, "MEMBER");
        Token token = create(member, false);

        owner.as().delete("/api/me/tokens/" + token.id()).then().statusCode(404).body("code", equalTo("not_found"));
        owner.as().get("/api/me/tokens").then().body("$", hasSize(0));
        token.as().get("/api/me").then().statusCode(200);
        given().get("/api/me/tokens").then().statusCode(401);
    }

    @Test
    void theRequestHasToBeComplete() {
        Account val = Api.signup("Val Token");
        val.as().body(Map.of("name", " ")).post("/api/me/tokens").then().statusCode(400)
                .body("code", equalTo("validation_failed"))
                .body("errors.field", containsInAnyOrder("name", "readOnly", "expiresInDays"));
        for (int days : new int[] {0, 366}) {
            val.as().body(Map.of("name", "Script", "readOnly", true, "expiresInDays", days)).post("/api/me/tokens")
                    .then().statusCode(400).body("errors[0].field", equalTo("expiresInDays"));
        }
    }

    @Test
    void aNewPasswordEndsTheTokensOfThatPersonOnly() {
        Account pam = Api.signup("Pam Token");
        Token hers = create(pam, true);
        Token other = create(Api.signup("Pat Token"), true);
        String session = pam.as().body(Map.of("currentPassword", "correct-horse", "newPassword", "changed-password"))
                .post("/api/me/password").then().statusCode(200).extract().path("token");

        hers.as().get("/api/me").then().statusCode(401);
        other.as().get("/api/me").then().statusCode(200);
        given().auth().oauth2(session).get("/api/me/tokens").then().statusCode(200).body("$", hasSize(0));
        // A reset goes through the same method of the account.
        Token after = create(new Account(session, pam.userId(), pam.email(), pam.handle(), pam.orgId()), false);
        QuarkusTransaction.requiringNew().run(() -> {
            User user = User.findById(pam.userId());
            user.changePassword(user.passwordHash, Instant.now());
        });
        after.as().get("/api/me").then().statusCode(401);
    }

    @Test
    void aTokenMadeWhileThePasswordChangesDoesNotOutliveIt() throws Exception {
        Account kim = Api.signup("Kim Token");
        CompletableFuture<Integer> creating = QuarkusTransaction.requiringNew().call(() -> {
            User user = User.findById(kim.userId());
            user.changePassword(user.passwordHash, Instant.now());
            User.flush();
            // The session is still good for this request, which then waits for the account's row.
            CompletableFuture<Integer> request = CompletableFuture.supplyAsync(() -> kim.as()
                    .body(Map.of("name", "Too late", "readOnly", false, "expiresInDays", 365)).post("/api/me/tokens").statusCode());
            Thread.sleep(500);
            return request;
        });
        assertThat(creating.get(30, TimeUnit.SECONDS)).isEqualTo(401);
        assertThat(QuarkusTransaction.requiringNew().call(() -> ApiToken.count("userId", kim.userId()))).isZero();
    }

    @Test
    void aTokenGoesWithItsAccount() {
        Account gus = Api.signup("Gus Token");
        Token token = create(gus, false);
        QuarkusTransaction.requiringNew().run(() -> User.deleteById(gus.userId()));
        refused(token);
    }

    @Test
    void theLastUseIsWrittenOnceAnHour() {
        Account lou = Api.signup("Lou Token");
        Token token = create(lou, true);
        Instant start = Instant.now().plusSeconds(60).truncatedTo(ChronoUnit.SECONDS);

        TestClock.fix(start);
        token.as().get("/api/me").then().statusCode(200);
        assertThat(row(token.id()).lastUsedAt).isEqualTo(start);
        TestClock.fix(start.plus(Duration.ofMinutes(59)));
        token.as().get("/api/me").then().statusCode(200);
        assertThat(row(token.id()).lastUsedAt).isEqualTo(start);
        TestClock.fix(start.plus(Duration.ofMinutes(60)));
        token.as().get("/api/me").then().statusCode(200);
        assertThat(row(token.id()).lastUsedAt).isEqualTo(start.plus(Duration.ofMinutes(60)));
    }

    @Test
    void loginTokensNoTokenAndGarbageAreAnsweredAsBefore() {
        Account liv = Api.signup("Liv Token");
        liv.as().get("/api/me").then().statusCode(200);
        given().get("/api/me").then().statusCode(401).body("code", equalTo("unauthorized"))
                .body("message", equalTo("Sign in to continue"));
        for (String garbage : List.of("garbage", "a.b.c", liv.token() + "x", "PP_" + "x".repeat(43), "x pp_y")) {
            given().header("Authorization", "Bearer " + garbage).get("/api/me").then().statusCode(401)
                    .contentType(ContentType.JSON).body("code", equalTo("unauthorized"))
                    .body("message", equalTo("Your session has expired, sign in again"));
        }
        given().header("Authorization", "Basic pp_abc").get("/api/me").then().statusCode(401)
                .body("message", equalTo("Sign in to continue"));

        // Where no sign-in is needed the header is not looked at, whatever is in it.
        Token readOnly = create(liv, true);
        for (String header : List.of("Bearer " + readOnly.value(), "Bearer pp_unknown", "Bearer garbage")) {
            given().header("Authorization", header).get("/api/auth/options").then().statusCode(200);
            given().header("Authorization", header).contentType(ContentType.JSON)
                    .body(Map.of("email", liv.email(), "password", "correct-horse")).post("/api/auth/login").then().statusCode(200);
            given().header("Authorization", header).get("/q/health/live").then().statusCode(200);
        }
    }
}
