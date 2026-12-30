package org.lyntra.compiler;

/**
 * Canonical source formatter for Lyntra 1.0 (`lyntra fmt`).
 * Normalizes indentation (4 spaces), trims trailing whitespace, and preserves comments & color literals.
 */
public final class LyntraFormatter {
    private LyntraFormatter() {
    }

    public static String format(String source) {
        if (source == null || source.isEmpty()) {
            return "";
        }
        String normalized = source.replace("\r\n", "\n").replace("\r", "\n");
        String[] lines = normalized.split("\n", -1);
        StringBuilder out = new StringBuilder(normalized.length() + 64);
        int indent = 0;
        boolean prevBlank = false;

        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (trimmed.isEmpty()) {
                if (!prevBlank && out.length() > 0) {
                    out.append('\n');
                }
                prevBlank = true;
                continue;
            }
            prevBlank = false;

            int leadingClose = countLeadingChar(trimmed, '}');
            int effectiveIndent = Math.max(0, indent - leadingClose);

            for (int s = 0; s < effectiveIndent * 4; s++) {
                out.append(' ');
            }
            out.append(trimmed).append('\n');

            int delta = countBraceDelta(trimmed);
            indent = Math.max(0, indent + delta);
        }
        return out.toString();
    }

    private static int countLeadingChar(String s, char target) {
        int c = 0;
        while (c < s.length() && s.charAt(c) == target) c++;
        return c;
    }

    private static int countBraceDelta(String line) {
        int delta = 0;
        boolean inStr = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inStr) {
                if (c == '\\' && i + 1 < line.length()) { i++; continue; }
                if (c == '"') inStr = false;
                continue;
            }
            if (c == '"') { inStr = true; continue; }
            if (c == '/' && i + 1 < line.length() && line.charAt(i + 1) == '/') break;
            if (c == '#' && !isHexColorAt(line, i)) break;
            if (c == '{') delta++;
            else if (c == '}') delta--;
        }
        return delta;
    }

    private static boolean isHexColorAt(String s, int pos) {
        int hex = 0;
        while (pos + 1 + hex < s.length()) {
            char ch = s.charAt(pos + 1 + hex);
            if ((ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f') || (ch >= 'A' && ch <= 'F')) hex++;
            else break;
        }
        return hex == 6 || hex == 8;
    }
}
