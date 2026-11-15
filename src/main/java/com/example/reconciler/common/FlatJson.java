package com.example.reconciler.common;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Minimal JSON for FLAT string maps ({"k":"v"}). Evidence details and audit payloads are flat by design, so a 60-line helper
 * replaces a dependency (and its version drift between Jackson 2 and 3) in the persistence layer.
 */
public final class FlatJson {
    private FlatJson() {}

    public static String write(Map<String, String> map) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            quote(sb, e.getKey());
            sb.append(':');
            quote(sb, e.getValue() == null ? "" : e.getValue());
        }
        return sb.append('}').toString();
    }

    private static void quote(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c)); else sb.append(c);
                }
            }
        }
        sb.append('"');
    }

    /** Parses what write() produces (and any flat object with string values). */
    public static Map<String, String> parse(String json) {
        Map<String, String> out = new LinkedHashMap<>();
        if (json == null) return out;
        int[] pos = {0};
        skipWs(json, pos);
        expect(json, pos, '{');
        skipWs(json, pos);
        if (json.charAt(pos[0]) == '}') return out;
        while (true) {
            skipWs(json, pos);
            String k = readString(json, pos);
            skipWs(json, pos);
            expect(json, pos, ':');
            skipWs(json, pos);
            String v = json.charAt(pos[0]) == '"' ? readString(json, pos) : readBare(json, pos);
            out.put(k, v);
            skipWs(json, pos);
            char c = json.charAt(pos[0]++);
            if (c == '}') return out;
            if (c != ',') throw new IllegalArgumentException("Bad JSON at " + pos[0]);
        }
    }

    private static void skipWs(String s, int[] p) {
        while (p[0] < s.length() && Character.isWhitespace(s.charAt(p[0]))) p[0]++;
    }

    private static void expect(String s, int[] p, char c) {
        if (p[0] >= s.length() || s.charAt(p[0]) != c) throw new IllegalArgumentException("Expected '" + c + "' at " + p[0]);
        p[0]++;
    }

    private static String readBare(String s, int[] p) { // numbers, true/false/null written by the database for JSONB
        int start = p[0];
        while (p[0] < s.length() && ",}".indexOf(s.charAt(p[0])) < 0) p[0]++;
        return s.substring(start, p[0]).trim();
    }

    private static String readString(String s, int[] p) {
        expect(s, p, '"');
        StringBuilder sb = new StringBuilder();
        while (true) {
            char c = s.charAt(p[0]++);
            if (c == '"') return sb.toString();
            if (c == '\\') {
                char n = s.charAt(p[0]++);
                switch (n) {
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'u' -> { sb.append((char) Integer.parseInt(s.substring(p[0], p[0] + 4), 16)); p[0] += 4; }
                    default -> sb.append(n);
                }
            } else {
                sb.append(c);
            }
        }
    }
}
