package com.projectplanner.auth;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TotpTest {

    /** The secret of the test vectors in RFC 4226 and RFC 6238. */
    private static final byte[] RFC = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
    private static final Instant NOW = Instant.parse("2026-12-22T10:00:10Z");

    /** RFC 6238, appendix B, the rows for SHA-1. */
    @ParameterizedTest
    @CsvSource({
            "59, 94287082",
            "1111111109, 07081804",
            "1111111111, 14050471",
            "1234567890, 89005924",
            "2000000000, 69279037",
            "20000000000, 65353130"})
    void givesTheCodesOfTheRfc(long seconds, String code) {
        long step = Totp.step(Instant.ofEpochSecond(seconds));
        assertThat(Totp.code(RFC, step, 8)).isEqualTo(code);
        // Six digits are the last six of the eight, zeros in front included.
        assertThat(Totp.code(RFC, step)).isEqualTo(code.substring(2));
    }

    /** RFC 4226, appendix D: the same with a counter and six digits. */
    @ParameterizedTest
    @CsvSource({"0, 755224", "1, 287082", "2, 359152", "3, 969429", "4, 338314", "5, 254676", "6, 287922", "7, 162583", "8, 399871", "9, 520489"})
    void givesTheCountedCodesOfTheRfc(long step, String code) {
        assertThat(Totp.code(RFC, step)).isEqualTo(code);
    }

    @Test
    void takesTheCodeOfOneStepBeforeAndAfterAndNoOther() {
        long step = Totp.step(NOW);
        for (long near = step - 1; near <= step + 1; near++) {
            assertThat(Totp.match(RFC, Totp.code(RFC, near), NOW, null)).hasValue(near);
        }
        assertThat(Totp.match(RFC, Totp.code(RFC, step - 2), NOW, null)).isEmpty();
        assertThat(Totp.match(RFC, Totp.code(RFC, step + 2), NOW, null)).isEmpty();
    }

    @Test
    void aStepThatWasUsedAndThoseBeforeItAreOver() {
        long step = Totp.step(NOW);
        assertThat(Totp.match(RFC, Totp.code(RFC, step), NOW, step - 1)).hasValue(step);
        assertThat(Totp.match(RFC, Totp.code(RFC, step), NOW, step)).isEmpty();
        assertThat(Totp.match(RFC, Totp.code(RFC, step - 1), NOW, step)).isEmpty();
        assertThat(Totp.match(RFC, Totp.code(RFC, step + 1), NOW, step)).hasValue(step + 1);
    }

    /** RFC 4648, section 10, without the padding. */
    @ParameterizedTest
    @CsvSource({"'', ''", "f, MY", "fo, MZXQ", "foo, MZXW6", "foob, MZXW6YQ", "fooba, MZXW6YTB", "foobar, MZXW6YTBOI"})
    void writesAndReadsBase32(String text, String base32) {
        assertThat(Base32.encode(text.getBytes(StandardCharsets.US_ASCII))).isEqualTo(base32);
        assertThat(Base32.decode(base32)).isEqualTo(text.getBytes(StandardCharsets.US_ASCII));
        assertThatThrownBy(() -> Base32.decode("M1")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theAddressForTheAppNamesTheAccount() {
        assertThat(TwoFactor.uri("ana+work@example.com", "MZXW6YTB"))
                .isEqualTo("otpauth://totp/project-planner:ana%2Bwork%40example.com?secret=MZXW6YTB&issuer=project-planner");
    }
}
