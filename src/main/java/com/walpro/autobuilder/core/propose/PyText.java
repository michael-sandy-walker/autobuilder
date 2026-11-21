package com.walpro.autobuilder.core.propose;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * T4-FC: the text forms the measured drafter's digest was written in (the script {@code t4ez_draft_tickets.py}), so
 * that the digest built here reads exactly as the one the drafter was measured on: whitespace-collapsing cuts,
 * JSON as Python's {@code json.dumps} prints it, and a list of strings as Python prints it.
 */
final class PyText {

    private PyText() {
    }

    private static final Pattern SPACE = Pattern.compile("(?U)\\s+");

    /** Whitespace collapsed, stripped, and cut at {@code n} characters with " ..." when longer. */
    static String cut(Object s, int n) {
        String t = SPACE.matcher(s == null ? "" : s instanceof JsonNode j ? text(j) : String.valueOf(s)).replaceAll(" ").strip();
        return t.length() <= n ? t : t.substring(0, n) + " ...";
    }

    /** A node as the script's {@code str()} saw it: a string's text, null as empty, anything else as JSON. */
    static String text(JsonNode n) {
        if (n == null || n.isNull() || n.isMissingNode()) return "";
        return n.isTextual() ? n.asText() : json(n);
    }

    /** As Python's {@code str()} of a value read from JSON: None, True/False, numbers, text. */
    static String str(JsonNode n) {
        if (n == null || n.isNull() || n.isMissingNode()) return "None";
        if (n.isBoolean()) return n.asBoolean() ? "True" : "False";
        if (n.isTextual()) return n.asText();
        return json(n);
    }

    /** As Python's {@code json.dumps(x)} with its defaults: ", " and ": " separators, non-ASCII escaped. */
    static String json(JsonNode n) {
        StringBuilder sb = new StringBuilder();
        json(n, sb);
        return sb.toString();
    }

    private static void json(JsonNode n, StringBuilder sb) {
        if (n == null || n.isNull() || n.isMissingNode()) {
            sb.append("null");
        } else if (n.isObject()) {
            sb.append('{');
            boolean first = true;
            for (Iterator<Map.Entry<String, JsonNode>> it = n.fields(); it.hasNext(); ) {
                Map.Entry<String, JsonNode> e = it.next();
                if (!first) sb.append(", ");
                first = false;
                quote(e.getKey(), sb);
                sb.append(": ");
                json(e.getValue(), sb);
            }
            sb.append('}');
        } else if (n.isArray()) {
            sb.append('[');
            for (int i = 0; i < n.size(); i++) {
                if (i > 0) sb.append(", ");
                json(n.get(i), sb);
            }
            sb.append(']');
        } else if (n.isTextual()) {
            quote(n.asText(), sb);
        } else if (n.isBoolean()) {
            sb.append(n.asBoolean());
        } else if (n.isIntegralNumber()) {
            sb.append(n.bigIntegerValue());
        } else {
            sb.append(pyFloat(n.doubleValue()));
        }
    }

    /** Python's float repr for the common cases: shortest round-trip digits, exponent written as Python writes it. */
    static String pyFloat(double d) {
        if (Double.isNaN(d)) return "NaN";
        if (Double.isInfinite(d)) return d > 0 ? "Infinity" : "-Infinity";
        String s = Double.toString(d);
        int e = s.indexOf('E');
        if (e < 0) return s;
        String mant = s.substring(0, e);
        int exp = Integer.parseInt(s.substring(e + 1));
        if (exp >= -4 && exp < 16) {
            String plain = new java.math.BigDecimal(s).stripTrailingZeros().toPlainString();
            return plain.contains(".") ? plain : plain + ".0";
        }
        if (mant.endsWith(".0")) mant = mant.substring(0, mant.length() - 2);
        return mant + "e" + (exp < 0 ? "-" : "+") + (Math.abs(exp) < 10 ? "0" : "") + Math.abs(exp);
    }

    private static void quote(String s, StringBuilder sb) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20 || c > 0x7e) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        sb.append('"');
    }

    /** As Python prints a list of strings: {@code ['a', "it's"]}. */
    static String list(List<String> items) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(repr(items.get(i)));
        }
        return sb.append(']').toString();
    }

    /** Python's {@code repr()} of a string. */
    static String repr(String s) {
        char q = s.indexOf('\'') >= 0 && s.indexOf('"') < 0 ? '"' : '\'';
        StringBuilder sb = new StringBuilder().append(q);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == q || c == '\\') sb.append('\\').append(c);
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else if (c == '\t') sb.append("\\t");
            else if (c < 0x20 || c == 0x7f) sb.append(String.format("\\x%02x", (int) c));
            else sb.append(c);
        }
        return sb.append(q).toString();
    }
}
