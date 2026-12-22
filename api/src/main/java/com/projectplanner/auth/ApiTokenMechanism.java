package com.projectplanner.auth;

import com.projectplanner.mail.LinkToken;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.quarkus.security.identity.IdentityProviderManager;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.security.identity.request.AuthenticationRequest;
import io.quarkus.vertx.http.runtime.security.ChallengeData;
import io.quarkus.vertx.http.runtime.security.HttpAuthenticationMechanism;
import io.quarkus.vertx.http.runtime.security.HttpSecurityUtils;
import io.smallrye.mutiny.Uni;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;

import java.util.Set;

/**
 * Takes the bearer tokens that start with {@code pp_}, before smallrye-jwt reads every bearer
 * token as a JWT. Anything else (a login token, no token, garbage) is not looked at here and
 * goes on to smallrye-jwt as if this class was not there. A JWT never starts with the prefix:
 * it starts with the base64 of a brace.
 */
@ApplicationScoped
public class ApiTokenMechanism implements HttpAuthenticationMechanism {

    private static final String SCHEME = "Bearer ";
    private static final String PRINCIPAL = ApiTokenPrincipal.class.getName();

    @Override
    public Uni<SecurityIdentity> authenticate(RoutingContext context, IdentityProviderManager identityProviderManager) {
        String token = tokenIn(context.request().getHeader(HttpHeaderNames.AUTHORIZATION));
        if (token == null) {
            return Uni.createFrom().nullItem();
        }
        return identityProviderManager
                .authenticate(HttpSecurityUtils.setRoutingContextAttribute(new ApiTokenRequest(LinkToken.hash(token)), context))
                .invoke(identity -> context.put(PRINCIPAL, identity.getPrincipal()));
    }

    /** The API token of an {@code Authorization} header, or null when it carries none. */
    static String tokenIn(String header) {
        if (header == null || !header.regionMatches(true, 0, SCHEME, 0, SCHEME.length())) {
            return null;
        }
        String token = header.substring(SCHEME.length()).trim();
        return token.startsWith(ApiTokens.PREFIX) ? token : null;
    }

    /**
     * The token this request was signed in with, or null: for a login token, and for an endpoint
     * that needs no sign-in, where nobody looks at the header.
     */
    static ApiTokenPrincipal principalOf(RoutingContext context) {
        return context.get(PRINCIPAL);
    }

    /** None of its own: a request without a token is answered the way it always was. */
    @Override
    public Uni<ChallengeData> getChallenge(RoutingContext context) {
        return Uni.createFrom().nullItem();
    }

    @Override
    public Set<Class<? extends AuthenticationRequest>> getCredentialTypes() {
        return Set.of(ApiTokenRequest.class);
    }

    @Override
    public int getPriority() {
        return DEFAULT_PRIORITY + 1;
    }
}
