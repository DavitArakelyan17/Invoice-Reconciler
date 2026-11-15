package com.example.reconciler.common;

import static org.junit.jupiter.api.Assertions.*;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FlatJsonTest {
    @Test
    void roundTripWithEscapes() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("payer", "ACME \"Ltd\" \\ co");
        m.put("note", "line1\nline2\ttab");
        m.put("empty", "");
        m.put("unicode", "Müller – ß");
        assertEquals(m, FlatJson.parse(FlatJson.write(m)));
    }

    @Test
    void parsesDatabaseStyleJsonb() {
        Map<String, String> m = FlatJson.parse("{\"a\": \"x\", \"n\": 5, \"t\": true}");
        assertEquals("x", m.get("a"));
        assertEquals("5", m.get("n"));
        assertEquals("true", m.get("t"));
    }

    @Test
    void emptyObject() {
        assertTrue(FlatJson.parse("{}").isEmpty());
        assertEquals("{}", FlatJson.write(Map.of()));
    }
}
