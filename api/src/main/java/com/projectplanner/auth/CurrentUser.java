package com.projectplanner.auth;

import com.projectplanner.common.ApiException;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import jakarta.json.JsonNumber;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.eclipse.microprofile.jwt.JsonWebToken;

import java.util.List;

/**
 * The signed-in user for the current request, read from the bearer token.
 * <p>
 * {@link #id()} is the one method every signed-in request goes through, so it is where a
 * token stops working: when the account is gone, or when the password was changed or
 * reset after the token was issued. A token carries the account's {@code tokenVersion},
 * which a change or a reset counts up, so every token issued before it stops working, even
 * one issued in the same second. That costs one lookup per request, made the first time the
 * id is asked for.
 * <p>
 * A personal API token has no version: a change or a reset deletes it. It is looked up before
 * the endpoint runs, and {@link ApiTokenFilter} says here whom it stands for.
 */
@RequestScoped
public class CurrentUser {

    @Inject
    SecurityIdentity identity;

    @Inject
    EntityManager entityManager;

    private Long checkedId;
    private User user;

    public long id() {
        if (checkedId != null) {
            return checkedId;
        }
        // Nobody, or an API token that ApiTokenFilter has not let through.
        if (!(identity.getPrincipal() instanceof JsonWebToken jwt) || jwt.getSubject() == null) {
            throw ApiException.unauthorized("Sign in to continue");
        }
        long id = Long.parseLong(jwt.getSubject());
        // Only the version, not the entity: an entity loaded here, outside the transaction of
        // the endpoint, would not save what the endpoint changes on it.
        List<Integer> rows = entityManager
                .createQuery("select u.tokenVersion from User u where u.id = :id", Integer.class)
                .setParameter("id", id)
                .getResultList();
        if (rows.isEmpty()) {
            throw ApiException.unauthorized("Your account no longer exists");
        }
        if (versionIn(jwt) != rows.get(0)) {
            throw ApiException.unauthorized("Your password was changed. Sign in again.");
        }
        checkedId = id;
        return id;
    }

    /** For {@link ApiTokenFilter} alone, once it has checked that the token may do what the request asks. */
    void signInWith(ApiTokenPrincipal token) {
        checkedId = token.userId();
    }

    /**
     * The account, with its row locked until the transaction ends, for something that a new
     * password has to end. A change or a reset of the password writes the same row, so it comes
     * either after this, and ends what was made here, or before it, and then the session of
     * this request is over. Only for a sign-in, and before {@link #get()}, which would have
     * the account from before the lock.
     */
    User lock() {
        long id = id();
        User locked = User.findById(id, LockModeType.PESSIMISTIC_WRITE);
        if (locked == null) {
            throw ApiException.unauthorized("Your account no longer exists");
        }
        if (!(identity.getPrincipal() instanceof JsonWebToken jwt) || versionIn(jwt) != locked.tokenVersion) {
            throw ApiException.unauthorized("Your password was changed. Sign in again.");
        }
        return locked;
    }

    /** Tokens from before versions were carried have none, which is version 0. */
    private static long versionIn(JsonWebToken jwt) {
        Object claim = jwt.getClaim(TokenService.VERSION_CLAIM);
        if (claim instanceof JsonNumber number) {
            return number.longValue();
        }
        return claim instanceof Number number ? number.longValue() : 0;
    }

    public User get() {
        if (user == null) {
            user = User.findById(id());
            if (user == null) {
                throw ApiException.unauthorized("Your account no longer exists");
            }
        }
        return user;
    }
}
