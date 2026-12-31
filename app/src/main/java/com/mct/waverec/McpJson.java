package com.mct.waverec;

import java.util.List;
import java.util.Map;

/**
 * Minimal JSON writer for MCP payloads (pure Java, no Android deps,
 * so the desktop JVM tests can exercise it). Values may be Map,
 * List, String, Number, Boolean, null, or {@link Raw} for a
 * pre-serialised fragment such as a tool inputSchema.
 */
public final class McpJson {

    /** Pre-serialised JSON fragment, written verbatim. */
    public static final class Raw {
        public final String json;
        public Raw(String json) { this.json = json; }
    }

    private McpJson() {}

    public static String write(Object value) {
        StringBuilder sb = new StringBuilder();
        writeInto(sb, value);
        return sb.toString();
    }

    private static void writeInto(StringBuilder sb, Object value) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof Raw) {
            sb.append(((Raw) value).json);
        } else if (value instanceof String) {
            sb.append(ProjectStore.quote((String) value));
        } else if (value instanceof Boolean) {
            sb.append(value);
        } else if (value instanceof Number) {
            double d = ((Number) value).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) {
                sb.append("null");
            } else if (value instanceof Integer || value instanceof Long) {
                sb.append(value);
            } else if (d == Math.rint(d) && Math.abs(d) < 1e15) {
                sb.append((long) d);
            } else {
                sb.append(String.format(java.util.Locale.US, "%.4f", d)
                        .replaceAll("0+$", "").replaceAll("\\.$", ""));
            }
        } else if (value instanceof Map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) value).entrySet()) {
                if (!first) sb.append(',');
                first = false;
                sb.append(ProjectStore.quote(String.valueOf(e.getKey())));
                sb.append(':');
                writeInto(sb, e.getValue());
            }
            sb.append('}');
        } else if (value instanceof List) {
            sb.append('[');
            boolean first = true;
            for (Object item : (List<?>) value) {
                if (!first) sb.append(',');
                first = false;
                writeInto(sb, item);
            }
            sb.append(']');
        } else {
            sb.append(ProjectStore.quote(String.valueOf(value)));
        }
    }

    // ---- typed argument accessors (tool args come from JsonParser) ----

    @SuppressWarnings("unchecked")
    public static Map<String, Object> asMap(Object value) {
        return value instanceof Map ? (Map<String, Object>) value : null;
    }

    public static String str(Map<String, Object> args, String key,
                             String fallback) {
        Object v = args == null ? null : args.get(key);
        return v instanceof String ? (String) v : fallback;
    }

    public static double num(Map<String, Object> args, String key,
                             double fallback) {
        Object v = args == null ? null : args.get(key);
        return v instanceof Number ? ((Number) v).doubleValue() : fallback;
    }

    public static boolean has(Map<String, Object> args, String key) {
        return args != null && args.get(key) != null;
    }

    public static boolean bool(Map<String, Object> args, String key,
                               boolean fallback) {
        Object v = args == null ? null : args.get(key);
        return v instanceof Boolean ? (Boolean) v : fallback;
    }

    public static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /** Round to 2 decimals for stable, readable tool output. */
    public static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
