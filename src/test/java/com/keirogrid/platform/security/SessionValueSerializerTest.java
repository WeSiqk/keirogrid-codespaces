package com.keirogrid.platform.security;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.serializer.SerializationException;
import static org.assertj.core.api.Assertions.*;

class SessionValueSerializerTest {
    private final SessionValueSerializer serializer = new SessionValueSerializer();

    @Test
    void roundTripsExplicitPrimitiveSchema() {
        for (Object value : new Object[] {"русский текст", "", 5, 10L, true, false}) {
            assertThat(serializer.deserialize(serializer.serialize(value))).isEqualTo(value);
        }
        assertThat(serializer.deserialize(serializer.serialize(null))).isNull();
    }

    @Test
    void rejectsObjectsAndPolymorphicPayloads() {
        assertThatExceptionOfType(SerializationException.class).isThrownBy(() -> serializer.serialize(Map.of("@class", "java.lang.ProcessBuilder")));
        assertThatExceptionOfType(SerializationException.class).isThrownBy(() -> serializer.deserialize("{\"@class\":\"java.lang.Runtime\"}".getBytes(StandardCharsets.UTF_8)));
        assertThatExceptionOfType(SerializationException.class).isThrownBy(() -> serializer.deserialize("b:not-a-boolean".getBytes(StandardCharsets.UTF_8)));
        assertThatExceptionOfType(SerializationException.class).isThrownBy(() -> serializer.deserialize("l:not-a-number".getBytes(StandardCharsets.UTF_8)));
        assertThatExceptionOfType(SerializationException.class).isThrownBy(() -> serializer.deserialize(new byte[] {(byte) 0xac, (byte) 0xed, 0, 5}));
    }

    @Test
    void supportsBoundedCreationEventsWithoutAllowingObjectGraphs() {
        var event = Map.of("creationTime", 100L, "lastAccessedTime", 101L, "maxInactiveInterval", 1800,
                "sessionAttr:userId", "test-user", "sessionAttr:mfaComplete", false);
        assertThat(serializer.deserialize(serializer.serialize(event))).isEqualTo(event);
        assertThatExceptionOfType(SerializationException.class).isThrownBy(() -> serializer.serialize(
                Map.of("sessionAttr:nested", Map.of("sessionAttr:userId", "user"))));
        assertThatExceptionOfType(SerializationException.class).isThrownBy(() -> serializer.serialize(
                Map.of("creationTime", "wrong-type")));
        assertThatExceptionOfType(SerializationException.class).isThrownBy(() -> serializer.serialize(
                Map.of("sessionAttr:context", new Object())));
        byte[] encoded = serializer.serialize(event);
        assertThatExceptionOfType(SerializationException.class).isThrownBy(() -> serializer.deserialize(
                java.util.Arrays.copyOf(encoded, encoded.length - 1)));
        assertThatExceptionOfType(SerializationException.class).isThrownBy(() -> serializer.deserialize(
                java.util.Arrays.copyOf(encoded, encoded.length + 1)));
        assertThatExceptionOfType(SerializationException.class).isThrownBy(() -> serializer.deserialize(
                new byte[] {'m', ':', 127, -1, -1, -1}));
    }

    @Test
    void boundsBothSerializationAndDeserialization() {
        assertThatExceptionOfType(SerializationException.class).isThrownBy(() -> serializer.serialize("x".repeat(65537)));
        assertThatExceptionOfType(SerializationException.class).isThrownBy(() -> serializer.deserialize(new byte[65537]));
    }
}
