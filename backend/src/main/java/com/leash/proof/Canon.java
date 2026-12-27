package com.leash.proof;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Canonical JSON: one value, exactly one string of bytes. The browser signs these bytes and the server checks them, so
 * both must write a mandate down identically or no signature would ever verify.
 *
 * <p>This is RFC 8785 (JCS) with numbers restricted to integers JavaScript can hold exactly. Leash's money is already
 * in minor units, and leaving out fractions leaves out the one part of JCS that is hard to get the same in two
 * languages. The TypeScript twin is frontend/src/proof/canon.ts; both are tested against testdata/proof-fixture.json,
 * which a third implementation in Python wrote.
 */
public final class Canon {
    private Canon() {}

    /** 2^53 - 1. Above this a browser silently rounds, so the two sides would hash different amounts. */
    public static final long MAX_INT = 9_007_199_254_740_991L;

    /** @param v null, Boolean, Integer, Long, String, List or Map with string keys. Anything else is refused. */
    public static String of(Object v) {
        StringBuilder out = new StringBuilder();
        write(v, out);
        return out.toString();
    }

    private static void write(Object v, StringBuilder out) {
        switch (v) {
            case null -> out.append("null");
            case Boolean b -> out.append(b);
            case Integer i -> out.append(i.intValue());
            case Long n -> {
                if (n > MAX_INT || n < -MAX_INT) throw new IllegalArgumentException("Integer out of range: " + n);
                out.append(n.longValue());
            }
            case String s -> string(s, out);
            case List<?> list -> {
                out.append('[');
                String comma = "";
                for (Object x : list) {
                    out.append(comma);
                    write(x, out);
                    comma = ",";
                }
                out.append(']');
            }
            case Map<?, ?> map -> {
                // String.compareTo orders by UTF-16 code unit, which is the order RFC 8785 asks for.
                var sorted = new TreeMap<String, Object>();
                map.forEach((k, x) -> sorted.put((String) k, x));
                out.append('{');
                String comma = "";
                for (var e : sorted.entrySet()) {
                    out.append(comma);
                    string(e.getKey(), out);
                    out.append(':');
                    write(e.getValue(), out);
                    comma = ",";
                }
                out.append('}');
            }
            default -> throw new IllegalArgumentException(v.getClass().getSimpleName() + " isn't allowed in canonical JSON");
        }
    }

    private static void string(String s, StringBuilder out) {
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\t' -> out.append("\\t");
                case '\n' -> out.append("\\n");
                case '\f' -> out.append("\\f");
                case '\r' -> out.append("\\r");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else if (Character.isSurrogate(c)) {
                        // Half an emoji has no UTF-8 form. Encoders replace it with "?", and then two different
                        // strings would share one hash.
                        if (!Character.isHighSurrogate(c) || i + 1 == s.length() || !Character.isLowSurrogate(s.charAt(i + 1))) {
                            throw new IllegalArgumentException("Unpaired surrogate in text");
                        }
                        out.append(c).append(s.charAt(++i));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    /**
     * Makes text safe for {@link #of} by replacing half-characters with U+FFFD. Receipts quote agents and web pages,
     * and one broken character from either must not be able to stop a decision being recorded.
     */
    public static String repair(String s) {
        if (s == null) return null;
        StringBuilder out = new StringBuilder(s.length());
        s.codePoints().forEach(cp -> out.appendCodePoint(cp >= 0xD800 && cp <= 0xDFFF ? 0xFFFD : cp));
        return out.toString();
    }
}
