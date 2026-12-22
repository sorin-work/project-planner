package com.projectplanner.auth;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.List;

/** A person's key for a script. Only the hash of the token is kept, see {@link ApiTokens}. */
@Entity
@Table(name = "api_tokens")
public class ApiToken extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "user_id", nullable = false)
    public Long userId;

    @Column(nullable = false)
    public String name;

    @Column(name = "token_hash", nullable = false)
    public String tokenHash;

    /** The end of the token, so that its owner can tell which one a script has. */
    @Column(name = "last_four", nullable = false)
    public String lastFour;

    @Column(name = "read_only", nullable = false)
    public boolean readOnly;

    @Column(name = "created_at", nullable = false)
    public Instant createdAt;

    /** Written at most once an hour, so the real last use can be up to an hour later. Null when it was never used. */
    @Column(name = "last_used_at")
    public Instant lastUsedAt;

    @Column(name = "expires_at", nullable = false)
    public Instant expiresAt;

    static List<ApiToken> ofUser(long userId) {
        return list("userId = ?1 order by createdAt desc, id desc", userId);
    }

    /** Ends every token of the user. */
    static void revokeAll(long userId) {
        delete("userId", userId);
    }
}
