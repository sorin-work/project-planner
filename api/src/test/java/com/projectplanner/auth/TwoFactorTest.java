package com.projectplanner.auth;

import com.projectplanner.common.SecretBox;
import com.projectplanner.mail.ClientThrottle;
import com.projectplanner.mail.MailOutbox;
import com.projectplanner.notification.NotificationType;
import com.projectplanner.notification.UnsubscribeLinks;
import com.projectplanner.support.Api;
import com.projectplanner.support.Mailbox;
import com.projectplanner.support.TestClock;
import io.quarkus.mailer.MockMailbox;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

@QuarkusTest
class TwoFactorTest {

    private static final String PASSWORD = "correct-horse";
    private static final String HOME = "198.51.100.7";
    private static final String ATTACKER = "203.0.113.66";

    @Inject
    LoginLimits limits;

    @Inject
    ClientThrottle throttle;

    @Inject
    MockMailbox mockMailbox;

    @Inject
    MailOutbox outbox;

    @Inject
    UnsubscribeLinks unsubscribeLinks;

    /** The time of the test: the start of a step, a little ahead so that every token is valid at the real time too. */
    private static Instant now;

    @BeforeEach
    @AfterEach
    void forget() {
        TestClock.reset();
        limits.clear();
        throttle.clear();
        now = Instant.ofEpochSecond((Instant.now().getEpochSecond() / 30 + 1) * 30);
    }

    /** An account with two-factor sign-in on, its session after that, and what the app and the person keep. */
    private record Secured(Api.Account account, String oldToken, byte[] secret, List<String> recoveryCodes) {
        String email() {
            return account.email();
        }
    }

    private static String code(byte[] secret) {
        return Totp.code(secret, Totp.step(now));
    }

    private void fix(Instant instant) {
        TestClock.fix(instant);
        now = instant;
    }

    /** Time for the next code, since the one before was used. */
    private void nextCode() {
        fix(now.plusSeconds(30));
    }

    private Secured secured(String name) {
        Api.Account account = Api.signup(name);
        fix(now);
        String secret = account.as().body(Map.of("password", PASSWORD)).post("/api/me/two-factor/setup")
                .then().statusCode(200).extract().path("secret");
        byte[] bytes = Base32.decode(secret);
        var on = account.as().body(Map.of("password", PASSWORD, "code", code(bytes))).post("/api/me/two-factor/enable")
                .then().statusCode(200).extract();
        nextCode();
        return new Secured(new Api.Account(on.path("session.token"), account.userId(), account.email(), account.handle(), account.orgId()),
                account.token(), bytes, on.path("recoveryCodes"));
    }

    private static ValidatableResponse login(String email, String password, String address) {
        return given().contentType(ContentType.JSON).header("X-Forwarded-For", address)
                .body(Map.of("email", email, "password", password)).post("/api/auth/login").then();
    }

    private static String challenge(String email, String address) {
        return login(email, PASSWORD, address).statusCode(401).body("code", equalTo("two_factor_required"))
                .body("token", nullValue()).extract().path("challenge");
    }

    private static ValidatableResponse finish(String challenge, String code, String address) {
        return given().contentType(ContentType.JSON).header("X-Forwarded-For", address)
                .body(Map.of("challenge", challenge, "code", code)).post("/api/auth/two-factor").then();
    }

    /** Six digits that are no code of the secret anywhere near now. */
    private static String wrong(byte[] secret) {
        long step = Totp.step(now);
        List<String> right = List.of(Totp.code(secret, step - 1), Totp.code(secret, step), Totp.code(secret, step + 1));
        return right.contains("000000") ? (right.contains("111111") ? "222222" : "111111") : "000000";
    }

    private static User stored(Secured who) {
        return QuarkusTransaction.requiringNew().call(() -> User.findById(who.account().userId()));
    }

    private static int pairFailures(Secured who, String address) {
        return QuarkusTransaction.requiringNew().call(() -> {
            LoginFailure pair = LoginFailure.find("userId = ?1 and address = ?2", who.account().userId(), address).firstResult();
            return pair == null ? 0 : pair.failures;
        });
    }

    private static List<Integer> atOnce(int times, Callable<Integer> call) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(times);
        try {
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> status : pool.invokeAll(Collections.nCopies(times, call))) {
                statuses.add(status.get());
            }
            return statuses;
        } finally {
            pool.shutdown();
        }
    }

    // API tokens

    @Test
    void turningItOnEndsTheApiTokensAndANewOneCannotReachIt() {
        Api.Account account = Api.signup("Toni Token");
        fix(now);
        Map<String, Object> request = Map.of("name", "Script", "readOnly", false, "expiresInDays", 30);
        String before = account.as().body(request).post("/api/me/tokens").then().statusCode(201).extract().path("token");
        byte[] secret = Base32.decode(account.as().body(Map.of("password", PASSWORD)).post("/api/me/two-factor/setup")
                .then().statusCode(200).extract().path("secret"));
        withToken(before).get("/api/me").then().statusCode(200);

        String session = account.as().body(Map.of("password", PASSWORD, "code", code(secret))).post("/api/me/two-factor/enable")
                .then().statusCode(200).extract().path("session.token");
        withToken(before).get("/api/me").then().statusCode(401);
        withToken(session).get("/api/me/tokens").then().statusCode(200).body("size()", equalTo(0));

        String after = withToken(session).body(request).post("/api/me/tokens").then().statusCode(201).extract().path("token");
        withToken(after).get("/api/me").then().statusCode(200);
        nextCode();
        withToken(after).get("/api/me/two-factor").then().statusCode(403).body("code", equalTo("token_not_allowed"));
        for (String path : List.of("setup", "enable", "disable", "recovery-codes")) {
            withToken(after).body(Map.of("password", PASSWORD, "code", code(secret))).post("/api/me/two-factor/" + path)
                    .then().statusCode(403).body("code", equalTo("token_not_allowed"));
        }
        withToken(session).get("/api/me/two-factor").then().statusCode(200);
    }

    private static io.restassured.specification.RequestSpecification withToken(String token) {
        return given().contentType(ContentType.JSON).header("Authorization", "Bearer " + token);
    }

    // Turning it on

    @Test
    void turningItOnTakesThePasswordAndACodeAndEndsEveryOtherSession() {
        Api.Account ana = Api.signup("Ana");
        fix(now);
        ana.as().get("/api/me/two-factor").then().statusCode(200).body("on", equalTo(false)).body("since", nullValue());
        ana.as().body(Map.of("password", PASSWORD, "code", "123456")).post("/api/me/two-factor/enable")
                .then().statusCode(409).body("code", equalTo("two_factor_not_set_up"));
        ana.as().body(Map.of("password", "not-it")).post("/api/me/two-factor/setup")
                .then().statusCode(400).body("code", equalTo("wrong_password")).body("secret", nullValue());

        var setup = ana.as().body(Map.of("password", PASSWORD)).post("/api/me/two-factor/setup").then().statusCode(200).extract();
        byte[] secret = Base32.decode(setup.path("secret"));
        assertThat(secret).hasSize(20);
        assertThat(setup.<String>path("uri")).startsWith("otpauth://totp/project-planner:").contains("secret=" + setup.path("secret"));

        // Until the first code nothing asks for one.
        login(ana.email(), PASSWORD, HOME).statusCode(200);
        ana.as().body(Map.of("password", PASSWORD, "code", wrong(secret))).post("/api/me/two-factor/enable")
                .then().statusCode(400).body("code", equalTo("wrong_code"));
        ana.as().body(Map.of("password", "not-it", "code", code(secret))).post("/api/me/two-factor/enable")
                .then().statusCode(400).body("code", equalTo("wrong_password"));
        login(ana.email(), PASSWORD, HOME).statusCode(200);

        var on = ana.as().body(Map.of("password", PASSWORD, "code", code(secret))).post("/api/me/two-factor/enable")
                .then().statusCode(200).body("recoveryCodes", hasSize(10)).body("session.user.email", equalTo(ana.email())).extract();
        assertThat(on.<List<String>>path("recoveryCodes")).doesNotHaveDuplicates().allMatch(c -> c.matches("[a-z2-7]{4}(-[a-z2-7]{4}){3}"));

        ana.as().get("/api/me").then().statusCode(401);
        given().auth().oauth2(on.path("session.token")).get("/api/me/two-factor").then().statusCode(200)
                .body("on", equalTo(true)).body("since", equalTo(now.toString())).body("recoveryCodesLeft", equalTo(10));
        given().auth().oauth2(on.path("session.token")).contentType(ContentType.JSON).body(Map.of("password", PASSWORD))
                .post("/api/me/two-factor/setup").then().statusCode(409).body("code", equalTo("two_factor_on"));
    }

    @Test
    void anotherSecretReplacesTheOneThatWasNeverConfirmed() {
        Api.Account ben = Api.signup("Ben");
        fix(now);
        String first = ben.as().body(Map.of("password", PASSWORD)).post("/api/me/two-factor/setup").then().extract().path("secret");
        String second = ben.as().body(Map.of("password", PASSWORD)).post("/api/me/two-factor/setup").then().extract().path("secret");
        ben.as().body(Map.of("password", PASSWORD, "code", code(Base32.decode(first)))).post("/api/me/two-factor/enable").then().statusCode(400);
        ben.as().body(Map.of("password", PASSWORD, "code", code(Base32.decode(second)))).post("/api/me/two-factor/enable").then().statusCode(200);
    }

    @Test
    void theDatabaseHoldsNeitherTheSecretNorTheCodes() {
        Secured cy = secured("Cy");
        assertThat(stored(cy).totpSecret).doesNotContain(Base32.encode(cy.secret()));
        List<String> hashes = QuarkusTransaction.requiringNew().call(() ->
                RecoveryCode.<RecoveryCode>list("userId", cy.account().userId()).stream().map(c -> c.codeHash).toList());
        assertThat(hashes).hasSize(10).doesNotContainAnyElementsOf(cy.recoveryCodes()).allMatch(h -> h.length() == 64);
    }

    @Test
    void theEndpointsNeedASession() {
        given().get("/api/me/two-factor").then().statusCode(401);
        for (String path : List.of("setup", "enable", "disable", "recovery-codes")) {
            given().contentType(ContentType.JSON).body(Map.of("password", PASSWORD, "code", "123456"))
                    .post("/api/me/two-factor/" + path).then().statusCode(401);
        }
    }

    // Signing in

    @Test
    void aRightPasswordGetsAChallengeAndTheCodeGetsTheToken() {
        Secured dee = secured("Dee");
        String challenge = challenge(dee.email(), HOME);
        String code = code(dee.secret());
        // Typed the way the app shows it.
        String token = finish(challenge, code.substring(0, 3) + " " + code.substring(3), HOME)
                .statusCode(200).body("user.email", equalTo(dee.email())).extract().path("token");
        given().auth().oauth2(token).get("/api/me").then().statusCode(200);

        // The same code again, with the same challenge or a new one.
        finish(challenge, code, HOME).statusCode(401).body("code", equalTo("invalid_code")).body("token", nullValue());
        finish(challenge(dee.email(), HOME), code, HOME).statusCode(401).body("code", equalTo("invalid_code"));
        nextCode();
        finish(challenge, code(dee.secret()), HOME).statusCode(200);
    }

    @Test
    void theCodeThatTurnedItOnDoesNotSignIn() {
        Secured kai = secured("Kai");
        fix(now.minusSeconds(30));
        finish(challenge(kai.email(), HOME), code(kai.secret()), HOME).statusCode(401).body("code", equalTo("invalid_code"));
    }

    @Test
    void aWrongPasswordSaysNothingAboutTheSecondStep() {
        Secured eli = secured("Eli");
        String known = login(eli.email(), "wrong-password", HOME).statusCode(401).extract().asString();
        String unknown = login(Api.uniqueEmail("nobody"), "wrong-password", HOME).statusCode(401).extract().asString();
        assertThat(known).isEqualTo(unknown).contains("invalid_credentials").doesNotContain("challenge");
    }

    @Test
    void ofTwoRequestsWithTheSameCodeOneGetsIn() throws Exception {
        Secured fay = secured("Fay");
        String challenge = challenge(fay.email(), HOME);
        String code = code(fay.secret());
        // 429 when a try could not even be counted because the others were counted at the same moment.
        assertThat(atOnce(4, () -> finish(challenge, code, HOME).extract().statusCode())).containsOnlyOnce(200).isSubsetOf(200, 401, 429);

        String recovery = fay.recoveryCodes().get(0);
        assertThat(atOnce(4, () -> finish(challenge, recovery, HOME).extract().statusCode())).containsOnlyOnce(200).isSubsetOf(200, 401, 429);
    }

    @Test
    void theChallengeOpensNothingAndNothingElsePassesForIt() {
        Secured gil = secured("Gil");
        String challenge = challenge(gil.email(), HOME);
        for (String path : List.of("/api/me", "/api/me/two-factor", "/api/orgs/" + gil.account().orgId(), "/api/notifications?orgId=" + gil.account().orgId())) {
            given().auth().oauth2(challenge).get(path).then().statusCode(401);
        }
        String code = code(gil.secret());
        String signature = challenge.substring(challenge.indexOf('.'));
        String other = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(("two-factor:" + gil.account().userId() + ":1:99999999999").getBytes(StandardCharsets.UTF_8));
        for (String forged : List.of(gil.account().token(), unsubscribeLinks.token(gil.account().userId(), NotificationType.MENTIONED),
                other + signature, challenge.substring(0, challenge.indexOf('.')), "x", ".", challenge + "x")) {
            finish(forged, code, HOME).statusCode(401).body("code", equalTo("challenge_expired"));
        }
        finish(challenge, code, HOME).statusCode(200);
    }

    @Test
    void theChallengeEndsAfterFiveMinutes() {
        Secured hal = secured("Hal");
        String challenge = challenge(hal.email(), HOME);
        Instant start = now;
        fix(start.plusSeconds(299));
        String late = code(hal.secret());
        fix(start.plusSeconds(300));
        finish(challenge, late, HOME).statusCode(401).body("code", equalTo("challenge_expired"));
        fix(start.plusSeconds(299));
        finish(challenge, late, HOME).statusCode(200);
    }

    @Test
    void aNewPasswordEndsTheChallengeAndTheSessionThatChangedItGoesOn() {
        Secured ida = secured("Ida");
        String challenge = challenge(ida.email(), HOME);
        String token = ida.account().as().body(Map.of("currentPassword", PASSWORD, "newPassword", "another-horse"))
                .post("/api/me/password").then().statusCode(200).extract().path("token");
        given().auth().oauth2(token).get("/api/me/two-factor").then().statusCode(200).body("on", equalTo(true));
        // A session from before two-factor sign-in was on is no way to a token without a code.
        given().auth().oauth2(ida.oldToken()).contentType(ContentType.JSON)
                .body(Map.of("currentPassword", "another-horse", "newPassword", PASSWORD)).post("/api/me/password").then().statusCode(401);

        finish(challenge, code(ida.secret()), HOME).statusCode(401).body("code", equalTo("challenge_expired"));
        login(ida.email(), "another-horse", HOME).statusCode(401).body("code", equalTo("two_factor_required"));
    }

    @Test
    void aResetLinkDoesNotGoAroundTheCodeNorGiveNewTriesAtIt() {
        Secured jo = secured("Jo");
        finish(challenge(jo.email(), ATTACKER), wrong(jo.secret()), ATTACKER).statusCode(401);
        assertThat(stored(jo).failedCodes).isEqualTo(1);

        given().contentType(ContentType.JSON).body(Map.of("email", jo.email())).post("/api/auth/forgot").then().statusCode(204);
        String link = new Mailbox(mockMailbox, outbox).lastToken(jo.email());
        given().contentType(ContentType.JSON).body(Map.of("token", link, "password", PASSWORD)).post("/api/auth/reset").then()
                .statusCode(204).body(equalTo(""));

        assertThat(stored(jo).failedCodes).isEqualTo(1);
        String challenge = challenge(jo.email(), HOME);
        finish(challenge, code(jo.secret()), HOME).statusCode(200);
        assertThat(stored(jo).failedCodes).isZero();
    }

    @Test
    void anInvitationIsAcceptedAfterTheCodeOnly() {
        Secured kim = secured("Kim");
        TestClock.reset();
        Api.Account owner = Api.signup("Olga");
        fix(now);
        Api.addMember(owner, kim.account(), "MEMBER");
        // Somebody with an account is added at once, and signing up again for their address gives no token.
        given().contentType(ContentType.JSON).body(Map.of("name", "Kim", "email", kim.email(), "password", PASSWORD))
                .post("/api/auth/signup").then().statusCode(409).body("token", nullValue());
        given().auth().oauth2(challenge(kim.email(), HOME)).contentType(ContentType.JSON).body(Map.of("token", "any"))
                .post("/api/invitations/accept").then().statusCode(401);
    }

    // The limits

    @Test
    void wrongCodesWaitLikeWrongPasswordsAndARightPasswordDoesNotStartTheCountAgain() {
        Secured lea = secured("Lea");
        for (int i = 0; i < LoginLimits.PAIR_FREE; i++) {
            finish(challenge(lea.email(), ATTACKER), wrong(lea.secret()), ATTACKER).statusCode(401).body("code", equalTo("invalid_code"));
            assertThat(pairFailures(lea, ATTACKER)).isEqualTo(i + 1);
        }
        // Neither step goes on now, not even with everything right. Another address does.
        login(lea.email(), PASSWORD, ATTACKER).statusCode(429).header("Retry-After", "1");
        String challenge = challenge(lea.email(), HOME);
        finish(challenge, code(lea.secret()), ATTACKER).statusCode(429).body("code", equalTo("too_many_attempts"));
        finish(challenge, lea.recoveryCodes().get(0), ATTACKER).statusCode(429);

        // The right password as often as you like: the wait goes on doubling from where it was.
        fix(now.plusSeconds(1));
        challenge(lea.email(), ATTACKER);
        challenge(lea.email(), ATTACKER);
        finish(challenge, wrong(lea.secret()), ATTACKER).statusCode(401);
        login(lea.email(), PASSWORD, ATTACKER).statusCode(429).header("Retry-After", "2");

        finish(challenge, code(lea.secret()), HOME).statusCode(200);
        assertThat(pairFailures(lea, ATTACKER)).as("the other address goes on waiting").isEqualTo(LoginLimits.PAIR_FREE + 1);
        assertThat(pairFailures(lea, HOME)).isZero();
    }

    @Test
    void wrongPasswordsBeforeStayCountedUntilTheCodeIsRight() {
        Secured mia = secured("Mia");
        for (int i = 0; i < 3; i++) {
            login(mia.email(), "wrong-password", HOME).statusCode(401);
        }
        String challenge = challenge(mia.email(), HOME);
        assertThat(pairFailures(mia, HOME)).isEqualTo(3);
        assertThat(stored(mia).failedLogins).isEqualTo(3);
        finish(challenge, code(mia.secret()), HOME).statusCode(200);
        assertThat(pairFailures(mia, HOME)).isZero();
        assertThat(stored(mia).failedLogins).isZero();
    }

    @Test
    void wrongCodesFromManyAddressesMakeTheWholeAccountWaitButNotARecoveryCode() {
        Secured ned = secured("Ned");
        String challenge = challenge(ned.email(), ATTACKER);
        for (int i = 0; i < LoginLimits.CODES_FREE; i++) {
            finish(challenge, wrong(ned.secret()), "203.0.113." + i).statusCode(401);
        }
        // A new address each time would get a free try each time without this.
        finish(challenge, code(ned.secret()), "203.0.113.99").statusCode(429).header("Retry-After", "1")
                .body("message", equalTo("Too many wrong codes. Try again in 1 second, or use a recovery code."));
        assertThat(pairFailures(ned, "203.0.113.99")).as("a refused try is not counted").isZero();
        // Signing in still gets as far as the code, and a recovery code gets in.
        finish(challenge(ned.email(), HOME), ned.recoveryCodes().get(3), HOME).statusCode(200);
        assertThat(stored(ned).failedCodes).isZero();
        finish(challenge, code(ned.secret()), HOME).statusCode(200);
    }

    @Test
    void ofABurstOfWrongCodesFromManyAddressesOnlyAsManyAreLookedAtAsTheLimitLetsThrough() throws Exception {
        Secured ola = secured("Ola");
        String challenge = challenge(ola.email(), HOME);
        QuarkusTransaction.requiringNew().run(() -> User.update("failedCodes = ?1, lastFailedCodeAt = ?2 where id = ?3",
                LoginLimits.CODES_FREE, now.minusSeconds(1), ola.account().userId()));
        AtomicInteger next = new AtomicInteger();
        String code = wrong(ola.secret());
        assertThat(atOnce(6, () -> finish(challenge, code, "203.0.113." + next.incrementAndGet()).extract().statusCode()))
                .containsOnlyOnce(401).isSubsetOf(401, 429);
        assertThat(stored(ola).failedCodes).isEqualTo(LoginLimits.CODES_FREE + 1);
    }

    @Test
    void aStolenSessionCannotTryPasswordsOrCodesWithoutEnd() {
        Secured pam = secured("Pam");
        for (int i = 0; i < LoginLimits.PAIR_FREE; i++) {
            pam.account().as().header("X-Forwarded-For", ATTACKER).body(Map.of("password", PASSWORD, "code", wrong(pam.secret())))
                    .post("/api/me/two-factor/disable").then().statusCode(400).body("code", equalTo("wrong_code"));
        }
        pam.account().as().header("X-Forwarded-For", ATTACKER).body(Map.of("password", PASSWORD, "code", code(pam.secret())))
                .post("/api/me/two-factor/disable").then().statusCode(429);
        pam.account().as().get("/api/me/two-factor").then().body("on", equalTo(true));
    }

    // Recovery codes and turning it off

    @Test
    void aRecoveryCodeSignsInOnceHoweverItIsTyped() {
        Secured quin = secured("Quin");
        String challenge = challenge(quin.email(), HOME);
        String recovery = quin.recoveryCodes().get(0);
        String token = finish(challenge, " " + recovery.replace("-", " ").toUpperCase(Locale.ROOT), HOME).statusCode(200).extract().path("token");
        finish(challenge, recovery, HOME).statusCode(401).body("code", equalTo("invalid_code"));
        given().auth().oauth2(token).get("/api/me/two-factor").then().body("recoveryCodesLeft", equalTo(9));

        // Somebody else's code is none.
        Secured rob = secured("Rob");
        finish(challenge(rob.email(), HOME), quin.recoveryCodes().get(1), HOME).statusCode(401);
    }

    @Test
    void newRecoveryCodesTakeThePasswordAndACodeAndReplaceTheOldOnes() {
        Secured sue = secured("Sue");
        sue.account().as().body(Map.of("password", "not-it", "code", code(sue.secret()))).post("/api/me/two-factor/recovery-codes")
                .then().statusCode(400).body("code", equalTo("wrong_password"));
        sue.account().as().body(Map.of("password", PASSWORD, "code", wrong(sue.secret()))).post("/api/me/two-factor/recovery-codes")
                .then().statusCode(400).body("code", equalTo("wrong_code"));
        List<String> codes = sue.account().as().body(Map.of("password", PASSWORD, "code", code(sue.secret())))
                .post("/api/me/two-factor/recovery-codes").then().statusCode(200).body("recoveryCodes", hasSize(10)).extract().path("recoveryCodes");
        assertThat(codes).doesNotContainAnyElementsOf(sue.recoveryCodes());
        String challenge = challenge(sue.email(), HOME);
        finish(challenge, sue.recoveryCodes().get(0), HOME).statusCode(401);
        finish(challenge, codes.get(0), HOME).statusCode(200);
    }

    @Test
    void turningItOffTakesThePasswordAndACode() {
        Secured tia = secured("Tia");
        String challenge = challenge(tia.email(), HOME);
        tia.account().as().body(Map.of("password", "not-it", "code", code(tia.secret()))).post("/api/me/two-factor/disable")
                .then().statusCode(400).body("code", equalTo("wrong_password"));
        tia.account().as().body(Map.of("password", PASSWORD, "code", code(tia.secret()))).post("/api/me/two-factor/disable").then().statusCode(204);

        login(tia.email(), PASSWORD, HOME).statusCode(200).body("token", notNullValue());
        nextCode();
        finish(challenge, code(tia.secret()), HOME).statusCode(401).body("code", equalTo("challenge_expired"));
        finish(challenge, tia.recoveryCodes().get(0), HOME).statusCode(401).body("code", equalTo("challenge_expired"));
        assertThat(stored(tia).totpSecret).isNull();
        tia.account().as().body(Map.of("password", PASSWORD, "code", "123456")).post("/api/me/two-factor/disable")
                .then().statusCode(409).body("code", equalTo("two_factor_off"));
    }

    @Test
    void aSecretSealedWithAnotherJwtSecretLeavesTheRecoveryCodes() {
        Secured uma = secured("Uma");
        SecretBox before = new SecretBox("the-secret-before-the-change-0123456789".getBytes(StandardCharsets.UTF_8), "two-factor secrets");
        QuarkusTransaction.requiringNew().run(() -> User.update("totpSecret = ?1 where id = ?2",
                before.seal(Base32.encode(uma.secret())), uma.account().userId()));
        String challenge = challenge(uma.email(), HOME);
        for (int i = 0; i <= LoginLimits.PAIR_FREE; i++) {
            finish(challenge, code(uma.secret()), HOME).statusCode(409).body("code", equalTo("two_factor_key_lost"));
        }
        String token = finish(challenge, uma.recoveryCodes().get(0), HOME).statusCode(200).extract().path("token");
        given().auth().oauth2(token).contentType(ContentType.JSON).body(Map.of("password", PASSWORD, "code", uma.recoveryCodes().get(1)))
                .post("/api/me/two-factor/disable").then().statusCode(204);
    }

    /** The statement in the README, for somebody who lost the phone and the recovery codes. */
    @Test
    void theOperatorsStatementTurnsItOff() {
        Secured vic = secured("Vic");
        int changed = QuarkusTransaction.requiringNew().call(() -> User.getEntityManager().createNativeQuery("""
                update users set totp_secret = null, totp_enabled_at = null, totp_last_step = null,
                token_version = token_version + 1 where email = '%s'""".formatted(vic.email())).executeUpdate());
        assertThat(changed).isEqualTo(1);
        vic.account().as().get("/api/me").then().statusCode(401);
        String token = login(vic.email(), PASSWORD, HOME).statusCode(200).extract().path("token");

        // Turned on again, the old recovery codes are gone with the old secret.
        String secret = given().auth().oauth2(token).contentType(ContentType.JSON).body(Map.of("password", PASSWORD))
                .post("/api/me/two-factor/setup").then().statusCode(200).extract().path("secret");
        given().auth().oauth2(token).contentType(ContentType.JSON).body(Map.of("password", PASSWORD, "code", vic.recoveryCodes().get(0)))
                .post("/api/me/two-factor/enable").then().statusCode(400).body("code", equalTo("wrong_code"));
        given().auth().oauth2(token).contentType(ContentType.JSON).body(Map.of("password", PASSWORD, "code", code(Base32.decode(secret))))
                .post("/api/me/two-factor/enable").then().statusCode(200).body("recoveryCodes", not(hasSize(0)));
    }

    @Test
    void aNameSavedAtTheSameMomentPutsNothingBack() {
        Secured wes = secured("Wes");
        Integer version = QuarkusTransaction.requiringNew().call(() -> {
            User read = User.findById(wes.account().userId());
            // Turned off and every session ended by somebody else, between the read and the write.
            QuarkusTransaction.requiringNew().run(() -> User.update(
                    "totpEnabledAt = null, totpSecret = null, tokenVersion = tokenVersion + 1 where id = ?1", read.id));
            read.name = "Wesley";
            return read.tokenVersion;
        });
        User after = stored(wes);
        assertThat(after.name).isEqualTo("Wesley");
        assertThat(after.totpEnabledAt).isNull();
        assertThat(after.tokenVersion).isEqualTo(version + 1);
    }
}
