package com.keirogrid.identity.domain;

import java.util.HashSet;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class ActionTokenTest {
    @Test
    void generatesDistinctFullEntropyUrlSafeTokensAndPersistsOnlyDigest() {
        var values = new HashSet<String>();
        for (int index = 0; index < 1000; index++) {
            var token = ActionToken.generate();
            assertThat(token.value()).matches("[A-Za-z0-9_-]{43}");
            assertThat(token.digest()).matches("[a-f0-9]{64}").doesNotContain(token.value());
            assertThat(ActionToken.parse(token.value()).digest()).isEqualTo(token.digest());
            assertThat(token.toString()).doesNotContain(token.value(), token.digest());
            assertThat(values.add(token.value())).isTrue();
        }
    }

    @Test
    void rejectsMalformedAndNonCanonicalEncodingsWithoutEchoingInput() {
        for (String input : new String[] {null, "", "a".repeat(42), "a".repeat(44), "!".repeat(43),
                "A".repeat(42) + "B"}) {
            assertThatIllegalArgumentException().isThrownBy(() -> ActionToken.parse(input))
                    .withMessage("Invalid action token");
        }
    }
}
