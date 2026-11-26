package com.keirogrid.identity.domain;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class PasswordPolicyTest {
    private final PasswordPolicy policy = new PasswordPolicy();

    @Test
    void countsUnicodeCodePointsAndRejectsBrokenSurrogates() {
        assertThat(policy.check("🌿".repeat(14))).isEqualTo(PasswordPolicy.Result.LENGTH);
        assertThat(policy.check("🌿".repeat(15))).isEqualTo(PasswordPolicy.Result.ACCEPTED);
        assertThat(policy.check("🌿".repeat(128))).isEqualTo(PasswordPolicy.Result.ACCEPTED);
        assertThat(policy.check("🌿".repeat(129))).isEqualTo(PasswordPolicy.Result.LENGTH);
        assertThat(policy.check("long enough phrase\ud800")).isEqualTo(PasswordPolicy.Result.INVALID_UNICODE);
        assertThat(policy.check("long enough phrase\udc00")).isEqualTo(PasswordPolicy.Result.INVALID_UNICODE);
        assertThat(policy.check(null)).isEqualTo(PasswordPolicy.Result.LENGTH);
    }

    @Test
    void acceptsSpacesAndUnicodeWithoutChangingTheInputOrRequiringCharacterMixtures() {
        String phrase = "  спокойная длинная фраза  ";
        assertThat(policy.check(phrase)).isEqualTo(PasswordPolicy.Result.ACCEPTED);
        assertThat(phrase).isEqualTo("  спокойная длинная фраза  ");
        assertThat(policy.check("abcdefghijklmno")).isEqualTo(PasswordPolicy.Result.ACCEPTED);
        assertThat(policy.check("Cafe\u0301 tranquille sous la pluie")).isEqualTo(PasswordPolicy.Result.ACCEPTED);
    }

    @Test
    void blocksKnownLongPasswordsWithTheSameLocalPolicyRegardlessOfCase() {
        assertThat(policy.check("PasswordPassword")).isEqualTo(PasswordPolicy.Result.COMMON);
        assertThat(policy.check("123456789012345")).isEqualTo(PasswordPolicy.Result.COMMON);
        assertThat(policy.check("correct horse battery staple")).isEqualTo(PasswordPolicy.Result.COMMON);
        assertThat(policy.check("ПарольПарольПароль")).isEqualTo(PasswordPolicy.Result.COMMON);
        assertThat(policy.check("KeiroGrid123456789")).isEqualTo(PasswordPolicy.Result.COMMON);
    }
}
