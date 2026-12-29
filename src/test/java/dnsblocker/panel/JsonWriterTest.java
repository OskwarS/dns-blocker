package dnsblocker.panel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JsonWriterTest {

    @Test
    void writesNestedValues() {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("count", 5L);
        value.put("active", true);
        value.put("items", List.of("a", 1));
        value.put("empty", List.of());
        value.put("nothing", null);

        assertEquals("{\"count\":5,\"active\":true,\"items\":[\"a\",1],\"empty\":[],\"nothing\":null}",
                JsonWriter.write(value));
    }

    @Test
    void escapesCharactersThatCouldEndText() {
        assertEquals("\"a\\\"b\\\\c\\u000a\\u0000ż\"", JsonWriter.write("a\"b\\c\n\0ż"));
    }

    @Test
    void refusesUnknownTypes() {
        assertThrows(IllegalArgumentException.class, () -> JsonWriter.write(new Object()));
    }
}
