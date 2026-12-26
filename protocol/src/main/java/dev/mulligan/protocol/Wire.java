package dev.mulligan.protocol;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns protocol messages into JSON text and back.
 *
 * <p>Works on what the protocol is made of and nothing else: records, enums, strings,
 * numbers, booleans, lists, and maps with string keys. A value whose declared type is a
 * sealed interface carries its record name under {@code "@"} so the reader knows which
 * shape to build. Unknown fields are ignored and missing ones take their zero value, so a
 * newer peer can add fields without breaking an older one.
 *
 * <p>No dependencies, so the protocol module stays buildable anywhere. Input is never
 * trusted: nesting depth and text size are bounded.
 */
public final class Wire {
    private Wire() {}

    private static final int MAX_DEPTH = 40;

    public static String encode(Object message) {
        StringBuilder sb = new StringBuilder(256);
        write(sb, message, true);
        return sb.toString();
    }

    /** @param type the declared type, for example {@code HostMessage.class} */
    public static <T> T decode(String json, Class<T> type) {
        if (json.length() > Protocol.MAX_FRAME_BYTES) throw new IllegalArgumentException("message too large");
        Parser p = new Parser(json);
        Object tree = p.value(0);
        p.end();
        return type.cast(build(tree, type));
    }

    // ---- writing ----------------------------------------------------------------------------

    private static void write(StringBuilder sb, Object v, boolean tagged) {
        if (v == null) { sb.append("null"); return; }
        if (v instanceof String s) { string(sb, s); return; }
        if (v instanceof Number || v instanceof Boolean) { sb.append(v); return; }
        if (v instanceof Enum<?> e) { string(sb, e.name()); return; }
        if (v instanceof List<?> l) {
            sb.append('[');
            for (int i = 0; i < l.size(); i++) { if (i > 0) sb.append(','); write(sb, l.get(i), true); }
            sb.append(']');
            return;
        }
        if (v instanceof Map<?, ?> m) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                string(sb, String.valueOf(e.getKey()));
                sb.append(':');
                write(sb, e.getValue(), true);
            }
            sb.append('}');
            return;
        }
        if (v instanceof Record r) {
            sb.append('{');
            boolean first = true;
            if (tagged) { sb.append("\"@\":"); string(sb, r.getClass().getSimpleName()); first = false; }
            try {
                for (RecordComponent c : r.getClass().getRecordComponents()) {
                    Object field = c.getAccessor().invoke(r);
                    if (field == null) continue;
                    if (!first) sb.append(',');
                    first = false;
                    string(sb, c.getName());
                    sb.append(':');
                    write(sb, field, true);
                }
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
            sb.append('}');
            return;
        }
        throw new IllegalArgumentException("cannot encode " + v.getClass());
    }

    private static void string(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> { if (c < 0x20) sb.append(String.format("\\u%04x", (int) c)); else sb.append(c); }
            }
        }
        sb.append('"');
    }

    // ---- reading: text to a plain tree, then tree to typed values -----------------------------

    private static final class Parser {
        private final String s;
        private int i;
        Parser(String s) { this.s = s; }

        void end() { ws(); if (i != s.length()) throw err("trailing text"); }
        private IllegalArgumentException err(String what) { return new IllegalArgumentException("bad message: " + what + " at " + i); }
        private void ws() { while (i < s.length() && s.charAt(i) <= ' ') i++; }

        Object value(int depth) {
            if (depth > MAX_DEPTH) throw err("nested too deeply");
            ws();
            if (i >= s.length()) throw err("unexpected end");
            char c = s.charAt(i);
            if (c == '{') {
                i++;
                Map<String, Object> m = new LinkedHashMap<>();
                ws();
                if (s.charAt(i) == '}') { i++; return m; }
                while (true) {
                    ws();
                    String k = str();
                    ws();
                    if (s.charAt(i++) != ':') throw err("expected :");
                    m.put(k, value(depth + 1));
                    ws();
                    char d = s.charAt(i++);
                    if (d == '}') return m;
                    if (d != ',') throw err("expected , or }");
                }
            }
            if (c == '[') {
                i++;
                List<Object> l = new ArrayList<>();
                ws();
                if (s.charAt(i) == ']') { i++; return l; }
                while (true) {
                    l.add(value(depth + 1));
                    ws();
                    char d = s.charAt(i++);
                    if (d == ']') return l;
                    if (d != ',') throw err("expected , or ]");
                }
            }
            if (c == '"') return str();
            if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
            if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
            if (s.startsWith("null", i)) { i += 4; return null; }
            int from = i;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
            if (from == i) throw err("unexpected character");
            String n = s.substring(from, i);
            return n.contains(".") || n.contains("e") || n.contains("E") ? (Object) Double.parseDouble(n) : (Object) Long.parseLong(n);
        }

        private String str() {
            if (s.charAt(i) != '"') throw err("expected string");
            i++;
            StringBuilder sb = new StringBuilder();
            while (true) {
                if (i >= s.length()) throw err("unterminated string");
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c != '\\') { sb.append(c); continue; }
                char e = s.charAt(i++);
                switch (e) {
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'u' -> { sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; }
                    default -> sb.append(e);
                }
            }
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object build(Object tree, Type type) {
        Class<?> raw = type instanceof ParameterizedType pt ? (Class<?>) pt.getRawType() : type instanceof Class<?> c ? c : Object.class;
        if (tree == null) return zero(raw);
        if (raw == String.class) return String.valueOf(tree);
        if (raw == int.class || raw == Integer.class) return ((Number) tree).intValue();
        if (raw == long.class || raw == Long.class) return ((Number) tree).longValue();
        if (raw == double.class || raw == Double.class) return ((Number) tree).doubleValue();
        if (raw == float.class || raw == Float.class) return ((Number) tree).floatValue();
        if (raw == boolean.class || raw == Boolean.class) return (Boolean) tree;
        if (raw.isEnum()) return Enum.valueOf((Class<Enum>) raw, (String) tree);
        if (raw == List.class) {
            Type item = type instanceof ParameterizedType pt ? pt.getActualTypeArguments()[0] : Object.class;
            List<Object> out = new ArrayList<>();
            for (Object o : (List<Object>) tree) out.add(build(o, item));
            return List.copyOf(out);
        }
        if (raw == Map.class) {
            Type item = type instanceof ParameterizedType pt ? pt.getActualTypeArguments()[1] : Object.class;
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : ((Map<String, Object>) tree).entrySet()) out.put(e.getKey(), build(e.getValue(), item));
            return java.util.Collections.unmodifiableMap(out);
        }
        if (raw == Object.class) return tree;
        Map<String, Object> obj = (Map<String, Object>) tree;
        Class<?> target = raw;
        if (raw.isInterface()) {
            if (!raw.isSealed()) throw new IllegalArgumentException("cannot decode " + raw);
            Object tag = obj.get("@");
            target = null;
            for (Class<?> sub : raw.getPermittedSubclasses()) if (sub.getSimpleName().equals(tag)) target = sub;
            if (target == null) throw new IllegalArgumentException("unknown message kind " + tag);
        }
        if (!target.isRecord()) throw new IllegalArgumentException("cannot decode " + target);
        RecordComponent[] comps = target.getRecordComponents();
        Object[] args = new Object[comps.length];
        Class<?>[] types = new Class<?>[comps.length];
        for (int k = 0; k < comps.length; k++) {
            types[k] = comps[k].getType();
            Object field = obj.get(comps[k].getName());
            args[k] = field == null ? zero(types[k]) : build(field, comps[k].getGenericType());
        }
        try {
            var ctor = target.getDeclaredConstructor(types);
            ctor.setAccessible(true);
            return ctor.newInstance(args);
        } catch (ReflectiveOperationException e) {
            throw new IllegalArgumentException("cannot build " + target.getSimpleName(), e);
        }
    }

    private static Object zero(Class<?> c) {
        if (c == int.class) return 0;
        if (c == long.class) return 0L;
        if (c == boolean.class) return false;
        if (c == double.class) return 0d;
        if (c == float.class) return 0f;
        if (c == List.class) return List.of();
        if (c == Map.class) return Map.of();
        return null;
    }
}
