package com.projectplanner.auth;

import com.projectplanner.common.ApiException;
import io.quarkus.security.Authenticated;
import jakarta.transaction.Transactional;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;
import org.jboss.resteasy.reactive.ResponseStatus;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

@Path("/api/me/tokens")
@Authenticated
@SignInOnly
@Tag(name = "Auth")
public class ApiTokenResource {

    private final CurrentUser currentUser;
    private final ApiTokens tokens;

    public ApiTokenResource(CurrentUser currentUser, ApiTokens tokens) {
        this.currentUser = currentUser;
        this.tokens = tokens;
    }

    @GET
    @Operation(summary = "Your personal API tokens",
            description = "The newest first, with those that have expired until they are revoked. The tokens themselves are not stored and cannot be read again.")
    public List<ApiTokenResponse> list() {
        return ApiToken.ofUser(currentUser.id()).stream().map(ApiTokenResponse::of).toList();
    }

    @POST
    @ResponseStatus(201)
    @Transactional
    @Operation(summary = "Create a personal API token",
            description = "The answer holds the token, this one time only. It acts as you, in every organisation you are in, until it expires, is revoked, or your password is changed or reset.")
    public CreatedApiToken create(@Valid @NotNull CreateApiTokenRequest request) {
        ApiTokens.Created created = tokens.create(currentUser.lock(), request.name(), request.readOnly(),
                Duration.ofDays(request.expiresInDays()));
        return new CreatedApiToken(created.value(), ApiTokenResponse.of(created.token()));
    }

    @DELETE
    @Path("/{tokenId}")
    @ResponseStatus(204)
    @Transactional
    @Operation(summary = "Revoke a personal API token", description = "It stops working at once.")
    public void revoke(@PathParam("tokenId") long tokenId) {
        if (ApiToken.delete("id = ?1 and userId = ?2", tokenId, currentUser.id()) == 0) {
            throw ApiException.notFound("API token");
        }
    }

    public record CreateApiTokenRequest(
            @Schema(description = "What the token is for, so that you can tell it from the others.") @NotBlank @Size(max = 100) String name,
            @Schema(description = "True for a token that can only send GET and HEAD. Anything else then answers `read_only_token`.") @NotNull Boolean readOnly,
            @Schema(description = "How long it works. The web app offers 30, 90 and 365.") @NotNull @Min(1) @Max(365) Integer expiresInDays) {
    }

    public record ApiTokenResponse(
            long id,
            String name,
            @Schema(description = "The last four characters of the token.") String lastFour,
            boolean readOnly,
            Instant createdAt,
            @Schema(description = "Written at most once an hour. Left out when the token was never used.") Instant lastUsedAt,
            Instant expiresAt) {

        static ApiTokenResponse of(ApiToken token) {
            return new ApiTokenResponse(token.id, token.name, token.lastFour, token.readOnly, token.createdAt,
                    token.lastUsedAt, token.expiresAt);
        }
    }

    public record CreatedApiToken(
            @Schema(description = "The token, to send as `Authorization: Bearer <token>`. It is never shown again.") String token,
            ApiTokenResponse details) {

        @Override
        public String toString() {
            return "CreatedApiToken[hidden]";
        }
    }
}
