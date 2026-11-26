package com.keirogrid.platform.security;

import java.nio.charset.StandardCharsets;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.SerializationException;

/** Primitive session attributes and a bounded Spring Session event map; no object deserialization. */
public final class SessionValueSerializer implements RedisSerializer<Object> {
    private static final int MAX_BYTES = 65536;

    @Override
    public byte[] serialize(Object value) {
        if (value == null) {
            return new byte[0];
        }
        if (value instanceof Map<?, ?> map) {
            return serializeEvent(map);
        }
        String encoded = switch (value) {
            case String s -> "s:" + s;
            case Long n -> "l:" + n;
            case Integer n -> "i:" + n;
            case Boolean b -> "b:" + b;
            default -> throw new SerializationException("Unsupported session value type");
        };
        byte[] bytes = encoded.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) {
            throw new SerializationException("Session value is too large");
        }
        return bytes;
    }

    @Override
    public Object deserialize(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        if (bytes.length > MAX_BYTES || bytes.length < 2 || bytes[1] != ':') {
            throw new SerializationException("Invalid session value");
        }
        if (bytes[0] == 'm') {
            return deserializeEvent(bytes);
        }
        String value = new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_8);
        try {
            return switch (bytes[0]) {
                case 's' -> value;
                case 'l' -> Long.valueOf(value);
                case 'i' -> Integer.valueOf(value);
                case 'b' -> {
                    if (!"true".equals(value) && !"false".equals(value)) {
                        throw new IllegalArgumentException();
                    }
                    yield Boolean.valueOf(value);
                }
                default -> throw new IllegalArgumentException();
            };
        } catch (IllegalArgumentException ex) {
            throw new SerializationException("Invalid session value");
        }
    }

    private byte[] serializeEvent(Map<?, ?> map) {
        if (map.size() > 32) {
            throw new SerializationException("Invalid session event");
        }
        try {
            var buffer = new ByteArrayOutputStream();
            var output = new DataOutputStream(buffer);
            output.writeByte('m');
            output.writeByte(':');
            output.writeInt(map.size());
            for (var entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key) || !validEventField(key, entry.getValue())
                        || entry.getValue() instanceof Map<?, ?>) {
                    throw new SerializationException("Invalid session event");
                }
                byte[] value = serialize(entry.getValue());
                output.writeUTF(key);
                output.writeInt(value.length);
                output.write(value);
                if (buffer.size() > MAX_BYTES) {
                    throw new SerializationException("Session event is too large");
                }
            }
            return buffer.toByteArray();
        } catch (IOException ex) {
            throw new SerializationException("Invalid session event");
        }
    }

    private Map<String, Object> deserializeEvent(byte[] bytes) {
        try (var input = new DataInputStream(new ByteArrayInputStream(bytes, 2, bytes.length - 2))) {
            int count = input.readInt();
            if (count < 0 || count > 32) {
                throw new SerializationException("Invalid session event");
            }
            var result = new LinkedHashMap<String, Object>();
            for (int index = 0; index < count; index++) {
                String key = input.readUTF();
                int length = input.readInt();
                if (length < 0 || length > input.available()) {
                    throw new SerializationException("Invalid session event");
                }
                byte[] encoded = input.readNBytes(length);
                if (length > 0 && encoded[0] == 'm') {
                    throw new SerializationException("Nested session events are forbidden");
                }
                Object value = deserialize(encoded);
                if (result.containsKey(key) || !validEventField(key, value)) {
                    throw new SerializationException("Invalid session event");
                }
                result.put(key, value);
            }
            if (input.available() != 0) {
                throw new SerializationException("Invalid session event");
            }
            return result;
        } catch (IOException ex) {
            throw new SerializationException("Invalid session event");
        }
    }

    private static boolean validEventField(String key, Object value) {
        return switch (key) {
            case "creationTime", "lastAccessedTime" -> value instanceof Long;
            case "maxInactiveInterval" -> value instanceof Integer;
            default -> key.matches("sessionAttr:[A-Za-z0-9._-]{1,160}")
                    && (value == null || value instanceof String || value instanceof Long
                    || value instanceof Integer || value instanceof Boolean);
        };
    }
}
