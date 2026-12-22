package com.projectplanner.auth;

import com.projectplanner.auth.AuthDtos.RecoveryCodes;
import com.projectplanner.auth.AuthDtos.TwoFactorConfirmation;
import com.projectplanner.auth.AuthDtos.TwoFactorOn;
import com.projectplanner.auth.AuthDtos.TwoFactorSetup;
import com.projectplanner.auth.AuthDtos.TwoFactorSetupRequest;
import com.projectplanner.auth.AuthDtos.TwoFactorState;
import com.projectplanner.common.Fails;
import io.quarkus.security.Authenticated;
import io.vertx.core.http.HttpServerRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.Context;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;
import org.jboss.resteasy.reactive.ResponseStatus;

/**
 * Everything about your own two-factor sign-in. What needs the password answers 400 to a wrong
 * one, not 401, which would say that the session is over.
 */
@Path("/api/me/two-factor")
@SignInOnly
@Authenticated
@Tag(name = "Auth")
public class TwoFactorResource {

    private final CurrentUser currentUser;
    private final TwoFactor twoFactor;
    private final AuthService auth;

    public TwoFactorResource(CurrentUser currentUser, TwoFactor twoFactor, AuthService auth) {
        this.currentUser = currentUser;
        this.twoFactor = twoFactor;
        this.auth = auth;
    }

    @GET
    @Operation(summary = "Whether signing in asks you for a code")
    public TwoFactorState state() {
        return twoFactor.state(currentUser.get());
    }

    @POST
    @Path("/setup")
    @Operation(summary = "Get a secret for your authenticator app",
            description = "Nothing changes until its first code is sent to /enable. Asking again makes another secret, and the one before stops counting.")
    @Fails(status = 400, code = "wrong_password", when = "the password is not yours")
    @Fails(status = 409, code = "two_factor_on", when = "it is on already: turn it off first")
    @Fails(status = 429, code = "too_many_attempts", when = "there were too many wrong passwords or codes: wait for the seconds in Retry-After")
    public TwoFactorSetup setUp(@Valid @NotNull TwoFactorSetupRequest request, @Context HttpServerRequest http) {
        return twoFactor.setUp(currentUser.get(), request.password(), address(http));
    }

    @POST
    @Path("/enable")
    @Operation(summary = "Turn two-factor sign-in on",
            description = "With your password and the code the app shows for the secret from /setup. Every session that was started before ends, this one too, and your API tokens stop working: the answer holds a new token to carry on with, and the recovery codes, which are not shown again.")
    @Fails(status = 400, code = "wrong_password", when = "the password is not yours")
    @Fails(status = 400, code = "wrong_code", when = "the code is not the one of the app")
    @Fails(status = 409, code = "two_factor_on", when = "it is on already")
    @Fails(status = 409, code = "two_factor_not_set_up", when = "there is no secret from /setup")
    @Fails(status = 409, code = "two_factor_key_lost", when = "the server's JWT_SECRET was changed since /setup: start again")
    @Fails(status = 429, code = "too_many_attempts", when = "there were too many wrong passwords or codes: wait for the seconds in Retry-After")
    public TwoFactorOn enable(@Valid @NotNull TwoFactorConfirmation request, @Context HttpServerRequest http) {
        TwoFactor.TurnedOn on = twoFactor.turnOn(currentUser.get(), request.password(), request.code(), address(http));
        return new TwoFactorOn(auth.respond(on.user()), on.recoveryCodes());
    }

    @POST
    @Path("/disable")
    @ResponseStatus(204)
    @Operation(summary = "Turn two-factor sign-in off", description = "With your password and a code. The recovery codes go with it.")
    @Fails(status = 400, code = "wrong_password", when = "the password is not yours")
    @Fails(status = 400, code = "wrong_code", when = "the code is wrong or was used already")
    @Fails(status = 409, code = "two_factor_off", when = "it is not on")
    @Fails(status = 409, code = "two_factor_key_lost", when = "the server's JWT_SECRET was changed, so codes of the app cannot be checked. Recovery codes still work")
    @Fails(status = 429, code = "too_many_attempts", when = "there were too many wrong passwords or codes: wait for the seconds in Retry-After")
    public void disable(@Valid @NotNull TwoFactorConfirmation request, @Context HttpServerRequest http) {
        twoFactor.turnOff(currentUser.get(), request.password(), request.code(), address(http));
    }

    @POST
    @Path("/recovery-codes")
    @Operation(summary = "Make new recovery codes", description = "With your password and a code. The ones from before stop working.")
    @Fails(status = 400, code = "wrong_password", when = "the password is not yours")
    @Fails(status = 400, code = "wrong_code", when = "the code is wrong or was used already")
    @Fails(status = 409, code = "two_factor_off", when = "it is not on")
    @Fails(status = 409, code = "two_factor_key_lost", when = "the server's JWT_SECRET was changed, so codes of the app cannot be checked. Recovery codes still work")
    @Fails(status = 429, code = "too_many_attempts", when = "there were too many wrong passwords or codes: wait for the seconds in Retry-After")
    public RecoveryCodes recoveryCodes(@Valid @NotNull TwoFactorConfirmation request, @Context HttpServerRequest http) {
        return new RecoveryCodes(twoFactor.newRecoveryCodes(currentUser.get(), request.password(), request.code(), address(http)));
    }

    private static String address(HttpServerRequest http) {
        return http.remoteAddress().hostAddress();
    }
}
