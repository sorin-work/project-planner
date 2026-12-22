package com.projectplanner.auth;

import com.projectplanner.common.ApiException;
import com.projectplanner.mail.LinkToken;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import org.jboss.logging.Logger;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Personal API tokens: a key a person makes for a script, which then acts as that person with
 * everything their role allows, or only with what reads.
 * <p>
 * A token is {@link #PREFIX} and 32 random bytes, and only its hash is stored. The prefix is
 * for the scanners that look for secrets in repositories. A token that expired, was revoked,
 * was ended by a new password or never existed answers the same way, so that whoever finds an
 * old one learns nothing from trying it.
 */
@ApplicationScoped
public class ApiTokens {

    static final String PREFIX = "pp_";
    static final Duration USE_NOTED_EVERY = Duration.ofHours(1);

    private static final Logger LOG = Logger.getLogger(ApiTokens.class);

    private final Clock clock;

    public ApiTokens(Clock clock) {
        this.clock = clock;
    }

    /** A new token and its row. The value is in the answer to this one request and nowhere else. */
    record Created(String value, ApiToken token) {
        @Override
        public String toString() {
            return "Created[hidden]";
        }
    }

    /** Has to run in a transaction, with the account's row locked: see {@link CurrentUser#lock}. */
    Created create(User user, String name, boolean readOnly, Duration lifetime) {
        String value = PREFIX + LinkToken.create().value();
        Instant now = clock.instant();
        ApiToken token = new ApiToken();
        token.userId = user.id;
        token.name = name.trim();
        token.tokenHash = LinkToken.hash(value);
        token.lastFour = value.substring(value.length() - 4);
        token.readOnly = readOnly;
        token.createdAt = now;
        token.expiresAt = now.plus(lifetime);
        token.persist();
        return new Created(value, token);
    }

    /**
     * Whom the token with this hash stands for. In transactions of its own: this runs before the
     * endpoint, and nothing loaded here may be in the way of what the endpoint loads.
     */
    ApiTokenPrincipal open(String tokenHash) {
        Instant now = clock.instant();
        ApiToken token = QuarkusTransaction.requiringNew().call(() ->
                ApiToken.<ApiToken>find("tokenHash = ?1 and expiresAt > ?2", tokenHash, now).firstResult());
        if (token == null) {
            throw ApiException.unauthorized("This API token does not work. It has expired, was revoked or was never one.");
        }
        if (token.lastUsedAt == null || !token.lastUsedAt.plus(USE_NOTED_EVERY).isAfter(now)) {
            noteUse(token.id, now);
        }
        return new ApiTokenPrincipal(token.id, token.userId, token.readOnly);
    }

    /** Requests at the same moment write it once. When it cannot be written, the request goes on all the same. */
    private void noteUse(long tokenId, Instant now) {
        try {
            QuarkusTransaction.requiringNew().run(() -> ApiToken.update(
                    "lastUsedAt = ?1 where id = ?2 and (lastUsedAt is null or lastUsedAt <= ?3)",
                    now, tokenId, now.minus(USE_NOTED_EVERY)));
        } catch (RuntimeException e) {
            LOG.warnf(e, "Could not note the use of API token %d", tokenId);
        }
    }
}
