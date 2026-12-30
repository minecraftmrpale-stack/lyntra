package org.lyntra.compiler;

import org.lyntra.compiler.LyntraAst.*;
import org.lyntra.compiler.LyntraLexer.Token;
import org.lyntra.compiler.LyntraLexer.TokenKind;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Recursive-Descent & Operator-Precedence Parser for Lyntra 1.0 ("JVM-Breaker Edition").
 */
public final class LyntraParser {
    private final String fileName;
    private final List<Token> tokens;
    private final Set<String> knownStructs = new HashSet<String>();
    private final Set<String> knownEnums = new HashSet<String>();
    private int idx = 0;

    public LyntraParser(String fileName, List<Token> tokens) {
        this.fileName = fileName != null ? fileName : "<memory.lyn>";
        this.tokens = tokens;
        prescanTypeNames();
    }

    private void prescanTypeNames() {
        for (int i = 0; i + 1 < tokens.size(); i++) {
            Token t = tokens.get(i);
            Token n = tokens.get(i + 1);
            if (t.kind == TokenKind.STRUCT && n.kind == TokenKind.IDENT) {
                knownStructs.add(n.text);
            } else if (t.kind == TokenKind.ENUM && n.kind == TokenKind.IDENT) {
                knownEnums.add(n.text);
            }
        }
    }

    public ModuleNode parseModule() {
        skipSeparators();
        StringBuilder modName = new StringBuilder();
        if (match(TokenKind.MODULE)) {
            modName.append(expect(TokenKind.IDENT, "Expected module identifier").text);
            while (match(TokenKind.DOT)) {
                modName.append('.').append(expect(TokenKind.IDENT, "Expected identifier after '.'").text);
            }
            skipSeparators();
        } else {
            modName.append(deriveDefaultModuleName(fileName));
        }

        List<ConstDecl> consts = new ArrayList<ConstDecl>();
        List<StructDecl> structs = new ArrayList<StructDecl>();
        List<EnumDecl> enums = new ArrayList<EnumDecl>();
        List<FnDecl> fns = new ArrayList<FnDecl>();
        while (!isAtEnd()) {
            if (check(TokenKind.CONST)) {
                consts.add(parseConst());
            } else if (check(TokenKind.STRUCT)) {
                structs.add(parseStruct());
            } else if (check(TokenKind.ENUM)) {
                enums.add(parseEnum());
            } else if (check(TokenKind.AT) || check(TokenKind.PUB) || check(TokenKind.FN)) {
                List<Annotation> anns = parseAnnotations();
                fns.add(parseFn(anns));
            } else {
                Token t = peek();
                throw new LyntraCompileException("E0010", fileName, t.line, t.col,
                        "Expected top-level 'const', 'struct', 'enum', '@annotation', 'pub fn', or 'fn', found " + t);
            }
            skipSeparators();
        }
        return new ModuleNode(modName.toString(), consts, structs, enums, fns);
    }

    private List<Annotation> parseAnnotations() {
        List<Annotation> out = new ArrayList<Annotation>();
        while (check(TokenKind.AT)) {
            Token at = advance();
            String name = expect(TokenKind.IDENT, "Expected annotation name after '@'").text;
            int intArg = 0;
            if (match(TokenKind.LPAREN)) {
                Token num = expect(TokenKind.INT_LIT, "Expected integer argument in @" + name + "(...)");
                intArg = (int) parseLongLiteral(num.text);
                expect(TokenKind.RPAREN, "Expected ')' after annotation argument");
            }
            out.add(new Annotation(name, intArg, at.line, at.col));
            skipNewlines();
        }
        return out;
    }

    private StructDecl parseStruct() {
        Token start = expect(TokenKind.STRUCT, "Expected 'struct'");
        String name = expect(TokenKind.IDENT, "Expected struct name").text;
        knownStructs.add(name);
        skipNewlines();
        expect(TokenKind.LBRACE, "Expected '{' after struct name");
        skipSeparators();
        List<StructField> fields = new ArrayList<StructField>();
        int byteOffset = 0;
        while (!check(TokenKind.RBRACE) && !isAtEnd()) {
            Token fTok = expect(TokenKind.IDENT, "Expected struct field name");
            expect(TokenKind.COLON, "Expected ':' after struct field name");
            LyntraType fType = parseType();
            if (fType.isArray || fType.isStruct() || fType.base == BaseType.VOID) {
                throw new LyntraCompileException("E0014", fileName, fTok.line, fTok.col,
                        "Struct field '" + fTok.text + "' must be a flat primitive/ptr/enum type (zero-alloc layout), got " + fType);
            }
            int size = fType.base.byteSize;
            int align = Math.max(1, size);
            byteOffset = (byteOffset + align - 1) & ~(align - 1);
            fields.add(new StructField(fTok.text, fType, byteOffset, size, fTok.line, fTok.col));
            byteOffset += size;
            match(TokenKind.COMMA);
            skipSeparators();
        }
        expect(TokenKind.RBRACE, "Expected '}' to close struct '" + name + "'");
        int maxAlign = 1;
        for (StructField sf : fields) {
            if (sf.byteSize > maxAlign) maxAlign = sf.byteSize;
        }
        int totalBytes = (byteOffset + maxAlign - 1) & ~(maxAlign - 1);
        return new StructDecl(name, fields, totalBytes, start.line, start.col);
    }

    private EnumDecl parseEnum() {
        Token start = expect(TokenKind.ENUM, "Expected 'enum'");
        String name = expect(TokenKind.IDENT, "Expected enum name").text;
        knownEnums.add(name);
        skipNewlines();
        expect(TokenKind.LBRACE, "Expected '{' after enum name");
        skipSeparators();
        Map<String, Integer> variants = new LinkedHashMap<String, Integer>();
        int nextVal = 0;
        while (!check(TokenKind.RBRACE) && !isAtEnd()) {
            Token vTok = expect(TokenKind.IDENT, "Expected enum variant name");
            if (match(TokenKind.EQ)) {
                boolean neg = match(TokenKind.MINUS);
                Token num = expect(TokenKind.INT_LIT, "Expected integer value for enum variant");
                int v = (int) parseLongLiteral(num.text);
                nextVal = neg ? -v : v;
            }
            variants.put(vTok.text, Integer.valueOf(nextVal));
            nextVal++;
            match(TokenKind.COMMA);
            skipSeparators();
        }
        expect(TokenKind.RBRACE, "Expected '}' to close enum '" + name + "'");
        return new EnumDecl(name, variants, start.line, start.col);
    }

    private ConstDecl parseConst() {
        Token start = expect(TokenKind.CONST, "Expected 'const'");
        String name = expect(TokenKind.IDENT, "Expected constant name").text;
        expect(TokenKind.COLON, "Expected ':' in const declaration");
        LyntraType type = parseType();
        expect(TokenKind.EQ, "Expected '=' in const declaration");
        Expr val = parseExpr();
        return new ConstDecl(name, type, val, start.line, start.col);
    }

    private FnDecl parseFn(List<Annotation> anns) {
        Token start = peek();
        boolean isPub = match(TokenKind.PUB);
        expect(TokenKind.FN, "Expected 'fn' / 'def' / 'func'");
        String name = expect(TokenKind.IDENT, "Expected function name").text;
        expect(TokenKind.LPAREN, "Expected '(' after function name");
        List<Param> params = new ArrayList<Param>();
        skipNewlines();
        if (!check(TokenKind.RPAREN)) {
            do {
                skipNewlines();
                if (check(TokenKind.RPAREN)) {
                    break;
                }
                Token pTok = peek();
                boolean ownPrefix = match(TokenKind.OWN);
                boolean mutPrefix = match(TokenKind.MUT);
                String pName = expect(TokenKind.IDENT, "Expected parameter name").text;
                expect(TokenKind.COLON, "Expected ':' after parameter name");
                LyntraType pType = parseType();
                if (ownPrefix) {
                    if (!pType.isArray) {
                        throw new LyntraCompileException("E0011", fileName, pTok.line, pTok.col,
                                "'own' qualifier applies to array/buffer types");
                    }
                    pType = new LyntraType(pType.base, true, Ownership.OWNED);
                }
                params.add(new Param(pName, pType, mutPrefix || pType.ownership == Ownership.BORROW_MUT, pTok.line, pTok.col));
                skipNewlines();
            } while (match(TokenKind.COMMA));
        }
        expect(TokenKind.RPAREN, "Expected ')' after parameters");

        LyntraType retType = LyntraType.prim(BaseType.VOID);
        if (match(TokenKind.ARROW)) {
            retType = parseType();
        }
        skipNewlines();
        BlockStmt body;
        // Lyntra 1.0 ultra-short 1-line expression-bodied function: `pub fn f(x: i32) -> i32 => x * 2`
        if (match(TokenKind.FAT_ARROW)) {
            Expr exprBody = parseExpr();
            List<Stmt> one = new ArrayList<Stmt>(1);
            if (retType.base == BaseType.VOID && !retType.isArray) {
                one.add(new ExprStmt(exprBody, exprBody.line, exprBody.col));
            } else {
                one.add(new ReturnStmt(exprBody, exprBody.line, exprBody.col));
            }
            body = new BlockStmt(one, exprBody.line, exprBody.col);
        } else {
            body = parseBlock();
        }
        return new FnDecl(isPub, name, params, retType, body, anns, start.line, start.col);
    }

    private LyntraType parseType() {
        Ownership own = Ownership.VALUE;
        boolean explicitBorrow = false;
        if (match(TokenKind.AMP)) {
            explicitBorrow = true;
            own = match(TokenKind.MUT) ? Ownership.BORROW_MUT : Ownership.BORROW_SHARED;
        } else if (match(TokenKind.OWN)) {
            own = Ownership.OWNED;
        }

        Token t = advance();
        if (t.kind == TokenKind.IDENT) {
            if (explicitBorrow) {
                throw new LyntraCompileException("E0013", fileName, t.line, t.col,
                        "Named value types (" + t.text + ") are zero-alloc stack values; borrows apply to array buffers");
            }
            if (knownStructs.contains(t.text)) {
                return LyntraType.structType(t.text);
            }
            if (knownEnums.contains(t.text)) {
                return LyntraType.enumType(t.text);
            }
            throw new LyntraCompileException("E0412", fileName, t.line, t.col,
                    "Unknown type '" + t.text + "' (not a primitive, struct, or enum)");
        }

        BaseType base;
        switch (t.kind) {
            case TYPE_I8: base = BaseType.I8; break;
            case TYPE_I16: base = BaseType.I16; break;
            case TYPE_I32: base = BaseType.I32; break;
            case TYPE_I64: base = BaseType.I64; break;
            case TYPE_F32: base = BaseType.F32; break;
            case TYPE_F64: base = BaseType.F64; break;
            case TYPE_BOOL: base = BaseType.BOOL; break;
            case TYPE_PTR: base = BaseType.PTR; break;
            case TYPE_COLOR: base = BaseType.COLOR; break;
            case TYPE_STR: base = BaseType.STR; break;
            case TYPE_VOID: base = BaseType.VOID; break;
            default:
                throw new LyntraCompileException("E0012", fileName, t.line, t.col,
                        "Expected Lyntra type (i8, i16, i32, i64, f32, f64, bool, ptr, color, void, struct, enum), found " + t);
        }

        boolean isArray = false;
        if (match(TokenKind.LBRACKET)) {
            expect(TokenKind.RBRACKET, "Expected ']' in array type");
            isArray = true;
            if (!explicitBorrow && own == Ownership.VALUE) {
                own = Ownership.OWNED;
            }
        } else if (explicitBorrow) {
            throw new LyntraCompileException("E0013", fileName, t.line, t.col,
                    "Borrows (& / &mut) in Lyntra apply to array buffers (e.g. &i64[], &mut i32[])");
        }
        return new LyntraType(base, isArray, own);
    }

    private BlockStmt parseBlock() {
        Token open = expect(TokenKind.LBRACE, "Expected '{' to open block");
        List<Stmt> stmts = new ArrayList<Stmt>();
        skipSeparators();
        while (!check(TokenKind.RBRACE) && !isAtEnd()) {
            stmts.add(parseStmt());
            skipSeparators();
        }
        expect(TokenKind.RBRACE, "Expected '}' to close block");
        return new BlockStmt(stmts, open.line, open.col);
    }

    private Stmt parseStmt() {
        Token t = peek();
        if (t.kind == TokenKind.AT) {
            List<Annotation> anns = parseAnnotations();
            int unroll = 1;
            for (Annotation a : anns) {
                if ("unroll".equals(a.name) && a.intArg > 1) unroll = Math.min(8, a.intArg);
            }
            if (check(TokenKind.FOR)) {
                return parseForRange(unroll);
            }
            throw new LyntraCompileException("E0015", fileName, peek().line, peek().col,
                    "Statement annotation @unroll(...) must precede a 'for' loop");
        }
        if (t.kind == TokenKind.UNSAFE) {
            advance();
            skipNewlines();
            return new UnsafeBlockStmt(parseBlock(), t.line, t.col);
        }
        if (t.kind == TokenKind.LET) return parseLet();
        if (t.kind == TokenKind.IF) return parseIf();
        if (t.kind == TokenKind.WHILE) return parseWhile();
        if (t.kind == TokenKind.FOR) return parseForRange(1);
        if (t.kind == TokenKind.FOR_SECTION) return parseForSection();
        if (t.kind == TokenKind.FOR_CHUNK) return parseForChunk();
        if (t.kind == TokenKind.MATCH) return parseMatch();
        if (t.kind == TokenKind.DEFER) return parseDefer();
        if (t.kind == TokenKind.GO) return parseGoSpawn();
        if (t.kind == TokenKind.RETURN) return parseReturn();
        if (t.kind == TokenKind.BREAK) { advance(); return new BreakStmt(t.line, t.col); }
        if (t.kind == TokenKind.CONTINUE) { advance(); return new ContinueStmt(t.line, t.col); }
        if (t.kind == TokenKind.LBRACE) return parseBlock();

        if (t.kind == TokenKind.IDENT) {
            Token next = peekAt(1);
            if (next.kind == TokenKind.WALRUS) {
                advance();
                advance();
                Expr init = parseExpr();
                return new VarDeclStmt(t.text, true, null, init, t.line, t.col);
            }
            if (isAssignOp(next.kind)) {
                advance();
                Token op = advance();
                Expr val = parseExpr();
                return new AssignStmt(t.text, op.text, val, t.line, t.col);
            }
            if (next.kind == TokenKind.DOT && peekAt(2).kind == TokenKind.IDENT && isAssignOp(peekAt(3).kind)) {
                advance(); // targetVar
                advance(); // .
                String fieldName = advance().text;
                Token op = advance();
                Expr val = parseExpr();
                return new FieldAssignStmt(t.text, fieldName, op.text, val, t.line, t.col);
            }
            if (next.kind == TokenKind.LBRACKET) {
                int saved = idx;
                advance();
                advance();
                Expr indexExpr = parseExpr();
                if (match(TokenKind.RBRACKET) && isAssignOp(peek().kind)) {
                    Token op = advance();
                    Expr val = parseExpr();
                    return new IndexAssignStmt(t.text, indexExpr, op.text, val, t.line, t.col);
                }
                idx = saved;
            }
        }
        Expr expr = parseExpr();
        return new ExprStmt(expr, t.line, t.col);
    }

    private Stmt parseLet() {
        Token start = expect(TokenKind.LET, "Expected 'let'");
        boolean mut = match(TokenKind.MUT);
        String name = expect(TokenKind.IDENT, "Expected variable name after 'let'").text;
        LyntraType type = null;
        if (match(TokenKind.COLON)) {
            type = parseType();
        }
        if (!match(TokenKind.EQ) && !match(TokenKind.WALRUS)) {
            expect(TokenKind.EQ, "Expected '=' or ':=' in let binding");
        }
        Expr init = parseExpr();
        return new VarDeclStmt(name, mut, type, init, start.line, start.col);
    }

    private BlockStmt parseBlockOrArrowStmt() {
        skipNewlines();
        if (match(TokenKind.FAT_ARROW)) {
            Stmt single = parseStmt();
            List<Stmt> one = new ArrayList<Stmt>(1);
            one.add(single);
            return new BlockStmt(one, single.line, single.col);
        }
        return parseBlock();
    }

    private Stmt parseIf() {
        Token start = expect(TokenKind.IF, "Expected 'if'");
        List<IfBranch> branches = new ArrayList<IfBranch>();
        Expr cond = parseExpr();
        BlockStmt body = parseBlockOrArrowStmt();
        branches.add(new IfBranch(cond, body));

        skipNewlines();
        while (match(TokenKind.ELIF) || (check(TokenKind.ELSE) && peekAt(1).kind == TokenKind.IF)) {
            if (check(TokenKind.ELSE)) {
                advance();
                advance();
            }
            Expr c = parseExpr();
            BlockStmt b = parseBlockOrArrowStmt();
            branches.add(new IfBranch(c, b));
            skipNewlines();
        }
        BlockStmt elseBody = null;
        if (match(TokenKind.ELSE)) {
            elseBody = parseBlockOrArrowStmt();
        }
        return new IfStmt(branches, elseBody, start.line, start.col);
    }

    private Stmt parseWhile() {
        Token start = expect(TokenKind.WHILE, "Expected 'while'");
        Expr cond = parseExpr();
        BlockStmt body = parseBlockOrArrowStmt();
        return new WhileStmt(cond, body, start.line, start.col);
    }

    /** Lyntra 1.0 Minecraft-Native 1-line 16x16x16 section loop in optimal YZX cache order! */
    private Stmt parseForSection() {
        Token start = expect(TokenKind.FOR_SECTION, "Expected 'for_section'");
        expect(TokenKind.LPAREN, "Expected '(' after 'for_section'");
        String xVar = expect(TokenKind.IDENT, "Expected x variable name").text;
        expect(TokenKind.COMMA, "Expected ',' after x");
        String yVar = expect(TokenKind.IDENT, "Expected y variable name").text;
        expect(TokenKind.COMMA, "Expected ',' after y");
        String zVar = expect(TokenKind.IDENT, "Expected z variable name").text;
        expect(TokenKind.RPAREN, "Expected ')' after for_section(x, y, z)");
        BlockStmt body = parseBlockOrArrowStmt();

        ForRangeStmt xLoop = new ForRangeStmt(xVar,
                new IntLitExpr(0L, false, start.line, start.col),
                new IntLitExpr(16L, false, start.line, start.col),
                null, false, 1, body, start.line, start.col);
        List<Stmt> zBody = new ArrayList<Stmt>(1);
        zBody.add(xLoop);
        ForRangeStmt zLoop = new ForRangeStmt(zVar,
                new IntLitExpr(0L, false, start.line, start.col),
                new IntLitExpr(16L, false, start.line, start.col),
                null, false, 1, new BlockStmt(zBody, start.line, start.col), start.line, start.col);
        List<Stmt> yBody = new ArrayList<Stmt>(1);
        yBody.add(zLoop);
        return new ForRangeStmt(yVar,
                new IntLitExpr(0L, false, start.line, start.col),
                new IntLitExpr(16L, false, start.line, start.col),
                null, false, 1, new BlockStmt(yBody, start.line, start.col), start.line, start.col);
    }

    /** Lyntra 1.0 Minecraft-Native 1-line 16x16 chunk column loop in ZX cache order! */
    private Stmt parseForChunk() {
        Token start = expect(TokenKind.FOR_CHUNK, "Expected 'for_chunk'");
        expect(TokenKind.LPAREN, "Expected '(' after 'for_chunk'");
        String xVar = expect(TokenKind.IDENT, "Expected x variable name").text;
        expect(TokenKind.COMMA, "Expected ',' after x");
        String zVar = expect(TokenKind.IDENT, "Expected z variable name").text;
        expect(TokenKind.RPAREN, "Expected ')' after for_chunk(x, z)");
        BlockStmt body = parseBlockOrArrowStmt();

        ForRangeStmt xLoop = new ForRangeStmt(xVar,
                new IntLitExpr(0L, false, start.line, start.col),
                new IntLitExpr(16L, false, start.line, start.col),
                null, false, 1, body, start.line, start.col);
        List<Stmt> zBody = new ArrayList<Stmt>(1);
        zBody.add(xLoop);
        return new ForRangeStmt(zVar,
                new IntLitExpr(0L, false, start.line, start.col),
                new IntLitExpr(16L, false, start.line, start.col),
                null, false, 1, new BlockStmt(zBody, start.line, start.col), start.line, start.col);
    }

    private Stmt parseForRange(int unrollFactor) {
        Token start = expect(TokenKind.FOR, "Expected 'for'");
        String varName = expect(TokenKind.IDENT, "Expected loop variable name").text;
        expect(TokenKind.IN, "Expected 'in' in for loop");
        Expr startExpr;
        Expr endExpr;
        Expr stepExpr = null;
        boolean inclusive = false;
        if (match(TokenKind.RANGE)) {
            expect(TokenKind.LPAREN, "Expected '(' after 'range'");
            Expr first = parseExpr();
            if (match(TokenKind.COMMA)) {
                startExpr = first;
                endExpr = parseExpr();
                if (match(TokenKind.COMMA)) {
                    stepExpr = parseExpr();
                }
            } else {
                startExpr = new IntLitExpr(0L, false, start.line, start.col);
                endExpr = first;
            }
            expect(TokenKind.RPAREN, "Expected ')' after range(...)");
        } else if (match(TokenKind.DOTDOT_EQ)) {
            // Ultra-short zero-start inclusive range: `for i in ..=15`
            startExpr = new IntLitExpr(0L, false, start.line, start.col);
            inclusive = true;
            endExpr = parseExpr();
        } else if (match(TokenKind.DOTDOT)) {
            // Ultra-short zero-start exclusive range: `for i in ..16`
            startExpr = new IntLitExpr(0L, false, start.line, start.col);
            endExpr = parseExpr();
        } else {
            startExpr = parseExpr();
            if (match(TokenKind.DOTDOT_EQ)) {
                inclusive = true;
            } else {
                expect(TokenKind.DOTDOT, "Expected '..' or '..=' in range loop");
            }
            endExpr = parseExpr();
        }
        BlockStmt body = parseBlockOrArrowStmt();
        return new ForRangeStmt(varName, startExpr, endExpr, stepExpr, inclusive, unrollFactor, body, start.line, start.col);
    }

    private Stmt parseMatch() {
        Token start = expect(TokenKind.MATCH, "Expected 'match'");
        Expr subject = parseExpr();
        skipNewlines();
        expect(TokenKind.LBRACE, "Expected '{' in match");
        skipSeparators();
        List<MatchArm> arms = new ArrayList<MatchArm>();
        while (!check(TokenKind.RBRACE) && !isAtEnd()) {
            boolean wildcard = false;
            List<MatchPattern> patterns = new ArrayList<MatchPattern>();
            if (match(TokenKind.UNDERSCORE)) {
                wildcard = true;
            } else {
                do {
                    if (check(TokenKind.IDENT) && peekAt(1).kind == TokenKind.DOT) {
                        String eName = advance().text;
                        advance(); // .
                        String vName = expect(TokenKind.IDENT, "Expected enum variant name").text;
                        patterns.add(new MatchPattern(eName, vName));
                    } else {
                        boolean neg = match(TokenKind.MINUS);
                        Token num = expect(TokenKind.INT_LIT, "Expected integer or Enum.Variant pattern in match arm");
                        int v = (int) parseLongLiteral(num.text);
                        patterns.add(new MatchPattern(neg ? -v : v));
                    }
                } while (match(TokenKind.PIPE));
            }
            expect(TokenKind.FAT_ARROW, "Expected '=>' in match arm");
            skipNewlines();
            BlockStmt armBody;
            if (check(TokenKind.LBRACE)) {
                armBody = parseBlock();
            } else {
                Stmt single = parseStmt();
                List<Stmt> one = new ArrayList<Stmt>(1);
                one.add(single);
                armBody = new BlockStmt(one, single.line, single.col);
            }
            arms.add(new MatchArm(wildcard, patterns, armBody));
            match(TokenKind.COMMA);
            skipSeparators();
        }
        expect(TokenKind.RBRACE, "Expected '}' to close match");
        return new MatchStmt(subject, arms, start.line, start.col);
    }

    private Stmt parseDefer() {
        Token start = expect(TokenKind.DEFER, "Expected 'defer'");
        skipNewlines();
        if (check(TokenKind.LBRACE)) {
            return new DeferStmt(parseBlock(), start.line, start.col);
        }
        Stmt single = parseStmt();
        List<Stmt> one = new ArrayList<Stmt>(1);
        one.add(single);
        return new DeferStmt(new BlockStmt(one, single.line, single.col), start.line, start.col);
    }

    private Stmt parseGoSpawn() {
        Token start = expect(TokenKind.GO, "Expected 'go'");
        String fnName = expect(TokenKind.IDENT, "Expected function name after 'go'").text;
        expect(TokenKind.LPAREN, "Expected '(' after function name in 'go'");
        List<Expr> args = parseArgList();
        return new GoSpawnStmt(fnName, args, start.line, start.col);
    }

    private Stmt parseReturn() {
        Token start = expect(TokenKind.RETURN, "Expected 'return'");
        if (check(TokenKind.NEWLINE) || check(TokenKind.SEMI) || check(TokenKind.RBRACE) || check(TokenKind.EOF)) {
            return new ReturnStmt(null, start.line, start.col);
        }
        Expr val = parseExpr();
        return new ReturnStmt(val, start.line, start.col);
    }

    // -------------------------------------------------------------------------
    // Expressions (Precedence Climbing + Python Conditional Expression)
    // -------------------------------------------------------------------------

    private Expr parseExpr() {
        Expr expr = parsePipe();
        // Python conditional expression: `thenVal if cond else elseVal`
        if (check(TokenKind.IF)) {
            Token ifTok = advance();
            Expr cond = parsePipe();
            expect(TokenKind.ELSE, "Expected 'else' in conditional expression");
            Expr elseExpr = parseExpr();
            return new TernaryExpr(expr, cond, elseExpr, ifTok.line, ifTok.col);
        }
        return expr;
    }

    /** Lyntra 1.0 ultra-short data pipeline: `x |> clamp(0.0f, 1.0f) |> aces_tonemap() |> f64()` */
    private Expr parsePipe() {
        Expr left = parseOr();
        while (match(TokenKind.PIPE_GT)) {
            Token target = advance();
            if (target.kind == TokenKind.TYPE_I8 || target.kind == TokenKind.TYPE_I16 || target.kind == TokenKind.TYPE_I32
                    || target.kind == TokenKind.TYPE_I64 || target.kind == TokenKind.TYPE_F32
                    || target.kind == TokenKind.TYPE_F64 || target.kind == TokenKind.TYPE_PTR
                    || target.kind == TokenKind.TYPE_COLOR) {
                if (match(TokenKind.LPAREN)) {
                    expect(TokenKind.RPAREN, "Expected ')' after cast in pipeline");
                }
                BaseType bt;
                switch (target.kind) {
                    case TYPE_I8: bt = BaseType.I8; break;
                    case TYPE_I16: bt = BaseType.I16; break;
                    case TYPE_I32: bt = BaseType.I32; break;
                    case TYPE_I64: bt = BaseType.I64; break;
                    case TYPE_F32: bt = BaseType.F32; break;
                    case TYPE_F64: bt = BaseType.F64; break;
                    case TYPE_COLOR: bt = BaseType.COLOR; break;
                    default: bt = BaseType.PTR; break;
                }
                left = new CastExpr(bt, left, target.line, target.col);
            } else if (target.kind == TokenKind.IDENT) {
                List<Expr> args = new ArrayList<Expr>();
                args.add(left);
                if (match(TokenKind.LPAREN)) {
                    args.addAll(parseArgList());
                }
                left = new CallExpr(target.text, args, target.line, target.col);
            } else {
                throw new LyntraCompileException("E0022", fileName, target.line, target.col,
                        "Expected function or cast target after '|>', found " + target);
            }
        }
        return left;
    }

    private Expr parseOr() {
        Expr left = parseAnd();
        while (match(TokenKind.OR) || match(TokenKind.OR_OR)) {
            skipNewlines();
            Expr right = parseAnd();
            left = new BinaryExpr("||", left, right, left.line, left.col);
        }
        return left;
    }

    private Expr parseAnd() {
        Expr left = parseBitOr();
        while (match(TokenKind.AND) || match(TokenKind.AND_AND)) {
            skipNewlines();
            Expr right = parseBitOr();
            left = new BinaryExpr("&&", left, right, left.line, left.col);
        }
        return left;
    }

    private Expr parseBitOr() {
        Expr left = parseBitXor();
        while (match(TokenKind.PIPE)) {
            Expr right = parseBitXor();
            left = new BinaryExpr("|", left, right, left.line, left.col);
        }
        return left;
    }

    private Expr parseBitXor() {
        Expr left = parseBitAnd();
        while (match(TokenKind.CARET)) {
            Expr right = parseBitAnd();
            left = new BinaryExpr("^", left, right, left.line, left.col);
        }
        return left;
    }

    private Expr parseBitAnd() {
        Expr left = parseEquality();
        while (match(TokenKind.AMP)) {
            Expr right = parseEquality();
            left = new BinaryExpr("&", left, right, left.line, left.col);
        }
        return left;
    }

    private Expr parseEquality() {
        Expr left = parseComparison();
        while (check(TokenKind.EQEQ) || check(TokenKind.NEQ)) {
            Token op = advance();
            Expr right = parseComparison();
            left = new BinaryExpr(op.text, left, right, op.line, op.col);
        }
        return left;
    }

    private Expr parseComparison() {
        Expr left = parseShift();
        while (check(TokenKind.LT) || check(TokenKind.LTE) || check(TokenKind.GT) || check(TokenKind.GTE)) {
            Token op = advance();
            Expr right = parseShift();
            left = new BinaryExpr(op.text, left, right, op.line, op.col);
        }
        return left;
    }

    private Expr parseShift() {
        Expr left = parseAdd();
        while (check(TokenKind.SHL) || check(TokenKind.SHR) || check(TokenKind.USHR)) {
            Token op = advance();
            Expr right = parseAdd();
            left = new BinaryExpr(op.text, left, right, op.line, op.col);
        }
        return left;
    }

    private Expr parseAdd() {
        Expr left = parseMul();
        while (check(TokenKind.PLUS) || check(TokenKind.MINUS)) {
            Token op = advance();
            Expr right = parseMul();
            left = new BinaryExpr(op.text, left, right, op.line, op.col);
        }
        return left;
    }

    private Expr parseMul() {
        Expr left = parseUnary();
        while (check(TokenKind.STAR) || check(TokenKind.SLASH) || check(TokenKind.PERCENT)) {
            Token op = advance();
            Expr right = parseUnary();
            left = new BinaryExpr(op.text, left, right, op.line, op.col);
        }
        return left;
    }

    private Expr parseUnary() {
        Token t = peek();
        if (match(TokenKind.MINUS)) return new UnaryExpr("-", parseUnary(), t.line, t.col);
        if (match(TokenKind.BANG) || match(TokenKind.NOT)) return new UnaryExpr("!", parseUnary(), t.line, t.col);
        if (match(TokenKind.TILDE)) return new UnaryExpr("~", parseUnary(), t.line, t.col);
        if (match(TokenKind.MOVE)) {
            Token v = expect(TokenKind.IDENT, "Expected variable identifier after 'move'");
            return new MoveExpr(v.text, t.line, t.col);
        }
        return parsePrimary();
    }

    private Expr parsePrimary() {
        Token t = peek();
        if (match(TokenKind.INT_LIT)) {
            String raw = t.text;
            boolean explicitLong = raw.endsWith("L") || raw.endsWith("l");
            long val = parseLongLiteral(raw);
            return new IntLitExpr(val, explicitLong, t.line, t.col);
        }
        if (match(TokenKind.FLOAT_LIT)) {
            String raw = t.text.replace("_", "");
            boolean explicitFloat = raw.endsWith("f") || raw.endsWith("F");
            String cleaned = (explicitFloat || raw.endsWith("d") || raw.endsWith("D"))
                    ? raw.substring(0, raw.length() - 1) : raw;
            return new FloatLitExpr(Double.parseDouble(cleaned), explicitFloat, t.line, t.col);
        }
        if (match(TokenKind.TRUE)) return new BoolLitExpr(true, t.line, t.col);
        if (match(TokenKind.FALSE)) return new BoolLitExpr(false, t.line, t.col);
        if (match(TokenKind.COLOR_LIT)) {
            return new ColorLitExpr(parseColorLiteralAbgr(t.text), t.text, t.line, t.col);
        }
        if (match(TokenKind.STRING_LIT)) {
            return new StringLitExpr(t.text, t.line, t.col);
        }
        if (match(TokenKind.SIZEOF)) {
            expect(TokenKind.LPAREN, "Expected '(' after 'sizeof'");
            String sName = expect(TokenKind.IDENT, "Expected struct name in sizeof(...)").text;
            expect(TokenKind.RPAREN, "Expected ')' after sizeof(...)");
            return new SizeofExpr(sName, t.line, t.col);
        }
        if (match(TokenKind.OFFSETOF)) {
            expect(TokenKind.LPAREN, "Expected '(' after 'offsetof'");
            String sName = expect(TokenKind.IDENT, "Expected struct name in offsetof(...)").text;
            expect(TokenKind.COMMA, "Expected ',' in offsetof(Struct, field)");
            String fName = expect(TokenKind.IDENT, "Expected field name in offsetof(...)").text;
            expect(TokenKind.RPAREN, "Expected ')' after offsetof(...)");
            return new OffsetofExpr(sName, fName, t.line, t.col);
        }
        if (t.kind == TokenKind.TYPE_I8 || t.kind == TokenKind.TYPE_I16 || t.kind == TokenKind.TYPE_I32
                || t.kind == TokenKind.TYPE_I64 || t.kind == TokenKind.TYPE_F32
                || t.kind == TokenKind.TYPE_F64 || t.kind == TokenKind.TYPE_PTR
                || t.kind == TokenKind.TYPE_COLOR) {
            advance();
            expect(TokenKind.LPAREN, "Expected '(' for cast " + t.text + "(...)");
            Expr inner = parseExpr();
            expect(TokenKind.RPAREN, "Expected ')' after cast");
            BaseType bt;
            switch (t.kind) {
                case TYPE_I8: bt = BaseType.I8; break;
                case TYPE_I16: bt = BaseType.I16; break;
                case TYPE_I32: bt = BaseType.I32; break;
                case TYPE_I64: bt = BaseType.I64; break;
                case TYPE_F32: bt = BaseType.F32; break;
                case TYPE_F64: bt = BaseType.F64; break;
                case TYPE_COLOR: bt = BaseType.COLOR; break;
                default: bt = BaseType.PTR; break;
            }
            return new CastExpr(bt, inner, t.line, t.col);
        }
        if (match(TokenKind.LPAREN)) {
            Expr inner = parseExpr();
            expect(TokenKind.RPAREN, "Expected ')'");
            return inner;
        }
        if (match(TokenKind.IDENT)) {
            // Struct literal: `Vec3 { x: 1.0f, y: 2.0f, z: 3.0f }`
            if (knownStructs.contains(t.text) && check(TokenKind.LBRACE)) {
                advance(); // {
                skipSeparators();
                Map<String, Expr> inits = new LinkedHashMap<String, Expr>();
                while (!check(TokenKind.RBRACE) && !isAtEnd()) {
                    String fName = expect(TokenKind.IDENT, "Expected field name in struct literal").text;
                    expect(TokenKind.COLON, "Expected ':' after field name");
                    Expr fVal = parseExpr();
                    inits.put(fName, fVal);
                    match(TokenKind.COMMA);
                    skipSeparators();
                }
                expect(TokenKind.RBRACE, "Expected '}' after struct literal");
                return new StructLitExpr(t.text, inits, t.line, t.col);
            }
            if (match(TokenKind.LPAREN)) {
                List<Expr> args = parseArgList();
                return new CallExpr(t.text, args, t.line, t.col);
            }
            if (match(TokenKind.LBRACKET)) {
                Expr idxExpr = parseExpr();
                expect(TokenKind.RBRACKET, "Expected ']'");
                return new IndexGetExpr(t.text, idxExpr, t.line, t.col);
            }
            if (match(TokenKind.DOT)) {
                String fieldName = expect(TokenKind.IDENT, "Expected field or variant name after '.'").text;
                return new FieldGetExpr(t.text, fieldName, t.line, t.col);
            }
            return new VarRefExpr(t.text, t.line, t.col);
        }
        throw new LyntraCompileException("E0020", fileName, t.line, t.col, "Unexpected token in expression: " + t);
    }

    private List<Expr> parseArgList() {
        List<Expr> args = new ArrayList<Expr>();
        skipNewlines();
        if (!check(TokenKind.RPAREN)) {
            do {
                skipNewlines();
                if (check(TokenKind.RPAREN)) break;
                args.add(parseExpr());
                skipNewlines();
            } while (match(TokenKind.COMMA));
        }
        expect(TokenKind.RPAREN, "Expected ')' after argument list");
        return args;
    }

    private static final int[] MC_CHAT_PALETTE_RGB = {
            0x000000, 0x0000AA, 0x00AA00, 0x00AAAA,
            0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA,
            0x555555, 0x5555FF, 0x55FF55, 0x55FFFF,
            0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF
    };

    /** Parses `#RRGGBB`, `#RRGGBBAA`, or Minecraft `§0..§f` into native little-endian ABGR int32! */
    private static int parseColorLiteralAbgr(String raw) {
        if (raw.charAt(0) == '\u00A7') {
            int idx = Character.digit(raw.charAt(1), 16) & 15;
            int rgb = MC_CHAT_PALETTE_RGB[idx];
            int r = (rgb >>> 16) & 255;
            int g = (rgb >>> 8) & 255;
            int b = rgb & 255;
            return r | (g << 8) | (b << 16) | (255 << 24);
        }
        String hex = raw.substring(1);
        int r = Integer.parseInt(hex.substring(0, 2), 16);
        int g = Integer.parseInt(hex.substring(2, 4), 16);
        int b = Integer.parseInt(hex.substring(4, 6), 16);
        int a = hex.length() == 8 ? Integer.parseInt(hex.substring(6, 8), 16) : 255;
        return r | (g << 8) | (b << 16) | (a << 24);
    }

    private static String deriveDefaultModuleName(String rawFile) {
        String base = rawFile != null ? rawFile : "LyntraMain";
        int slash = Math.max(base.lastIndexOf('/'), base.lastIndexOf('\\'));
        if (slash >= 0) base = base.substring(slash + 1);
        int dot = base.indexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        StringBuilder sb = new StringBuilder();
        boolean cap = true;
        for (int i = 0; i < base.length(); i++) {
            char c = base.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                sb.append(cap ? Character.toUpperCase(c) : c);
                cap = false;
            } else {
                cap = true;
            }
        }
        if (sb.length() == 0 || !Character.isLetter(sb.charAt(0))) {
            sb.insert(0, "Lyntra");
        }
        return sb.toString();
    }

    private static long parseLongLiteral(String raw) {
        String s = raw.replace("_", "");
        if (s.endsWith("L") || s.endsWith("l")) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.startsWith("0x") || s.startsWith("0X")) {
            return Long.parseUnsignedLong(s.substring(2), 16);
        }
        if (s.startsWith("0b") || s.startsWith("0B")) {
            return Long.parseUnsignedLong(s.substring(2), 2);
        }
        return Long.parseLong(s);
    }

    private static boolean isAssignOp(TokenKind k) {
        return k == TokenKind.EQ || k == TokenKind.PLUS_EQ || k == TokenKind.MINUS_EQ
                || k == TokenKind.STAR_EQ || k == TokenKind.SLASH_EQ
                || k == TokenKind.AMP_EQ || k == TokenKind.PIPE_EQ || k == TokenKind.CARET_EQ
                || k == TokenKind.SHL_EQ || k == TokenKind.SHR_EQ || k == TokenKind.USHR_EQ;
    }

    private void skipNewlines() {
        while (check(TokenKind.NEWLINE)) advance();
    }

    private void skipSeparators() {
        while (check(TokenKind.NEWLINE) || check(TokenKind.SEMI)) advance();
    }

    private boolean isAtEnd() { return peek().kind == TokenKind.EOF; }
    private Token peek() { return tokens.get(idx); }
    private Token peekAt(int offset) {
        int i = idx + offset;
        return i < tokens.size() ? tokens.get(i) : tokens.get(tokens.size() - 1);
    }
    private boolean check(TokenKind k) { return peek().kind == k; }
    private Token advance() {
        Token t = tokens.get(idx);
        if (idx + 1 < tokens.size()) idx++;
        return t;
    }
    private boolean match(TokenKind k) {
        if (check(k)) { advance(); return true; }
        return false;
    }
    private Token expect(TokenKind k, String msg) {
        Token t = peek();
        if (t.kind != k) {
            throw new LyntraCompileException("E0021", fileName, t.line, t.col, msg + " (found " + t + ")");
        }
        return advance();
    }
}
