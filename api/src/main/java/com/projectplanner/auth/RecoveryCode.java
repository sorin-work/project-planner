package com.projectplanner.auth;

import com.projectplanner.mail.LinkToken;
import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A code that signs in once instead of one from the authenticator app. It is 80 random bits,
 * so unlike a password it needs no slow hash and unlike a six-digit code it cannot be guessed.
 */
@Entity
@Table(name = "recovery_codes")
public class RecoveryCode extends PanacheEntityBase {

    static final int COUNT = 10;
    private static final int BYTES = 10;
    private static final SecureRandom RANDOM = new SecureRandom();

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "user_id", nullable = false)
    public Long userId;

    @Column(name = "code_hash", nullable = false)
    public String codeHash;

    @Column(name = "used_at")
    public Instant usedAt;

    /** Ten new codes for the user in place of the ones there were. This is the only time they can be read. */
    static List<String> replaceAll(long userId) {
        delete("userId", userId);
        List<String> codes = new ArrayList<>();
        for (int i = 0; i < COUNT; i++) {
            byte[] bytes = new byte[BYTES];
            RANDOM.nextBytes(bytes);
            String code = Base32.encode(bytes).toLowerCase(Locale.ROOT);
            RecoveryCode row = new RecoveryCode();
            row.userId = userId;
            row.codeHash = LinkToken.hash(code);
            row.persist();
            codes.add(code.replaceAll("(.{4})(?=.)", "$1-"));
        }
        return codes;
    }

    /** Uses the code up, however it was typed. One update that only matches an unused one, so that it works once. */
    static boolean use(long userId, String typed, Instant now) {
        String code = typed.replaceAll("[\\s-]", "").toLowerCase(Locale.ROOT);
        return update("usedAt = ?1 where userId = ?2 and codeHash = ?3 and usedAt is null", now, userId, LinkToken.hash(code)) == 1;
    }

    static long left(long userId) {
        return count("userId = ?1 and usedAt is null", userId);
    }
}
