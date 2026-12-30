package org.lyntra.compiler;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Lyntra 1.0 ("JVM-Breaker Edition") Lexer — Java + Python + Rust + Go Fusion.
 *
 * Supports:
 *  - Java   : module/package names, pub visibility, verified Java 8+ JVM .class target
 *  - Python : zero semicolons, def, elif, and/or/not, range(a,b,step), a if c else b, True/False, # comments
 *  - Rust   : fn, struct, enum, unsafe, let, mut, own, move, &/&mut borrows, match, =>, ->, .., ..=,
 *             i8/i16/i32/i64/f32/f64/bool/ptr, sizeof/offsetof, 0x/0b literals, @native/@simd/@unroll/@bounds_unchecked
 *  - Go     : := walrus type inference, defer LIFO finalizers, go concurrent spawn, // comments
 */
public final class LyntraLexer {
    public enum TokenKind {
        // Keywords
        MODULE, CONST, STRUCT, ENUM, UNSAFE, PUB, FN, LET, MUT, OWN, MOVE, DEFER, MATCH,
        IF, ELIF, ELSE, FOR, FOR_SECTION, FOR_CHUNK, IN, RANGE, WHILE, BREAK, CONTINUE, RETURN, GO,
        AND, OR, NOT, TRUE, FALSE, SIZEOF, OFFSETOF,
        // Primitive type keywords
        TYPE_I8, TYPE_I16, TYPE_I32, TYPE_I64, TYPE_F32, TYPE_F64, TYPE_BOOL, TYPE_PTR, TYPE_COLOR, TYPE_STR, TYPE_VOID,
        // Literals & identifiers
        IDENT, INT_LIT, FLOAT_LIT, COLOR_LIT, STRING_LIT,
        // Punctuation & Operators
        AT, LPAREN, RPAREN, LBRACE, RBRACE, LBRACKET, RBRACKET,
        COMMA, COLON, SEMI, DOT, DOTDOT, DOTDOT_EQ, ARROW, FAT_ARROW, PIPE_GT, WALRUS,
        PLUS, MINUS, STAR, SLASH, PERCENT,
        PLUS_EQ, MINUS_EQ, STAR_EQ, SLASH_EQ,
        AMP_EQ, PIPE_EQ, CARET_EQ, SHL_EQ, SHR_EQ, USHR_EQ,
        AMP, PIPE, CARET, TILDE, BANG,
        SHL, SHR, USHR,
        EQ, EQEQ, NEQ, LT, LTE, GT, GTE,
        AND_AND, OR_OR,
        UNDERSCORE,
        NEWLINE, EOF
    }

    public static final class Token {
        public final TokenKind kind;
        public final String text;
        public final int line;
        public final int col;

        public Token(TokenKind kind, String text, int line, int col) {
            this.kind = kind;
            this.text = text;
            this.line = line;
            this.col = col;
        }

        @Override
        public String toString() {
            return kind + "('" + text + "' @" + line + ":" + col + ")";
        }
    }

    private static final Map<String, TokenKind> KEYWORDS = new HashMap<String, TokenKind>();

    static {
        KEYWORDS.put("module", TokenKind.MODULE);
        KEYWORDS.put("package", TokenKind.MODULE);
        KEYWORDS.put("const", TokenKind.CONST);
        KEYWORDS.put("struct", TokenKind.STRUCT);
        KEYWORDS.put("enum", TokenKind.ENUM);
        KEYWORDS.put("unsafe", TokenKind.UNSAFE);
        KEYWORDS.put("pub", TokenKind.PUB);
        KEYWORDS.put("fn", TokenKind.FN);
        KEYWORDS.put("def", TokenKind.FN);
        KEYWORDS.put("func", TokenKind.FN);
        KEYWORDS.put("let", TokenKind.LET);
        KEYWORDS.put("mut", TokenKind.MUT);
        KEYWORDS.put("own", TokenKind.OWN);
        KEYWORDS.put("move", TokenKind.MOVE);
        KEYWORDS.put("defer", TokenKind.DEFER);
        KEYWORDS.put("match", TokenKind.MATCH);
        KEYWORDS.put("if", TokenKind.IF);
        KEYWORDS.put("elif", TokenKind.ELIF);
        KEYWORDS.put("else", TokenKind.ELSE);
        KEYWORDS.put("for", TokenKind.FOR);
        KEYWORDS.put("for_section", TokenKind.FOR_SECTION);
        KEYWORDS.put("for_chunk", TokenKind.FOR_CHUNK);
        KEYWORDS.put("in", TokenKind.IN);
        KEYWORDS.put("range", TokenKind.RANGE);
        KEYWORDS.put("while", TokenKind.WHILE);
        KEYWORDS.put("break", TokenKind.BREAK);
        KEYWORDS.put("continue", TokenKind.CONTINUE);
        KEYWORDS.put("return", TokenKind.RETURN);
        KEYWORDS.put("go", TokenKind.GO);
        KEYWORDS.put("and", TokenKind.AND);
        KEYWORDS.put("or", TokenKind.OR);
        KEYWORDS.put("not", TokenKind.NOT);
        KEYWORDS.put("true", TokenKind.TRUE);
        KEYWORDS.put("True", TokenKind.TRUE);
        KEYWORDS.put("false", TokenKind.FALSE);
        KEYWORDS.put("False", TokenKind.FALSE);
        KEYWORDS.put("sizeof", TokenKind.SIZEOF);
        KEYWORDS.put("offsetof", TokenKind.OFFSETOF);
        KEYWORDS.put("i8", TokenKind.TYPE_I8);
        KEYWORDS.put("i16", TokenKind.TYPE_I16);
        KEYWORDS.put("i32", TokenKind.TYPE_I32);
        KEYWORDS.put("i64", TokenKind.TYPE_I64);
        KEYWORDS.put("f32", TokenKind.TYPE_F32);
        KEYWORDS.put("f64", TokenKind.TYPE_F64);
        KEYWORDS.put("bool", TokenKind.TYPE_BOOL);
        KEYWORDS.put("ptr", TokenKind.TYPE_PTR);
        KEYWORDS.put("color", TokenKind.TYPE_COLOR);
        KEYWORDS.put("str", TokenKind.TYPE_STR);
        KEYWORDS.put("void", TokenKind.TYPE_VOID);
        KEYWORDS.put("_", TokenKind.UNDERSCORE);
    }

    private final String fileName;
    private final String src;
    private final int len;
    private int pos = 0;
    private int line = 1;
    private int col = 1;

    public LyntraLexer(String fileName, String src) {
        this.fileName = fileName != null ? fileName : "<memory.lyn>";
        this.src = src != null ? src : "";
        this.len = this.src.length();
    }

    public List<Token> tokenize() {
        List<Token> out = new ArrayList<Token>();
        while (pos < len) {
            char c = src.charAt(pos);
            if (c == ' ' || c == '\t' || c == '\r') {
                advance();
                continue;
            }
            if (c == '\n') {
                out.add(new Token(TokenKind.NEWLINE, "\\n", line, col));
                advance();
                continue;
            }
            // Lyntra 1.0 Native Hex Color Literal (#RRGGBB or #RRGGBBAA) — disambiguated from Python '#' comments!
            if (c == '#') {
                int hexLen = countHexColorDigits();
                if (hexLen == 6 || hexLen == 8) {
                    int sl = line, sc = col;
                    int start = pos;
                    for (int k = 0; k <= hexLen; k++) advance();
                    out.add(new Token(TokenKind.COLOR_LIT, src.substring(start, pos), sl, sc));
                    continue;
                }
                while (pos < len && src.charAt(pos) != '\n') {
                    advance();
                }
                continue;
            }
            // Lyntra 1.0 Native Minecraft Section-Sign Color Literal (§0..§f, e.g. §6 Gold, §b Aqua)!
            if (c == '\u00A7' && isHexDigit(peek(1)) && !isIdentPart(peek(2))) {
                int sl = line, sc = col;
                int start = pos;
                advance();
                advance();
                out.add(new Token(TokenKind.COLOR_LIT, src.substring(start, pos), sl, sc));
                continue;
            }
            // Go/Rust/Java '//' line comment
            if (c == '/' && peek(1) == '/') {
                while (pos < len && src.charAt(pos) != '\n') {
                    advance();
                }
                continue;
            }
            // Block comment /* ... */
            if (c == '/' && peek(1) == '*') {
                int sl = line, sc = col;
                advance();
                advance();
                boolean closed = false;
                while (pos < len) {
                    if (src.charAt(pos) == '*' && peek(1) == '/') {
                        advance();
                        advance();
                        closed = true;
                        break;
                    }
                    advance();
                }
                if (!closed) {
                    throw new LyntraCompileException("E0001", fileName, sl, sc, "Unterminated block comment");
                }
                continue;
            }

            int sl = line;
            int sc = col;

            // String literal "..." with escape sequences
            if (c == '"') {
                out.add(lexString(sl, sc));
                continue;
            }

            // Number literal (hex 0x..., binary 0b..., integer, float)
            if (isDigit(c)) {
                out.add(lexNumber(sl, sc));
                continue;
            }

            // Identifier / Keyword
            if (isIdentStart(c)) {
                int start = pos;
                while (pos < len && isIdentPart(src.charAt(pos))) {
                    advance();
                }
                String word = src.substring(start, pos);
                TokenKind kw = KEYWORDS.get(word);
                out.add(new Token(kw != null ? kw : TokenKind.IDENT, word, sl, sc));
                continue;
            }

            // Multi-char operators (longest match first)
            char n1 = peek(1);
            char n2 = peek(2);
            char n3 = peek(3);
            if (c == '>' && n1 == '>' && n2 == '>' && n3 == '=') {
                advance(); advance(); advance(); advance();
                out.add(new Token(TokenKind.USHR_EQ, ">>>=", sl, sc));
                continue;
            }
            if (c == '>' && n1 == '>' && n2 == '>') {
                advance(); advance(); advance();
                out.add(new Token(TokenKind.USHR, ">>>", sl, sc));
                continue;
            }
            if (c == '.' && n1 == '.' && n2 == '=') {
                advance(); advance(); advance();
                out.add(new Token(TokenKind.DOTDOT_EQ, "..=", sl, sc));
                continue;
            }
            if (c == '<' && n1 == '<' && n2 == '=') {
                advance(); advance(); advance();
                out.add(new Token(TokenKind.SHL_EQ, "<<=", sl, sc));
                continue;
            }
            if (c == '>' && n1 == '>' && n2 == '=') {
                advance(); advance(); advance();
                out.add(new Token(TokenKind.SHR_EQ, ">>=", sl, sc));
                continue;
            }
            if (c == ':' && n1 == '=') { advance(); advance(); out.add(new Token(TokenKind.WALRUS, ":=", sl, sc)); continue; }
            if (c == '-' && n1 == '>') { advance(); advance(); out.add(new Token(TokenKind.ARROW, "->", sl, sc)); continue; }
            if (c == '=' && n1 == '>') { advance(); advance(); out.add(new Token(TokenKind.FAT_ARROW, "=>", sl, sc)); continue; }
            if (c == '|' && n1 == '>') { advance(); advance(); out.add(new Token(TokenKind.PIPE_GT, "|>", sl, sc)); continue; }
            if (c == '.' && n1 == '.') { advance(); advance(); out.add(new Token(TokenKind.DOTDOT, "..", sl, sc)); continue; }
            if (c == '+' && n1 == '=') { advance(); advance(); out.add(new Token(TokenKind.PLUS_EQ, "+=", sl, sc)); continue; }
            if (c == '-' && n1 == '=') { advance(); advance(); out.add(new Token(TokenKind.MINUS_EQ, "-=", sl, sc)); continue; }
            if (c == '*' && n1 == '=') { advance(); advance(); out.add(new Token(TokenKind.STAR_EQ, "*=", sl, sc)); continue; }
            if (c == '/' && n1 == '=') { advance(); advance(); out.add(new Token(TokenKind.SLASH_EQ, "/=", sl, sc)); continue; }
            if (c == '&' && n1 == '=') { advance(); advance(); out.add(new Token(TokenKind.AMP_EQ, "&=", sl, sc)); continue; }
            if (c == '|' && n1 == '=') { advance(); advance(); out.add(new Token(TokenKind.PIPE_EQ, "|=", sl, sc)); continue; }
            if (c == '^' && n1 == '=') { advance(); advance(); out.add(new Token(TokenKind.CARET_EQ, "^=", sl, sc)); continue; }
            if (c == '=' && n1 == '=') { advance(); advance(); out.add(new Token(TokenKind.EQEQ, "==", sl, sc)); continue; }
            if (c == '!' && n1 == '=') { advance(); advance(); out.add(new Token(TokenKind.NEQ, "!=", sl, sc)); continue; }
            if (c == '<' && n1 == '=') { advance(); advance(); out.add(new Token(TokenKind.LTE, "<=", sl, sc)); continue; }
            if (c == '>' && n1 == '=') { advance(); advance(); out.add(new Token(TokenKind.GTE, ">=", sl, sc)); continue; }
            if (c == '<' && n1 == '<') { advance(); advance(); out.add(new Token(TokenKind.SHL, "<<", sl, sc)); continue; }
            if (c == '>' && n1 == '>') { advance(); advance(); out.add(new Token(TokenKind.SHR, ">>", sl, sc)); continue; }
            if (c == '&' && n1 == '&') { advance(); advance(); out.add(new Token(TokenKind.AND_AND, "&&", sl, sc)); continue; }
            if (c == '|' && n1 == '|') { advance(); advance(); out.add(new Token(TokenKind.OR_OR, "||", sl, sc)); continue; }

            // Single-char tokens
            advance();
            switch (c) {
                case '@': out.add(new Token(TokenKind.AT, "@", sl, sc)); break;
                case '(': out.add(new Token(TokenKind.LPAREN, "(", sl, sc)); break;
                case ')': out.add(new Token(TokenKind.RPAREN, ")", sl, sc)); break;
                case '{': out.add(new Token(TokenKind.LBRACE, "{", sl, sc)); break;
                case '}': out.add(new Token(TokenKind.RBRACE, "}", sl, sc)); break;
                case '[': out.add(new Token(TokenKind.LBRACKET, "[", sl, sc)); break;
                case ']': out.add(new Token(TokenKind.RBRACKET, "]", sl, sc)); break;
                case ',': out.add(new Token(TokenKind.COMMA, ",", sl, sc)); break;
                case ':': out.add(new Token(TokenKind.COLON, ":", sl, sc)); break;
                case ';': out.add(new Token(TokenKind.SEMI, ";", sl, sc)); break;
                case '.': out.add(new Token(TokenKind.DOT, ".", sl, sc)); break;
                case '+': out.add(new Token(TokenKind.PLUS, "+", sl, sc)); break;
                case '-': out.add(new Token(TokenKind.MINUS, "-", sl, sc)); break;
                case '*': out.add(new Token(TokenKind.STAR, "*", sl, sc)); break;
                case '/': out.add(new Token(TokenKind.SLASH, "/", sl, sc)); break;
                case '%': out.add(new Token(TokenKind.PERCENT, "%", sl, sc)); break;
                case '&': out.add(new Token(TokenKind.AMP, "&", sl, sc)); break;
                case '|': out.add(new Token(TokenKind.PIPE, "|", sl, sc)); break;
                case '^': out.add(new Token(TokenKind.CARET, "^", sl, sc)); break;
                case '~': out.add(new Token(TokenKind.TILDE, "~", sl, sc)); break;
                case '!': out.add(new Token(TokenKind.BANG, "!", sl, sc)); break;
                case '=': out.add(new Token(TokenKind.EQ, "=", sl, sc)); break;
                case '<': out.add(new Token(TokenKind.LT, "<", sl, sc)); break;
                case '>': out.add(new Token(TokenKind.GT, ">", sl, sc)); break;
                default:
                    throw new LyntraCompileException("E0002", fileName, sl, sc, "Unexpected character '" + c + "'");
            }
        }
        out.add(new Token(TokenKind.EOF, "", line, col));
        return out;
    }

    private Token lexString(int sl, int sc) {
        advance(); // opening '"'
        StringBuilder sb = new StringBuilder();
        while (pos < len) {
            char ch = src.charAt(pos);
            if (ch == '"') {
                advance();
                return new Token(TokenKind.STRING_LIT, sb.toString(), sl, sc);
            }
            if (ch == '\n') {
                throw new LyntraCompileException("E0003", fileName, sl, sc, "Unterminated string literal");
            }
            if (ch == '\\' && pos + 1 < len) {
                advance();
                char esc = src.charAt(pos);
                advance();
                if (esc == 'n') sb.append('\n');
                else if (esc == 'r') sb.append('\r');
                else if (esc == 't') sb.append('\t');
                else if (esc == '"') sb.append('"');
                else if (esc == '\\') sb.append('\\');
                else sb.append(esc);
            } else {
                sb.append(ch);
                advance();
            }
        }
        throw new LyntraCompileException("E0003", fileName, sl, sc, "Unterminated string literal");
    }

    private Token lexNumber(int sl, int sc) {
        int start = pos;
        boolean isFloat = false;
        if (src.charAt(pos) == '0' && (peek(1) == 'x' || peek(1) == 'X')) {
            advance();
            advance();
            while (pos < len && (isHexDigit(src.charAt(pos)) || src.charAt(pos) == '_')) {
                advance();
            }
            if (pos < len && (src.charAt(pos) == 'L' || src.charAt(pos) == 'l')) {
                advance();
            }
            return new Token(TokenKind.INT_LIT, src.substring(start, pos), sl, sc);
        }
        if (src.charAt(pos) == '0' && (peek(1) == 'b' || peek(1) == 'B')) {
            advance();
            advance();
            while (pos < len && (src.charAt(pos) == '0' || src.charAt(pos) == '1' || src.charAt(pos) == '_')) {
                advance();
            }
            if (pos < len && (src.charAt(pos) == 'L' || src.charAt(pos) == 'l')) {
                advance();
            }
            return new Token(TokenKind.INT_LIT, src.substring(start, pos), sl, sc);
        }
        while (pos < len && (isDigit(src.charAt(pos)) || src.charAt(pos) == '_')) {
            advance();
        }
        if (pos < len && src.charAt(pos) == '.' && isDigit(peek(1))) {
            isFloat = true;
            advance();
            while (pos < len && (isDigit(src.charAt(pos)) || src.charAt(pos) == '_')) {
                advance();
            }
        }
        if (pos < len && (src.charAt(pos) == 'e' || src.charAt(pos) == 'E')) {
            isFloat = true;
            advance();
            if (pos < len && (src.charAt(pos) == '+' || src.charAt(pos) == '-')) {
                advance();
            }
            while (pos < len && isDigit(src.charAt(pos))) {
                advance();
            }
        }
        if (pos < len && (src.charAt(pos) == 'f' || src.charAt(pos) == 'F' || src.charAt(pos) == 'd' || src.charAt(pos) == 'D')) {
            isFloat = true;
            advance();
        } else if (!isFloat && pos < len && (src.charAt(pos) == 'L' || src.charAt(pos) == 'l')) {
            advance();
        }
        return new Token(isFloat ? TokenKind.FLOAT_LIT : TokenKind.INT_LIT, src.substring(start, pos), sl, sc);
    }

    private int countHexColorDigits() {
        int k = 0;
        while (k < 9 && isHexDigit(peek(1 + k))) {
            k++;
        }
        if ((k == 6 || k == 8) && !isIdentPart(peek(1 + k))) {
            return k;
        }
        return 0;
    }

    private char peek(int offset) {
        int i = pos + offset;
        return i < len ? src.charAt(i) : '\0';
    }

    private void advance() {
        if (pos < len) {
            if (src.charAt(pos) == '\n') {
                line++;
                col = 1;
            } else {
                col++;
            }
            pos++;
        }
    }

    private static boolean isDigit(char c) { return c >= '0' && c <= '9'; }
    private static boolean isHexDigit(char c) {
        return isDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }
    private static boolean isIdentStart(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
    }
    private static boolean isIdentPart(char c) { return isIdentStart(c) || isDigit(c); }
}
