package com.keirogrid.identity.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

class EmailAddressTest {
    @Test
    void normalizesLookupWithoutRemovingDotsOrPlusSuffix() {
        var email = EmailAddress.parse("  Alice.Example+Orders@EXAMPLE.COM  ");
        assertThat(email.display()).isEqualTo("Alice.Example+Orders@example.com");
        assertThat(email.key()).isEqualTo("alice.example+orders@example.com");
        assertThat(email.toString()).doesNotContain("Alice", "example.com");
    }

    @Test
    void normalizesInternationalDomainButRequiresAsciiLocalPart() {
        assertThat(EmailAddress.parse("alice@пример.бел").key()).isEqualTo("alice@xn--e1afmkfd.xn--90ais");
        assertThatIllegalArgumentException().isThrownBy(() -> EmailAddress.parse("алиса@example.com"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "alice", "a@@example.com", "a..b@example.com", ".a@example.com",
            "a.@example.com", "a b@example.com", "a@example.com\r\nBcc: b@example.com", "a@-example.com",
            "a@example.com.", "a@localhost", "a@[127.0.0.1]", "a@", "a@exam_ple.com"})
    void rejectsMalformedAddressesAndHeaderInjection(String input) {
        assertThatIllegalArgumentException().isThrownBy(() -> EmailAddress.parse(input))
                .withMessage("Invalid email address");
    }

    @Test
    void rejectsNullAndOversizedAddress() {
        assertThatIllegalArgumentException().isThrownBy(() -> EmailAddress.parse(null));
        assertThatIllegalArgumentException().isThrownBy(() -> EmailAddress.parse("a".repeat(65) + "@example.com"));
        assertThatIllegalArgumentException().isThrownBy(() -> EmailAddress.parse("a".repeat(64) + "@"
                + ("b".repeat(63) + ".").repeat(3) + "com"));
    }
}
