package org.lyntra.compiler;

import org.lyntra.compiler.LyntraLexer.Token;
import org.lyntra.compiler.LyntraLexer.TokenKind;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Lyntra 1.1 Built-in 24-Bit TrueColor ANSI Syntax Highlighter.
 *
 * Renders `.lyn` source code (including Natural-English 1.1 syntax & annotations) with full
 * IDE-grade syntax colors in terminals, AND renders `#RRGGBB` / `#RRGGBBAA` / Minecraft `§0..§f`
 * color literals in their ACTUAL RGB swatch color!
 */
public final class LyntraSyntaxHighlighter {
    private static final String RESET      = "\u001B[0m";
    private static final String KW_CTRL    = "\u001B[38;2;198;120;221m"; // Purple
    private static final String KW_DECL    = "\u001B[38;2;224;108;117m"; // Crimson
    private static final String TYPE_CLR   = "\u001B[38;2;86;182;194m";  // Cyan
    private static final String ANNOT_CLR  = "\u001B[38;2;229;192;123m"; // Gold
    private static final String NUM_CLR    = "\u001B[38;2;209;154;102m"; // Orange
    private static final String OP_CLR     = "\u001B[38;2;97;175;239m";  // Sky Blue
    private static final String COMMENT    = "\u001B[38;2;127;132;142m"; // Muted Gray
    private static final String STR_CLR    = "\u001B[38;2;152;195;121m"; // Emerald Green
    private static final String IDENT_CLR  = "\u001B[38;2;220;223;228m"; // Soft White

    private static final Set<String> SPOKEN_CONTEXT_CTRL = new HashSet<String>(Arrays.asList(
            "from", "to", "below", "by", "times", "each", "voxel", "column", "section", "chunk",
            "check", "inspect", "case", "default", "into", "give", "back"
    ));
    private static final Set<String> SPOKEN_CONTEXT_DECL = new HashSet<String>(Arrays.asList(
            "gives", "returns", "be", "set", "increase", "decrease", "multiply", "divide", "modulo",
            "is", "isnt", "equals", "does", "equal", "greater", "more", "above", "over",
            "less", "fewer", "under", "at", "least", "most", "than", "exceeds"
    ));

    private static final int[] MC_RGB = {
            0x000000, 0x0000AA, 0x00AA00, 0x00AAAA,
            0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA,
            0x555555, 0x5555FF, 0x55FF55, 0x55FFFF,
            0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF
    };

    private LyntraSyntaxHighlighter() {
    }

    public static String highlightAnsi(String fileName, String source) {
        if (source == null || source.isEmpty()) {
            return "";
        }
        List<Token> tokens;
        try {
            tokens = new LyntraLexer(fileName, source).tokenize();
        } catch (LyntraCompileException ex) {
            return source;
        }
        String[] lines = source.split("\n", -1);
        StringBuilder out = new StringBuilder(source.length() * 2);

        int tokIdx = 0;
        for (int lineNo = 1; lineNo <= lines.length; lineNo++) {
            String rawLine = lines[lineNo - 1];
            int cursor = 0;
            boolean prevWasAt = false;
            while (tokIdx < tokens.size() && tokens.get(tokIdx).line == lineNo) {
                Token t = tokens.get(tokIdx++);
                if (t.kind == TokenKind.NEWLINE || t.kind == TokenKind.EOF) {
                    continue;
                }
                int startCol = Math.max(0, t.col - 1);
                if (startCol > cursor && startCol <= rawLine.length()) {
                    out.append(rawLine, cursor, startCol);
                }
                int endCol;
                if (t.kind == TokenKind.STRING_LIT) {
                    char quote = startCol < rawLine.length() ? rawLine.charAt(startCol) : '"';
                    int p = Math.min(rawLine.length(), startCol + 1);
                    while (p < rawLine.length()) {
                        char ch = rawLine.charAt(p++);
                        if (ch == '\\' && p < rawLine.length()) { p++; continue; }
                        if (ch == quote) break;
                    }
                    endCol = p;
                } else {
                    endCol = Math.min(rawLine.length(), startCol + t.text.length());
                }
                String lexeme = rawLine.substring(Math.min(startCol, rawLine.length()), endCol);
                out.append(colorizeToken(t, lexeme, prevWasAt));
                prevWasAt = (t.kind == TokenKind.AT);
                cursor = endCol;
            }
            if (cursor < rawLine.length()) {
                String tail = rawLine.substring(cursor);
                if (tail.trim().startsWith("#") || tail.trim().startsWith("//") || tail.trim().startsWith("/*")) {
                    out.append(COMMENT).append(tail).append(RESET);
                } else {
                    out.append(tail);
                }
            }
            if (lineNo < lines.length) {
                out.append('\n');
            }
        }
        return out.toString();
    }

    private static String colorizeToken(Token t, String lexeme, boolean prevWasAt) {
        if (prevWasAt && t.kind == TokenKind.IDENT) {
            return ANNOT_CLR + lexeme + RESET;
        }
        switch (t.kind) {
            case COLOR_LIT:
                return formatTrueColorLiteral(lexeme);
            case STRING_LIT:
                return STR_CLR + lexeme + RESET;
            case IF: case UNLESS: case ELIF: case ELSE: case THEN:
            case FOR: case REPEAT: case FOR_SECTION: case FOR_CHUNK:
            case IN: case RANGE: case WHILE: case UNTIL: case MATCH:
            case RETURN: case BREAK: case CONTINUE: case DEFER: case GO:
                return KW_CTRL + lexeme + RESET;
            case MODULE: case PUB: case FN: case STRUCT: case ENUM: case CONST:
            case LET: case VAR: case MUT: case OWN: case READONLY: case WRITABLE:
            case MOVE: case UNSAFE: case SIZEOF: case OFFSETOF:
            case AND: case OR: case NOT:
                return KW_DECL + lexeme + RESET;
            case TYPE_I8: case TYPE_I16: case TYPE_I32: case TYPE_I64:
            case TYPE_F32: case TYPE_F64: case TYPE_BOOL: case TYPE_PTR:
            case TYPE_COLOR: case TYPE_STR: case TYPE_VOID:
                return TYPE_CLR + lexeme + RESET;
            case AT:
                return ANNOT_CLR + lexeme + RESET;
            case INT_LIT: case FLOAT_LIT: case TRUE: case FALSE:
                return NUM_CLR + lexeme + RESET;
            case PIPE_GT: case FAT_ARROW: case ARROW: case WALRUS: case DOTDOT: case DOTDOT_EQ:
                return OP_CLR + lexeme + RESET;
            case IDENT:
                if (SPOKEN_CONTEXT_CTRL.contains(lexeme)) return KW_CTRL + lexeme + RESET;
                if (SPOKEN_CONTEXT_DECL.contains(lexeme)) return KW_DECL + lexeme + RESET;
                return IDENT_CLR + lexeme + RESET;
            default:
                return lexeme;
        }
    }

    private static String formatTrueColorLiteral(String lit) {
        int r = 255, g = 255, b = 255;
        if (lit.startsWith("\u00A7") && lit.length() == 2) {
            int idx = Character.digit(lit.charAt(1), 16) & 15;
            int rgb = MC_RGB[idx];
            r = (rgb >>> 16) & 255;
            g = (rgb >>> 8) & 255;
            b = rgb & 255;
        } else if (lit.startsWith("#") && (lit.length() == 7 || lit.length() == 9)) {
            r = Integer.parseInt(lit.substring(1, 3), 16);
            g = Integer.parseInt(lit.substring(3, 5), 16);
            b = Integer.parseInt(lit.substring(5, 7), 16);
        }
        return "\u001B[38;2;" + r + ";" + g + ";" + b + "m" + lit + RESET;
    }
}
