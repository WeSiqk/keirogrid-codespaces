package com.keirogrid.platform.web;

import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class DisplayTimeTest {
    @Test
    void profileZoneChangesDisplayedDateAndHandlesDaylightSaving() {
        var display = new DisplayTimeAdvice.DisplayTime(ZoneId.of("America/New_York"));
        assertThat(display.format(Instant.parse("2026-01-01T02:00:00Z")))
                .isEqualTo("31.12.2025 21:00:00 -05:00");
        assertThat(display.format(Instant.parse("2026-03-08T06:59:59Z")))
                .isEqualTo("08.03.2026 01:59:59 -05:00");
        assertThat(display.format(Instant.parse("2026-03-08T07:00:00Z")))
                .isEqualTo("08.03.2026 03:00:00 -04:00");
    }
}
