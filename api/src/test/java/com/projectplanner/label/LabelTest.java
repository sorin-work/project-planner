package com.projectplanner.label;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LabelTest {

    @Test
    void keepsTheNameAsTypedWithoutTheSpareSpace() {
        Label label = new Label();
        label.setName("  Waiting   for\tthe Client ");
        assertThat(label.name).isEqualTo("Waiting for the Client");
        assertThat(label.nameKey).isEqualTo("waiting for the client");
    }

    @Test
    void theKeyOfTheLongestNameFitsItsColumn() {
        // In lower case this letter is two characters.
        assertThat(Label.keyOf("\u0130".repeat(40))).hasSizeBetween(41, 120);
    }
}
