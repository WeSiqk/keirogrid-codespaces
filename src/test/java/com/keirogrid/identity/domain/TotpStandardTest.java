package com.keirogrid.identity.domain;

import com.eatthepath.otp.TimeBasedOneTimePasswordGenerator;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class TotpStandardTest {
    @Test
    void libraryAndJcaProviderMatchRfc6238Sha1Vector() throws Exception {
        var generator=new TimeBasedOneTimePasswordGenerator(Duration.ofSeconds(30),8,"HmacSHA1");
        var key=new SecretKeySpec("12345678901234567890".getBytes(StandardCharsets.US_ASCII),generator.getAlgorithm());
        assertThat(generator.generateOneTimePassword(key,Instant.ofEpochSecond(59))).isEqualTo(94287082);
        assertThat(generator.validateOneTimePassword(key,Instant.ofEpochSecond(59),"94287082")).isTrue();
        assertThat(generator.validateOneTimePassword(key,Instant.ofEpochSecond(59),"94287083")).isFalse();
    }
}
