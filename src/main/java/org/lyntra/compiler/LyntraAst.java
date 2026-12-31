package org.lyntra.compiler;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Typed AST and Ownership/Type System for Lyntra 1.0 ("JVM-Breaker Edition").
 *
 * Adds:
 *  - Scalarized zero-allocation stack `struct` value types + deterministic `sizeof`/`offsetof` off-heap layout
 *  - Zero-alloc integer-backed `enum` types
 *  - First-class 64-bit native off-heap `ptr` type + `i8`/`i16`
 *  - `unsafe { ... }` blocks (checked by Rust E0133!)
 *  - Hardware annotations: `@native`, `@simd`, `@unroll(N)`, `@bounds_unchecked`, `@inline`
 *  - Python ternary `a if cond else b`, stepped/inclusive ranges, multi-pattern `match`
 */
public final class LyntraAst {
    private LyntraAst() {
    }

    public enum Ownership {
        VALUE,         // Copy primitive / scalarized struct / enum / ptr
        OWNED,         // Rust-style unique ownership (own T[] — supports `move`, enforces E0382!)
        BORROW_SHARED, // Rust-style immutable shared borrow (&T[] — read-only, enforces E0502!)
        BORROW_MUT     // Rust-style exclusive mutable borrow (&mut T[] — read/write, no alias!)
    }

    public enum BaseType {
        I8("B", 1),
        I16("S", 2),
        I32("I", 4),
        I64("J", 8),
        F32("F", 4),
        F64("D", 8),
        BOOL("Z", 1),
        PTR("J", 8),     // Raw 64-bit off-heap memory address (native uintptr_t / JVM long)
        COLOR("I", 4),   // First-class 32-bit packed ABGR color (#RRGGBB / #RRGGBBAA / §0-§f)
        STR("Ljava/lang/String;", 8), // UTF-8 string value
        ENUM("I", 4),    // Zero-alloc typed int-backed enum
        STRUCT(null, 0), // Zero-alloc scalarized stack value struct
        VOID("V", 0);

        public final String jvmDesc;
        public final int byteSize;

        BaseType(String jvmDesc, int byteSize) {
            this.jvmDesc = jvmDesc;
            this.byteSize = byteSize;
        }

        public boolean isWide() {
            return this == I64 || this == F64 || this == PTR;
        }

        public boolean isSubInt() {
            return this == I8 || this == I16;
        }

        public boolean isInt32Jvm() {
            return this == I8 || this == I16 || this == I32 || this == ENUM || this == COLOR;
        }

        public boolean isIntLike() {
            return this == I8 || this == I16 || this == I32 || this == I64;
        }

        public boolean isFloatLike() {
            return this == F32 || this == F64;
        }

        public boolean isNumeric() {
            return isIntLike() || isFloatLike();
        }
    }

    public static final class LyntraType {
        public final BaseType base;
        public final boolean isArray;
        public final Ownership ownership;
        public final String typeName; // non-null for STRUCT and ENUM

        public LyntraType(BaseType base, boolean isArray, Ownership ownership) {
            this(base, isArray, ownership, null);
        }

        public LyntraType(BaseType base, boolean isArray, Ownership ownership, String typeName) {
            this.base = base;
            this.isArray = isArray;
            this.ownership = ownership;
            this.typeName = typeName;
        }

        public static LyntraType prim(BaseType b) {
            return new LyntraType(b, false, Ownership.VALUE, null);
        }

        public static LyntraType structType(String name) {
            return new LyntraType(BaseType.STRUCT, false, Ownership.VALUE, name);
        }

        public static LyntraType enumType(String name) {
            return new LyntraType(BaseType.ENUM, false, Ownership.VALUE, name);
        }

        public boolean isStruct() {
            return !isArray && base == BaseType.STRUCT;
        }

        public boolean isEnum() {
            return !isArray && base == BaseType.ENUM;
        }

        public String jvmDescriptor() {
            if (isArray) {
                return "[" + base.jvmDesc;
            }
            return base.jvmDesc;
        }

        public boolean isWideSlot() {
            return !isArray && base.isWide();
        }

        public boolean sameRuntimeType(LyntraType other) {
            if (other == null || this.base != other.base || this.isArray != other.isArray) {
                return false;
            }
            if (this.base == BaseType.STRUCT || this.base == BaseType.ENUM) {
                return this.typeName != null && this.typeName.equals(other.typeName);
            }
            return true;
        }

        @Override
        public String toString() {
            if (isStruct() || isEnum()) {
                return typeName;
            }
            if (!isArray) {
                return base.name().toLowerCase();
            }
            String prefix = ownership == Ownership.BORROW_SHARED ? "&"
                    : (ownership == Ownership.BORROW_MUT ? "&mut " : "own ");
            return prefix + base.name().toLowerCase() + "[]";
        }
    }

    public static final class Annotation {
        public final String name;
        public final int intArg;
        public final int line;
        public final int col;

        public Annotation(String name, int intArg, int line, int col) {
            this.name = name;
            this.intArg = intArg;
            this.line = line;
            this.col = col;
        }
    }

    public static final class StructField {
        public final String name;
        public final LyntraType type;
        public final int byteOffset;
        public final int byteSize;
        public final int line;
        public final int col;

        public StructField(String name, LyntraType type, int byteOffset, int byteSize, int line, int col) {
            this.name = name;
            this.type = type;
            this.byteOffset = byteOffset;
            this.byteSize = byteSize;
            this.line = line;
            this.col = col;
        }
    }

    public static final class StructDecl {
        public final String name;
        public final List<StructField> fields;
        public final int totalBytes;
        public final int line;
        public final int col;

        public StructDecl(String name, List<StructField> fields, int totalBytes, int line, int col) {
            this.name = name;
            this.fields = fields;
            this.totalBytes = totalBytes;
            this.line = line;
            this.col = col;
        }

        public StructField getField(String fName) {
            for (StructField sf : fields) {
                if (sf.name.equals(fName)) {
                    return sf;
                }
            }
            return null;
        }
    }

    public static final class EnumDecl {
        public final String name;
        public final Map<String, Integer> variants;
        public final int line;
        public final int col;

        public EnumDecl(String name, Map<String, Integer> variants, int line, int col) {
            this.name = name;
            this.variants = variants;
            this.line = line;
            this.col = col;
        }
    }

    public static final class ModuleNode {
        public final String moduleName;
        public final List<ConstDecl> consts;
        public final List<StructDecl> structs;
        public final List<EnumDecl> enums;
        public final List<FnDecl> functions;

        public ModuleNode(
                String moduleName,
                List<ConstDecl> consts,
                List<StructDecl> structs,
                List<EnumDecl> enums,
                List<FnDecl> functions
        ) {
            this.moduleName = moduleName;
            this.consts = consts;
            this.structs = structs != null ? structs : Collections.<StructDecl>emptyList();
            this.enums = enums != null ? enums : Collections.<EnumDecl>emptyList();
            this.functions = functions;
        }
    }

    public static final class ConstDecl {
        public final boolean isPublic;
        public final String name;
        public LyntraType type; // optional in syntax (`constant X be 10`); resolved during type-check
        public final Expr value;
        public final int line;
        public final int col;

        public ConstDecl(String name, LyntraType type, Expr value, int line, int col) {
            this(true, name, type, value, line, col);
        }

        public ConstDecl(boolean isPublic, String name, LyntraType type, Expr value, int line, int col) {
            this.isPublic = isPublic;
            this.name = name;
            this.type = type;
            this.value = value;
            this.line = line;
            this.col = col;
        }
    }

    public static final class Param {
        public final String name;
        public final LyntraType type;
        public final boolean mutable;
        public final int line;
        public final int col;

        public Param(String name, LyntraType type, boolean mutable, int line, int col) {
            this.name = name;
            this.type = type;
            this.mutable = mutable;
            this.line = line;
            this.col = col;
        }
    }

    public static final class FnDecl {
        public final boolean isPublic;
        public final String name;
        public final List<Param> params;
        public final LyntraType returnType;
        public final BlockStmt body;
        public final List<Annotation> annotations;
        public final boolean isNative;
        public final boolean isHotC2;
        public final boolean isSimd;
        public final boolean isInline;
        public final boolean isBoundsUnchecked;
        public final int unrollFactor;
        public final int line;
        public final int col;

        public FnDecl(
                boolean isPublic,
                String name,
                List<Param> params,
                LyntraType returnType,
                BlockStmt body,
                List<Annotation> annotations,
                int line,
                int col
        ) {
            this.isPublic = isPublic;
            this.name = name;
            this.params = params;
            this.returnType = returnType;
            this.body = body;
            this.annotations = annotations != null ? annotations : Collections.<Annotation>emptyList();
            boolean nat = false, hotC2 = false, simd = false, inl = false, bu = false;
            int uf = 1;
            for (Annotation a : this.annotations) {
                if ("native".equals(a.name)) nat = true;
                else if ("hot_c2".equals(a.name) || "fast_jvm".equals(a.name)) hotC2 = true;
                else if ("simd".equals(a.name)) simd = true;
                else if ("inline".equals(a.name)) inl = true;
                else if ("bounds_unchecked".equals(a.name)) bu = true;
                else if ("unroll".equals(a.name) && a.intArg > 1) uf = Math.min(8, a.intArg);
            }
            this.isNative = nat;
            this.isHotC2 = hotC2;
            this.isSimd = simd;
            this.isInline = inl;
            this.isBoundsUnchecked = bu;
            this.unrollFactor = uf;
            this.line = line;
            this.col = col;
        }

        public String jvmDescriptor() {
            StringBuilder sb = new StringBuilder("(");
            for (Param p : params) {
                sb.append(p.type.jvmDescriptor());
            }
            sb.append(")").append(returnType.jvmDescriptor());
            return sb.toString();
        }
    }

    // -------------------------------------------------------------------------
    // Statements
    // -------------------------------------------------------------------------

    public abstract static class Stmt {
        public final int line;
        public final int col;

        protected Stmt(int line, int col) {
            this.line = line;
            this.col = col;
        }
    }

    public static final class BlockStmt extends Stmt {
        public final List<Stmt> stmts;

        public BlockStmt(List<Stmt> stmts, int line, int col) {
            super(line, col);
            this.stmts = stmts;
        }
    }

    public static final class UnsafeBlockStmt extends Stmt {
        public final BlockStmt body;

        public UnsafeBlockStmt(BlockStmt body, int line, int col) {
            super(line, col);
            this.body = body;
        }
    }

    public static final class VarDeclStmt extends Stmt {
        public final String name;
        public final boolean mutable;
        public final LyntraType declaredType;
        public final Expr init;
        public LyntraType resolvedType;

        public VarDeclStmt(String name, boolean mutable, LyntraType declaredType, Expr init, int line, int col) {
            super(line, col);
            this.name = name;
            this.mutable = mutable;
            this.declaredType = declaredType;
            this.init = init;
        }
    }

    public static final class AssignStmt extends Stmt {
        public final String target;
        public final String op; // "=", "+=", "-=", "*=", "/=", "&=", "|=", "^=", "<<=", ">>=", ">>>="
        public final Expr value;

        public AssignStmt(String target, String op, Expr value, int line, int col) {
            super(line, col);
            this.target = target;
            this.op = op;
            this.value = value;
        }
    }

    public static final class FieldAssignStmt extends Stmt {
        public final String targetVar;
        public final String fieldName;
        public final String op;
        public final Expr value;
        public LyntraType resolvedFieldType;

        public FieldAssignStmt(String targetVar, String fieldName, String op, Expr value, int line, int col) {
            super(line, col);
            this.targetVar = targetVar;
            this.fieldName = fieldName;
            this.op = op;
            this.value = value;
        }
    }

    public static final class IndexAssignStmt extends Stmt {
        public final String arrayName;
        public final Expr index;
        public final String op;
        public final Expr value;
        public boolean uncheckedFast;

        public IndexAssignStmt(String arrayName, Expr index, String op, Expr value, int line, int col) {
            super(line, col);
            this.arrayName = arrayName;
            this.index = index;
            this.op = op;
            this.value = value;
        }
    }

    public static final class IfBranch {
        public final Expr condition;
        public final BlockStmt body;

        public IfBranch(Expr condition, BlockStmt body) {
            this.condition = condition;
            this.body = body;
        }
    }

    public static final class IfStmt extends Stmt {
        public final List<IfBranch> branches;
        public final BlockStmt elseBody;

        public IfStmt(List<IfBranch> branches, BlockStmt elseBody, int line, int col) {
            super(line, col);
            this.branches = branches;
            this.elseBody = elseBody;
        }
    }

    public static final class WhileStmt extends Stmt {
        public final Expr condition;
        public final BlockStmt body;

        public WhileStmt(Expr condition, BlockStmt body, int line, int col) {
            super(line, col);
            this.condition = condition;
            this.body = body;
        }
    }

    public static final class ForRangeStmt extends Stmt {
        public final String varName;
        public final Expr startExpr;
        public final Expr endExpr;
        public final Expr stepExpr; // nullable -> default 1
        public final boolean inclusive; // true for a..=b
        public final int unrollFactor; // 1 = none, 2/4/8 via @unroll(N)
        public final BlockStmt body;

        public ForRangeStmt(
                String varName,
                Expr startExpr,
                Expr endExpr,
                Expr stepExpr,
                boolean inclusive,
                int unrollFactor,
                BlockStmt body,
                int line,
                int col
        ) {
            super(line, col);
            this.varName = varName;
            this.startExpr = startExpr;
            this.endExpr = endExpr;
            this.stepExpr = stepExpr;
            this.inclusive = inclusive;
            this.unrollFactor = unrollFactor;
            this.body = body;
        }
    }

    public static final class MatchPattern {
        public final boolean isEnumRef;
        public final int literalValue;
        public final String enumName;
        public final String variantName;
        public int resolvedValue;

        public MatchPattern(int literalValue) {
            this.isEnumRef = false;
            this.literalValue = literalValue;
            this.enumName = null;
            this.variantName = null;
            this.resolvedValue = literalValue;
        }

        public MatchPattern(String enumName, String variantName) {
            this.isEnumRef = true;
            this.literalValue = 0;
            this.enumName = enumName;
            this.variantName = variantName;
        }
    }

    public static final class MatchArm {
        public final boolean isWildcard;
        public final List<MatchPattern> patterns;
        public final BlockStmt body;

        public MatchArm(boolean isWildcard, List<MatchPattern> patterns, BlockStmt body) {
            this.isWildcard = isWildcard;
            this.patterns = patterns != null ? patterns : Collections.<MatchPattern>emptyList();
            this.body = body;
        }
    }

    public static final class MatchStmt extends Stmt {
        public final Expr subject;
        public final List<MatchArm> arms;

        public MatchStmt(Expr subject, List<MatchArm> arms, int line, int col) {
            super(line, col);
            this.subject = subject;
            this.arms = arms;
        }
    }

    public static final class DeferStmt extends Stmt {
        public final BlockStmt body;

        public DeferStmt(BlockStmt body, int line, int col) {
            super(line, col);
            this.body = body;
        }
    }

    public static final class GoSpawnStmt extends Stmt {
        public final String fnName;
        public final List<Expr> args;

        public GoSpawnStmt(String fnName, List<Expr> args, int line, int col) {
            super(line, col);
            this.fnName = fnName;
            this.args = args;
        }
    }

    public static final class ReturnStmt extends Stmt {
        public final Expr value;

        public ReturnStmt(Expr value, int line, int col) {
            super(line, col);
            this.value = value;
        }
    }

    public static final class BreakStmt extends Stmt {
        public BreakStmt(int line, int col) { super(line, col); }
    }

    public static final class ContinueStmt extends Stmt {
        public ContinueStmt(int line, int col) { super(line, col); }
    }

    public static final class ExprStmt extends Stmt {
        public final Expr expr;

        public ExprStmt(Expr expr, int line, int col) {
            super(line, col);
            this.expr = expr;
        }
    }

    // -------------------------------------------------------------------------
    // Expressions
    // -------------------------------------------------------------------------

    public abstract static class Expr {
        public final int line;
        public final int col;
        public LyntraType resolvedType;

        protected Expr(int line, int col) {
            this.line = line;
            this.col = col;
        }
    }

    public static final class IntLitExpr extends Expr {
        public final long rawValue;
        public final boolean explicitLong;

        public IntLitExpr(long rawValue, boolean explicitLong, int line, int col) {
            super(line, col);
            this.rawValue = rawValue;
            this.explicitLong = explicitLong;
        }
    }

    public static final class FloatLitExpr extends Expr {
        public final double rawValue;
        public final boolean explicitFloat;

        public FloatLitExpr(double rawValue, boolean explicitFloat, int line, int col) {
            super(line, col);
            this.rawValue = rawValue;
            this.explicitFloat = explicitFloat;
        }
    }

    public static final class BoolLitExpr extends Expr {
        public final boolean value;

        public BoolLitExpr(boolean value, int line, int col) {
            super(line, col);
            this.value = value;
        }
    }

    /** Native Color Literal (`#RRGGBB`, `#RRGGBBAA`, or Minecraft `§0..§f`), stored as packed ABGR int32! */
    public static final class ColorLitExpr extends Expr {
        public final int abgrValue;
        public final String rawText;

        public ColorLitExpr(int abgrValue, String rawText, int line, int col) {
            super(line, col);
            this.abgrValue = abgrValue;
            this.rawText = rawText;
        }
    }

    /** UTF-8 String Literal (`"Hello, Lyntra!"`). */
    public static final class StringLitExpr extends Expr {
        public final String value;

        public StringLitExpr(String value, int line, int col) {
            super(line, col);
            this.value = value;
        }
    }

    public static final class VarRefExpr extends Expr {
        public final String name;

        public VarRefExpr(String name, int line, int col) {
            super(line, col);
            this.name = name;
        }
    }

    public static final class MoveExpr extends Expr {
        public final String varName;

        public MoveExpr(String varName, int line, int col) {
            super(line, col);
            this.varName = varName;
        }
    }

    public static final class StructLitExpr extends Expr {
        public final String structName;
        public final Map<String, Expr> fieldInits;

        public StructLitExpr(String structName, Map<String, Expr> fieldInits, int line, int col) {
            super(line, col);
            this.structName = structName;
            this.fieldInits = fieldInits;
        }
    }

    public static final class FieldGetExpr extends Expr {
        public final String targetName;
        public final String fieldName;
        public boolean isEnumVariant;
        public int resolvedEnumValue;

        public FieldGetExpr(String targetName, String fieldName, int line, int col) {
            super(line, col);
            this.targetName = targetName;
            this.fieldName = fieldName;
        }
    }

    public static final class SizeofExpr extends Expr {
        public final String structName;
        public int resolvedBytes;

        public SizeofExpr(String structName, int line, int col) {
            super(line, col);
            this.structName = structName;
        }
    }

    public static final class OffsetofExpr extends Expr {
        public final String structName;
        public final String fieldName;
        public int resolvedOffset;

        public OffsetofExpr(String structName, String fieldName, int line, int col) {
            super(line, col);
            this.structName = structName;
            this.fieldName = fieldName;
        }
    }

    public static final class TernaryExpr extends Expr {
        public final Expr thenExpr;
        public final Expr condExpr;
        public final Expr elseExpr;

        public TernaryExpr(Expr thenExpr, Expr condExpr, Expr elseExpr, int line, int col) {
            super(line, col);
            this.thenExpr = thenExpr;
            this.condExpr = condExpr;
            this.elseExpr = elseExpr;
        }
    }

    public static final class UnaryExpr extends Expr {
        public final String op; // "-", "!", "~"
        public final Expr operand;

        public UnaryExpr(String op, Expr operand, int line, int col) {
            super(line, col);
            this.op = op;
            this.operand = operand;
        }
    }

    public static final class BinaryExpr extends Expr {
        public final String op;
        public final Expr left;
        public final Expr right;

        public BinaryExpr(String op, Expr left, Expr right, int line, int col) {
            super(line, col);
            this.op = op;
            this.left = left;
            this.right = right;
        }
    }

    public static final class IndexGetExpr extends Expr {
        public final String arrayName;
        public final Expr index;
        public boolean uncheckedFast;

        public IndexGetExpr(String arrayName, Expr index, int line, int col) {
            super(line, col);
            this.arrayName = arrayName;
            this.index = index;
        }
    }

    public static final class CallExpr extends Expr {
        public final String name;
        public final List<Expr> args;

        public CallExpr(String name, List<Expr> args, int line, int col) {
            super(line, col);
            this.name = name;
            this.args = args;
        }
    }

    public static final class CastExpr extends Expr {
        public final BaseType target;
        public final Expr value;

        public CastExpr(BaseType target, Expr value, int line, int col) {
            super(line, col);
            this.target = target;
            this.value = value;
        }
    }
}
