package com.projectplanner.common;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SecretBoxTest {

    private static final byte[] KEY = "a-secret-of-the-server-0123456789".getBytes(StandardCharsets.UTF_8);

    @Test
    void opensWhatItSealedAndHidesIt() {
        SecretBox box = new SecretBox(KEY, "tests");
        String sealed = box.seal("https://hooks.example/ü");
        assertThat(box.open(sealed)).isEqualTo("https://hooks.example/ü");
        assertThat(new String(Base64.getUrlDecoder().decode(sealed), StandardCharsets.UTF_8)).doesNotContain("hooks");
        assertThat(new SecretBox(KEY, "tests").open(sealed)).as("another instance, as after a restart").isEqualTo("https://hooks.example/ü");
    }

    @Test
    void theSameTextNeverLooksTheSame() {
        SecretBox box = new SecretBox(KEY, "tests");
        assertThat(box.seal("same")).isNotEqualTo(box.seal("same"));
    }

    @Test
    void anotherLabelOrAnotherKeyDoesNotOpenIt() {
        String sealed = new SecretBox(KEY, "tests").seal("secret");
        assertThatThrownBy(() -> new SecretBox(KEY, "other").open(sealed)).isInstanceOf(IllegalArgumentException.class);
        byte[] changed = "another-secret-of-the-server-0123".getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> new SecretBox(changed, "tests").open(sealed)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void whatWasChangedOrIsNoneDoesNotOpen() {
        SecretBox box = new SecretBox(KEY, "tests");
        byte[] bytes = Base64.getUrlDecoder().decode(box.seal("secret"));
        for (int i = 0; i < bytes.length; i++) {
            byte[] changed = bytes.clone();
            changed[i] ^= 1;
            String text = Base64.getUrlEncoder().withoutPadding().encodeToString(changed);
            assertThatThrownBy(() -> box.open(text)).as("byte %d", i).isInstanceOf(IllegalArgumentException.class);
        }
        for (String none : new String[] {"", "abc", "not base64!", "https://hooks.example/plain"}) {
            assertThatThrownBy(() -> box.open(none)).as(none).isInstanceOf(IllegalArgumentException.class);
        }
    }
}
