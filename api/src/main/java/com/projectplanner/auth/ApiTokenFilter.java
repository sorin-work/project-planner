package com.projectplanner.auth;

import com.projectplanner.common.ApiException;
import io.vertx.ext.web.RoutingContext;
import jakarta.ws.rs.HttpMethod;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ResourceInfo;
import org.jboss.resteasy.reactive.server.ServerRequestFilter;

import java.util.Set;

/**
 * The one place that says what a personal API token may do, before any endpoint runs: nothing
 * marked {@link SignInOnly}, and with a read only token nothing but {@code GET} and
 * {@code HEAD}. The method decides, not what the endpoint does with it, so the few that are a
 * {@code POST} and change nothing (the recent search hits, the link to download an attachment)
 * are refused too. An exception for them would be a list to keep, and one that is wrong lets a
 * read only token write.
 * <p>
 * It fails closed: {@link CurrentUser} does not know who a token stands for until this filter
 * has let the request through, so a request that got around it is not signed in.
 */
public class ApiTokenFilter {

    private static final Set<String> READS = Set.of(HttpMethod.GET, HttpMethod.HEAD);

    private final CurrentUser currentUser;

    public ApiTokenFilter(CurrentUser currentUser) {
        this.currentUser = currentUser;
    }

    @ServerRequestFilter
    public void check(ContainerRequestContext request, ResourceInfo endpoint, RoutingContext context) {
        ApiTokenPrincipal token = ApiTokenMechanism.principalOf(context);
        if (token == null) {
            return;
        }
        if (isSignInOnly(endpoint)) {
            throw ApiException.tokenNotAllowed();
        }
        if (token.readOnly() && !READS.contains(request.getMethod())) {
            throw ApiException.readOnlyToken();
        }
        currentUser.signInWith(token);
    }

    private static boolean isSignInOnly(ResourceInfo endpoint) {
        return endpoint.getResourceMethod().isAnnotationPresent(SignInOnly.class)
                || endpoint.getResourceClass().isAnnotationPresent(SignInOnly.class);
    }
}
