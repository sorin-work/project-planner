package com.projectplanner.common;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SecretBoxTest {

    private static final byte[] SECRET = "a-secret-of-at-least-thirty-two-bytes".getBytes(StandardCharsets.UTF_8);

    private final SecretBox box = new SecretBox(SECRET, "tests v1");

    @Test
    void opensWhatItSealedAndNeverSealsTheSameWayTwice() {
        String plain = "https://example.com/hooks/ünïcode";
        String sealed = box.seal(plain);
        assertThat(sealed).doesNotContain("example").isNotEqualTo(box.seal(plain));
        assertThat(box.open(sealed)).isEqualTo(plain);
        assertThat(new SecretBox(SECRET, "tests v1").open(sealed)).as("after a restart").isEqualTo(plain);
        assertThat(box.open(box.seal(""))).isEmpty();
    }

    @Test
    void anotherSecretOrAnotherLabelDoesNotOpenIt() {
        String sealed = box.seal("plain");
        assertThatThrownBy(() -> new SecretBox(SECRET, "tests v2").open(sealed)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SecretBox("another-secret-of-thirty-two-bytes!!".getBytes(StandardCharsets.UTF_8), "tests v1")
                .open(sealed)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aChangedOrForeignValueDoesNotOpen() {
        String sealed = box.seal("plain");
        char middle = sealed.charAt(10);
        String changed = sealed.substring(0, 10) + (middle == 'A' ? 'B' : 'A') + sealed.substring(11);
        for (String bad : new String[] {changed, sealed.substring(0, sealed.length() - 4), sealed.substring(3), "", "v1.", "v1.AAAA", "v1.%%%", "plain"}) {
            assertThatThrownBy(() -> box.open(bad)).as(bad).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageNotContaining("plain");
        }
    }
}
