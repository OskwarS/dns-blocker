package dnsblocker.panel;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Zapisuje mapy, listy, teksty, liczby i wartości logiczne jako JSON. */
final class JsonWriter {
    private JsonWriter() {
    }

    static String write(Object value) {
        return switch (value) {
            case null -> "null";
            case String text -> quote(text);
            case Number number -> number.toString();
            case Boolean bool -> bool.toString();
            case List<?> list -> list.stream().map(JsonWriter::write).collect(Collectors.joining(",", "[", "]"));
            case Map<?, ?> map -> map.entrySet().stream()
                    .map(entry -> quote(entry.getKey().toString()) + ":" + write(entry.getValue()))
                    .collect(Collectors.joining(",", "{", "}"));
            default -> throw new IllegalArgumentException("Nieobsługiwany typ: " + value.getClass());
        };
    }

    private static String quote(String text) {
        StringBuilder result = new StringBuilder(text.length() + 2).append('"');
        for (char c : text.toCharArray()) {
            if (c == '"' || c == '\\') {
                result.append('\\').append(c);
            } else if (c < 0x20) {
                result.append("\\u%04x".formatted((int) c));
            } else {
                result.append(c);
            }
        }
        return result.append('"').toString();
    }
}
