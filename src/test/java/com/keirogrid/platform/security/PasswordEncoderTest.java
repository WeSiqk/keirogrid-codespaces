package com.keirogrid.platform.security;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class PasswordEncoderTest {
    @Test
    void argon2idUsesIndividualSaltsAndDoesNotAcceptWrongPassword() {
        var encoder = new SecurityConfiguration().passwordEncoder();
        String password = "тестовая длинная фраза с пробелами";
        String first = encoder.encode(password);
        String second = encoder.encode(password);
        assertThat(first).startsWith("$argon2id$v=19$m=19456,t=2,p=1$");
        assertThat(first).isNotEqualTo(second);
        assertThat(encoder.matches(password, first)).isTrue();
        assertThat(encoder.matches(password + " ", first)).isFalse();
    }
}
