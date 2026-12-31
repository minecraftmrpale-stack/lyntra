package org.lyntra.compiler;

import org.lyntra.compiler.LyntraAst.*;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Static Type Checker + Rust-Grade Ownership, Borrow & Unsafe Checker for Lyntra 1.0 ("JVM-Breaker Edition").
 *
 * Compile-time safety invariants enforced BEFORE emitting JVM bytecode OR C23 SIMD machine code:
 *  - E0133: Raw pointer, off-heap arena, and unchecked array intrinsics REQUIRE an `unsafe { ... }` block
 *  - E0384: Cannot reassign immutable `let` binding, immutable parameter, or immutable struct field
 *  - E0382: Use of moved value after `move var` (owned array transfer)
 *  - E0502: Mutating an immutable shared borrow (`&T[]`) OR passing the same buffer simultaneously
 *           to a `&mut T[]` parameter and another argument (Rust aliasing violation — enables C23 `restrict`!)
 *  - E0308: Strict static typing across i8/i16/i32/i64/f32/f64/bool/ptr/struct/enum/arrays
 *  - E0425: Undefined identifier, struct field, or enum variant
 */
public final class LyntraSemanticAndBorrowChecker {
    public static final class Symbol {
        public final String name;
        public final LyntraType type;
        public final boolean mutable;
        public final boolean isConst;
        public boolean moved;

        Symbol(String name, LyntraType type, boolean mutable, boolean isConst) {
            this.name = name;
            this.type = type;
            this.mutable = mutable;
            this.isConst = isConst;
            this.moved = false;
        }
    }

    private final String fileName;
    private final Map<String, ConstDecl> consts = new LinkedHashMap<String, ConstDecl>();
    private final Map<String, StructDecl> structs = new LinkedHashMap<String, StructDecl>();
    private final Map<String, EnumDecl> enums = new LinkedHashMap<String, EnumDecl>();
    private final Map<String, FnDecl> functions = new LinkedHashMap<String, FnDecl>();
    private final Deque<Map<String, Symbol>> scopes = new ArrayDeque<Map<String, Symbol>>();
    private FnDecl currentFn;
    private int loopDepth = 0;
    private int unsafeDepth = 0;

    public LyntraSemanticAndBorrowChecker(String fileName) {
        this.fileName = fileName != null ? fileName : "<memory.lyn>";
    }

    public void checkModule(ModuleNode mod) {
        for (StructDecl sd : mod.structs) {
            if (structs.containsKey(sd.name) || enums.containsKey(sd.name)) {
                throw new LyntraCompileException("E0428", fileName, sd.line, sd.col, "Duplicate type '" + sd.name + "'");
            }
            Set<String> seenFields = new HashSet<String>();
            for (StructField sf : sd.fields) {
                if (!seenFields.add(sf.name)) {
                    throw new LyntraCompileException("E0428", fileName, sf.line, sf.col,
                            "Duplicate field '" + sf.name + "' in struct '" + sd.name + "'");
                }
            }
            structs.put(sd.name, sd);
        }
        for (EnumDecl ed : mod.enums) {
            if (structs.containsKey(ed.name) || enums.containsKey(ed.name)) {
                throw new LyntraCompileException("E0428", fileName, ed.line, ed.col, "Duplicate type '" + ed.name + "'");
            }
            enums.put(ed.name, ed);
        }
        for (ConstDecl c : mod.consts) {
            if (consts.containsKey(c.name)) {
                throw new LyntraCompileException("E0428", fileName, c.line, c.col, "Duplicate const '" + c.name + "'");
            }
            LyntraType vt = checkExpr(c.value, c.type);
            if (c.type == null) {
                if (vt == null || vt.isArray || vt.isStruct() || vt.base == BaseType.VOID) {
                    throw new LyntraCompileException("E0308", fileName, c.line, c.col,
                            "Constant '" + c.name + "' must be a scalar, color, enum, or text value, got " + vt);
                }
                c.type = vt;
            } else if (!c.type.sameRuntimeType(vt)) {
                throw new LyntraCompileException("E0308", fileName, c.line, c.col,
                        "Const '" + c.name + "' declared as " + c.type + " but initialized with " + vt);
            }
            consts.put(c.name, c);
        }
        for (FnDecl fn : mod.functions) {
            if (functions.containsKey(fn.name)) {
                throw new LyntraCompileException("E0428", fileName, fn.line, fn.col, "Duplicate function '" + fn.name + "'");
            }
            for (Param p : fn.params) {
                if (p.type.isStruct()) {
                    throw new LyntraCompileException("E0016", fileName, p.line, p.col,
                            "Scalarized stack struct '" + p.type.typeName + "' cannot cross JVM method ABI; pass flat primitives or off-heap 'ptr'");
                }
            }
            if (fn.returnType.isStruct()) {
                throw new LyntraCompileException("E0016", fileName, fn.line, fn.col,
                        "Scalarized stack struct '" + fn.returnType.typeName + "' cannot cross JVM method ABI; write to off-heap 'ptr' or return primitive");
            }
            functions.put(fn.name, fn);
        }
        for (FnDecl fn : mod.functions) {
            checkFunction(fn);
        }
    }

    private void checkFunction(FnDecl fn) {
        this.currentFn = fn;
        this.loopDepth = 0;
        this.unsafeDepth = 0;
        scopes.clear();
        pushScope();
        for (Param p : fn.params) {
            declare(p.name, p.type, p.mutable, false, p.line, p.col);
        }
        checkBlock(fn.body, false);
        popScope();
        this.currentFn = null;
    }

    private void checkBlock(BlockStmt block, boolean newScope) {
        if (newScope) pushScope();
        for (Stmt s : block.stmts) {
            checkStmt(s);
        }
        if (newScope) popScope();
    }

    private void checkStmt(Stmt stmt) {
        if (stmt instanceof BlockStmt) {
            checkBlock((BlockStmt) stmt, true);
        } else if (stmt instanceof UnsafeBlockStmt) {
            unsafeDepth++;
            checkBlock(((UnsafeBlockStmt) stmt).body, true);
            unsafeDepth--;
        } else if (stmt instanceof VarDeclStmt) {
            VarDeclStmt v = (VarDeclStmt) stmt;
            LyntraType initType = checkExpr(v.init, v.declaredType);
            if (v.declaredType != null) {
                if (!v.declaredType.sameRuntimeType(initType)) {
                    throw new LyntraCompileException("E0308", fileName, v.line, v.col,
                            "Cannot initialize '" + v.name + "' of type " + v.declaredType + " with " + initType);
                }
                v.resolvedType = v.declaredType;
            } else {
                v.resolvedType = initType;
            }
            declare(v.name, v.resolvedType, v.mutable, false, v.line, v.col);
        } else if (stmt instanceof AssignStmt) {
            AssignStmt a = (AssignStmt) stmt;
            Symbol sym = lookup(a.target, a.line, a.col);
            if (sym.isConst || !sym.mutable) {
                throw new LyntraCompileException("E0384", fileName, a.line, a.col,
                        "Cannot assign to immutable binding '" + a.target + "' (declare with 'let mut' or ':=')");
            }
            if (sym.moved) {
                throw new LyntraCompileException("E0382", fileName, a.line, a.col,
                        "Cannot assign to moved value '" + a.target + "'");
            }
            if (isShiftAssignOp(a.op)) {
                if (sym.type.isArray || !sym.type.base.isIntLike()) {
                    throw new LyntraCompileException("E0308", fileName, a.line, a.col,
                            "Shift-assign '" + a.op + "' requires integer target");
                }
                LyntraType st = checkExpr(a.value, LyntraType.prim(BaseType.I32));
                if (st.isArray || st.base != BaseType.I32) {
                    throw new LyntraCompileException("E0308", fileName, a.line, a.col,
                            "Shift-assign amount must be i32, got " + st);
                }
            } else {
                if (!"=".equals(a.op)) {
                    if (sym.type.isArray || !sym.type.base.isNumeric()) {
                        throw new LyntraCompileException("E0308", fileName, a.line, a.col,
                                "Compound assignment '" + a.op + "' requires numeric variable, got " + sym.type);
                    }
                    if (("&=".equals(a.op) || "|=".equals(a.op) || "^=".equals(a.op)) && !sym.type.base.isIntLike()) {
                        throw new LyntraCompileException("E0308", fileName, a.line, a.col,
                                "Bitwise assignment '" + a.op + "' requires integer variable, got " + sym.type);
                    }
                }
                LyntraType valType = checkExpr(a.value, sym.type);
                if (!sym.type.sameRuntimeType(valType)) {
                    throw new LyntraCompileException("E0308", fileName, a.line, a.col,
                            "Type mismatch in assignment to '" + a.target + "': expected " + sym.type + ", got " + valType);
                }
            }
        } else if (stmt instanceof FieldAssignStmt) {
            FieldAssignStmt fa = (FieldAssignStmt) stmt;
            Symbol sym = lookup(fa.targetVar, fa.line, fa.col);
            if (!sym.type.isStruct()) {
                throw new LyntraCompileException("E0308", fileName, fa.line, fa.col,
                        "Cannot assign field on non-struct '" + fa.targetVar + "' of type " + sym.type);
            }
            if (!sym.mutable) {
                throw new LyntraCompileException("E0384", fileName, fa.line, fa.col,
                        "Cannot mutate field '" + fa.fieldName + "' of immutable struct '" + fa.targetVar + "'");
            }
            StructDecl sd = structs.get(sym.type.typeName);
            StructField sf = sd != null ? sd.getField(fa.fieldName) : null;
            if (sf == null) {
                throw new LyntraCompileException("E0425", fileName, fa.line, fa.col,
                        "Struct '" + sym.type.typeName + "' has no field '" + fa.fieldName + "'");
            }
            LyntraType valType = checkExpr(fa.value, sf.type);
            if (!sf.type.sameRuntimeType(valType)) {
                throw new LyntraCompileException("E0308", fileName, fa.line, fa.col,
                        "Field '" + fa.fieldName + "' expects " + sf.type + ", got " + valType);
            }
            fa.resolvedFieldType = sf.type;
        } else if (stmt instanceof IndexAssignStmt) {
            IndexAssignStmt ia = (IndexAssignStmt) stmt;
            Symbol arr = lookup(ia.arrayName, ia.line, ia.col);
            if (arr.moved) {
                throw new LyntraCompileException("E0382", fileName, ia.line, ia.col,
                        "Use of moved buffer '" + ia.arrayName + "'");
            }
            if (!arr.type.isArray) {
                throw new LyntraCompileException("E0308", fileName, ia.line, ia.col,
                        "Cannot index non-array '" + ia.arrayName + "' of type " + arr.type);
            }
            if (arr.type.ownership == Ownership.BORROW_SHARED) {
                throw new LyntraCompileException("E0502", fileName, ia.line, ia.col,
                        "Cannot mutate shared immutable borrow '&" + arr.type.base.name().toLowerCase()
                                + "[]' ('" + ia.arrayName + "'); use '&mut' or 'own' ownership");
            }
            LyntraType idxType = checkExpr(ia.index, LyntraType.prim(BaseType.I32));
            if (idxType.isArray || idxType.base != BaseType.I32) {
                throw new LyntraCompileException("E0308", fileName, ia.line, ia.col,
                        "Array index must be i32, got " + idxType);
            }
            LyntraType elemType = LyntraType.prim(arr.type.base);
            LyntraType valType = checkExpr(ia.value, elemType);
            if (!elemType.sameRuntimeType(valType)) {
                throw new LyntraCompileException("E0308", fileName, ia.line, ia.col,
                        "Array element assignment mismatch: expected " + elemType + ", got " + valType);
            }
            ia.uncheckedFast = (unsafeDepth > 0) && currentFn != null && currentFn.isBoundsUnchecked
                    && (arr.type.base == BaseType.I32 || arr.type.base == BaseType.I64
                    || arr.type.base == BaseType.F32 || arr.type.base == BaseType.F64);
        } else if (stmt instanceof IfStmt) {
            IfStmt ifs = (IfStmt) stmt;
            for (IfBranch br : ifs.branches) {
                LyntraType ct = checkExpr(br.condition, LyntraType.prim(BaseType.BOOL));
                if (ct.isArray || ct.base != BaseType.BOOL) {
                    throw new LyntraCompileException("E0308", fileName, br.condition.line, br.condition.col,
                            "If condition must be bool, got " + ct);
                }
                checkBlock(br.body, true);
            }
            if (ifs.elseBody != null) {
                checkBlock(ifs.elseBody, true);
            }
        } else if (stmt instanceof WhileStmt) {
            WhileStmt ws = (WhileStmt) stmt;
            LyntraType ct = checkExpr(ws.condition, LyntraType.prim(BaseType.BOOL));
            if (ct.isArray || ct.base != BaseType.BOOL) {
                throw new LyntraCompileException("E0308", fileName, ws.condition.line, ws.condition.col,
                        "While condition must be bool, got " + ct);
            }
            loopDepth++;
            checkBlock(ws.body, true);
            loopDepth--;
        } else if (stmt instanceof ForRangeStmt) {
            ForRangeStmt fr = (ForRangeStmt) stmt;
            LyntraType st = checkExpr(fr.startExpr, LyntraType.prim(BaseType.I32));
            LyntraType et = checkExpr(fr.endExpr, LyntraType.prim(BaseType.I32));
            if (st.isArray || st.base != BaseType.I32 || et.isArray || et.base != BaseType.I32) {
                throw new LyntraCompileException("E0308", fileName, fr.line, fr.col,
                        "for-range bounds must be i32");
            }
            if (fr.stepExpr != null) {
                LyntraType stept = checkExpr(fr.stepExpr, LyntraType.prim(BaseType.I32));
                if (stept.isArray || stept.base != BaseType.I32) {
                    throw new LyntraCompileException("E0308", fileName, fr.stepExpr.line, fr.stepExpr.col,
                            "for-range step must be i32");
                }
            }
            pushScope();
            declare(fr.varName, LyntraType.prim(BaseType.I32), false, false, fr.line, fr.col);
            loopDepth++;
            checkBlock(fr.body, false);
            loopDepth--;
            popScope();
        } else if (stmt instanceof MatchStmt) {
            MatchStmt ms = (MatchStmt) stmt;
            LyntraType st = checkExpr(ms.subject, null);
            if (st.isArray || (st.base != BaseType.I32 && st.base != BaseType.ENUM)) {
                throw new LyntraCompileException("E0308", fileName, ms.line, ms.col,
                        "match subject must be i32 or enum, got " + st);
            }
            for (MatchArm arm : ms.arms) {
                if (!arm.isWildcard) {
                    for (MatchPattern mp : arm.patterns) {
                        if (mp.isEnumRef) {
                            EnumDecl ed = enums.get(mp.enumName);
                            if (ed == null || !ed.variants.containsKey(mp.variantName)) {
                                throw new LyntraCompileException("E0425", fileName, ms.line, ms.col,
                                        "Unknown enum variant '" + mp.enumName + "." + mp.variantName + "' in match arm");
                            }
                            if (st.isEnum() && !st.typeName.equals(mp.enumName)) {
                                throw new LyntraCompileException("E0308", fileName, ms.line, ms.col,
                                        "Enum match arm '" + mp.enumName + "' does not match subject type '" + st.typeName + "'");
                            }
                            mp.resolvedValue = ed.variants.get(mp.variantName).intValue();
                        }
                    }
                }
                checkBlock(arm.body, true);
            }
        } else if (stmt instanceof DeferStmt) {
            checkBlock(((DeferStmt) stmt).body, true);
        } else if (stmt instanceof GoSpawnStmt) {
            GoSpawnStmt gs = (GoSpawnStmt) stmt;
            if (currentFn != null && currentFn.isNative) {
                throw new LyntraCompileException("E0017", fileName, gs.line, gs.col,
                        "'go' ForkJoin spawn cannot be used inside @native C23 silicon functions");
            }
            FnDecl target = functions.get(gs.fnName);
            if (target == null) {
                throw new LyntraCompileException("E0425", fileName, gs.line, gs.col,
                        "Unknown function in 'go' spawn: '" + gs.fnName + "'");
            }
            checkCallArgs(target, gs.args, gs.line, gs.col);
        } else if (stmt instanceof ReturnStmt) {
            ReturnStmt rs = (ReturnStmt) stmt;
            if (currentFn.returnType.base == BaseType.VOID && !currentFn.returnType.isArray) {
                if (rs.value != null) {
                    throw new LyntraCompileException("E0308", fileName, rs.line, rs.col,
                            "Void function '" + currentFn.name + "' cannot return a value");
                }
            } else {
                if (rs.value == null) {
                    throw new LyntraCompileException("E0308", fileName, rs.line, rs.col,
                            "Function '" + currentFn.name + "' must return " + currentFn.returnType);
                }
                LyntraType vt = checkExpr(rs.value, currentFn.returnType);
                if (!currentFn.returnType.sameRuntimeType(vt)) {
                    throw new LyntraCompileException("E0308", fileName, rs.line, rs.col,
                            "Return type mismatch: expected " + currentFn.returnType + ", got " + vt);
                }
            }
        } else if (stmt instanceof BreakStmt || stmt instanceof ContinueStmt) {
            if (loopDepth <= 0) {
                throw new LyntraCompileException("E0268", fileName, stmt.line, stmt.col,
                        "break/continue used outside of a loop");
            }
        } else if (stmt instanceof ExprStmt) {
            checkExpr(((ExprStmt) stmt).expr, null);
        }
    }

    private LyntraType checkExpr(Expr expr, LyntraType hint) {
        if (expr instanceof IntLitExpr) {
            IntLitExpr il = (IntLitExpr) expr;
            BaseType bt = il.explicitLong ? BaseType.I64
                    : (hint != null && !hint.isArray && (hint.base == BaseType.I64 || hint.base == BaseType.I8 || hint.base == BaseType.I16)
                    ? hint.base : BaseType.I32);
            expr.resolvedType = LyntraType.prim(bt);
            return expr.resolvedType;
        }
        if (expr instanceof FloatLitExpr) {
            FloatLitExpr fl = (FloatLitExpr) expr;
            BaseType bt = fl.explicitFloat ? BaseType.F32
                    : (hint != null && !hint.isArray && hint.base == BaseType.F32 ? BaseType.F32 : BaseType.F64);
            expr.resolvedType = LyntraType.prim(bt);
            return expr.resolvedType;
        }
        if (expr instanceof BoolLitExpr) {
            expr.resolvedType = LyntraType.prim(BaseType.BOOL);
            return expr.resolvedType;
        }
        if (expr instanceof ColorLitExpr) {
            expr.resolvedType = LyntraType.prim(BaseType.COLOR);
            return expr.resolvedType;
        }
        if (expr instanceof StringLitExpr) {
            expr.resolvedType = LyntraType.prim(BaseType.STR);
            return expr.resolvedType;
        }
        if (expr instanceof SizeofExpr) {
            SizeofExpr se = (SizeofExpr) expr;
            StructDecl sd = structs.get(se.structName);
            if (sd == null) {
                throw new LyntraCompileException("E0425", fileName, se.line, se.col, "Unknown struct '" + se.structName + "' in sizeof()");
            }
            se.resolvedBytes = sd.totalBytes;
            se.resolvedType = LyntraType.prim(BaseType.I32);
            return se.resolvedType;
        }
        if (expr instanceof OffsetofExpr) {
            OffsetofExpr oe = (OffsetofExpr) expr;
            StructDecl sd = structs.get(oe.structName);
            if (sd == null) {
                throw new LyntraCompileException("E0425", fileName, oe.line, oe.col, "Unknown struct '" + oe.structName + "' in offsetof()");
            }
            StructField sf = sd.getField(oe.fieldName);
            if (sf == null) {
                throw new LyntraCompileException("E0425", fileName, oe.line, oe.col,
                        "Struct '" + oe.structName + "' has no field '" + oe.fieldName + "'");
            }
            oe.resolvedOffset = sf.byteOffset;
            oe.resolvedType = LyntraType.prim(BaseType.I32);
            return oe.resolvedType;
        }
        if (expr instanceof StructLitExpr) {
            StructLitExpr sl = (StructLitExpr) expr;
            StructDecl sd = structs.get(sl.structName);
            if (sd == null) {
                throw new LyntraCompileException("E0425", fileName, sl.line, sl.col, "Unknown struct '" + sl.structName + "'");
            }
            if (sl.fieldInits.size() != sd.fields.size()) {
                throw new LyntraCompileException("E0063", fileName, sl.line, sl.col,
                        "Struct '" + sl.structName + "' requires all " + sd.fields.size() + " fields");
            }
            for (StructField sf : sd.fields) {
                Expr init = sl.fieldInits.get(sf.name);
                if (init == null) {
                    throw new LyntraCompileException("E0063", fileName, sl.line, sl.col,
                            "Missing field '" + sf.name + "' in struct literal '" + sl.structName + "'");
                }
                LyntraType ft = checkExpr(init, sf.type);
                if (!sf.type.sameRuntimeType(ft)) {
                    throw new LyntraCompileException("E0308", fileName, init.line, init.col,
                            "Struct field '" + sf.name + "' expects " + sf.type + ", got " + ft);
                }
            }
            sl.resolvedType = LyntraType.structType(sl.structName);
            return sl.resolvedType;
        }
        if (expr instanceof FieldGetExpr) {
            FieldGetExpr fg = (FieldGetExpr) expr;
            EnumDecl ed = enums.get(fg.targetName);
            if (ed != null) {
                Integer val = ed.variants.get(fg.fieldName);
                if (val == null) {
                    throw new LyntraCompileException("E0425", fileName, fg.line, fg.col,
                            "Enum '" + fg.targetName + "' has no variant '" + fg.fieldName + "'");
                }
                fg.isEnumVariant = true;
                fg.resolvedEnumValue = val.intValue();
                fg.resolvedType = LyntraType.enumType(fg.targetName);
                return fg.resolvedType;
            }
            Symbol sym = lookup(fg.targetName, fg.line, fg.col);
            if (!sym.type.isStruct()) {
                throw new LyntraCompileException("E0308", fileName, fg.line, fg.col,
                        "Cannot access field '" + fg.fieldName + "' on non-struct '" + fg.targetName + "'");
            }
            StructDecl sd = structs.get(sym.type.typeName);
            StructField sf = sd != null ? sd.getField(fg.fieldName) : null;
            if (sf == null) {
                throw new LyntraCompileException("E0425", fileName, fg.line, fg.col,
                        "Struct '" + sym.type.typeName + "' has no field '" + fg.fieldName + "'");
            }
            fg.resolvedType = sf.type;
            return fg.resolvedType;
        }
        if (expr instanceof TernaryExpr) {
            TernaryExpr te = (TernaryExpr) expr;
            LyntraType ct = checkExpr(te.condExpr, LyntraType.prim(BaseType.BOOL));
            if (ct.isArray || ct.base != BaseType.BOOL) {
                throw new LyntraCompileException("E0308", fileName, te.condExpr.line, te.condExpr.col,
                        "Conditional expression requires bool condition, got " + ct);
            }
            LyntraType tt = checkExpr(te.thenExpr, hint);
            LyntraType et = checkExpr(te.elseExpr, tt);
            if (!tt.sameRuntimeType(et)) {
                tt = checkExpr(te.thenExpr, et);
            }
            if (!tt.sameRuntimeType(et) || tt.isStruct()) {
                throw new LyntraCompileException("E0308", fileName, te.line, te.col,
                        "Conditional expression branches mismatch: " + tt + " vs " + et);
            }
            te.resolvedType = tt;
            return tt;
        }
        if (expr instanceof VarRefExpr) {
            VarRefExpr vr = (VarRefExpr) expr;
            ConstDecl c = consts.get(vr.name);
            if (c != null) {
                expr.resolvedType = c.type;
                return c.type;
            }
            Symbol sym = lookup(vr.name, vr.line, vr.col);
            if (sym.moved) {
                throw new LyntraCompileException("E0382", fileName, vr.line, vr.col,
                        "Use of moved value '" + vr.name + "' (ownership was already transferred by 'move')");
            }
            expr.resolvedType = sym.type;
            return sym.type;
        }
        if (expr instanceof MoveExpr) {
            MoveExpr me = (MoveExpr) expr;
            Symbol sym = lookup(me.varName, me.line, me.col);
            if (sym.moved) {
                throw new LyntraCompileException("E0382", fileName, me.line, me.col,
                        "Use of already moved value '" + me.varName + "'");
            }
            if (sym.type.isArray && sym.type.ownership != Ownership.OWNED) {
                throw new LyntraCompileException("E0507", fileName, me.line, me.col,
                        "Cannot move out of borrowed buffer '" + me.varName + "' (" + sym.type + ")");
            }
            sym.moved = true;
            expr.resolvedType = sym.type;
            return sym.type;
        }
        if (expr instanceof UnaryExpr) {
            UnaryExpr u = (UnaryExpr) expr;
            LyntraType ot = checkExpr(u.operand, hint);
            if ("!".equals(u.op)) {
                if (ot.isArray || ot.base != BaseType.BOOL) {
                    throw new LyntraCompileException("E0308", fileName, u.line, u.col, "'!'/'not' requires bool");
                }
                expr.resolvedType = LyntraType.prim(BaseType.BOOL);
            } else if ("~".equals(u.op)) {
                if (ot.isArray || !ot.base.isIntLike()) {
                    throw new LyntraCompileException("E0308", fileName, u.line, u.col, "'~' requires integer");
                }
                expr.resolvedType = ot;
            } else {
                if (ot.isArray || !ot.base.isNumeric()) {
                    throw new LyntraCompileException("E0308", fileName, u.line, u.col, "Unary '-' requires numeric type");
                }
                expr.resolvedType = ot;
            }
            return expr.resolvedType;
        }
        if (expr instanceof CastExpr) {
            CastExpr ce = (CastExpr) expr;
            LyntraType vt = checkExpr(ce.value, null);
            boolean ptrCastOk = (ce.target == BaseType.PTR && (vt.base == BaseType.I64 || vt.base == BaseType.PTR))
                    || (vt.base == BaseType.PTR && ce.target == BaseType.I64);
            boolean enumCastOk = vt.base == BaseType.ENUM && ce.target == BaseType.I32;
            boolean colorCastOk = (ce.target == BaseType.COLOR && (vt.base == BaseType.I32 || vt.base == BaseType.COLOR))
                    || (vt.base == BaseType.COLOR && ce.target == BaseType.I32);
            if (vt.isArray || (!vt.base.isNumeric() && !ptrCastOk && !enumCastOk && !colorCastOk)) {
                throw new LyntraCompileException("E0308", fileName, ce.line, ce.col, "Cannot cast " + vt + " to " + ce.target);
            }
            if (ce.target == BaseType.PTR && unsafeDepth <= 0) {
                throw new LyntraCompileException("E0133", fileName, ce.line, ce.col,
                        "Casting integer to raw 'ptr' requires an 'unsafe { ... }' block");
            }
            expr.resolvedType = LyntraType.prim(ce.target);
            return expr.resolvedType;
        }
        if (expr instanceof IndexGetExpr) {
            IndexGetExpr ig = (IndexGetExpr) expr;
            Symbol arr = lookup(ig.arrayName, ig.line, ig.col);
            if (arr.moved) {
                throw new LyntraCompileException("E0382", fileName, ig.line, ig.col,
                        "Use of moved buffer '" + ig.arrayName + "'");
            }
            if (!arr.type.isArray) {
                throw new LyntraCompileException("E0308", fileName, ig.line, ig.col,
                        "Cannot index non-array '" + ig.arrayName + "'");
            }
            LyntraType it = checkExpr(ig.index, LyntraType.prim(BaseType.I32));
            if (it.isArray || it.base != BaseType.I32) {
                throw new LyntraCompileException("E0308", fileName, ig.line, ig.col, "Array index must be i32");
            }
            ig.uncheckedFast = (unsafeDepth > 0) && currentFn != null && currentFn.isBoundsUnchecked
                    && (arr.type.base == BaseType.I32 || arr.type.base == BaseType.I64
                    || arr.type.base == BaseType.F32 || arr.type.base == BaseType.F64);
            expr.resolvedType = LyntraType.prim(arr.type.base);
            return expr.resolvedType;
        }
        if (expr instanceof BinaryExpr) {
            BinaryExpr b = (BinaryExpr) expr;
            if ("&&".equals(b.op) || "||".equals(b.op)) {
                LyntraType lt = checkExpr(b.left, LyntraType.prim(BaseType.BOOL));
                LyntraType rt = checkExpr(b.right, LyntraType.prim(BaseType.BOOL));
                if (lt.base != BaseType.BOOL || rt.base != BaseType.BOOL) {
                    throw new LyntraCompileException("E0308", fileName, b.line, b.col, "Logical op requires bool");
                }
                expr.resolvedType = LyntraType.prim(BaseType.BOOL);
                return expr.resolvedType;
            }
            if ("<<".equals(b.op) || ">>".equals(b.op) || ">>>".equals(b.op)) {
                LyntraType lt = checkExpr(b.left, hint);
                LyntraType rt = checkExpr(b.right, LyntraType.prim(BaseType.I32));
                if (!lt.base.isIntLike() || rt.base != BaseType.I32) {
                    throw new LyntraCompileException("E0308", fileName, b.line, b.col, "Shift requires (int, i32)");
                }
                expr.resolvedType = lt;
                return lt;
            }
            LyntraType lt = checkExpr(b.left, hint);
            LyntraType rt = checkExpr(b.right, lt);
            if (!lt.sameRuntimeType(rt)) {
                lt = checkExpr(b.left, rt);
            }
            if (!lt.sameRuntimeType(rt) || lt.isArray || lt.isStruct()) {
                throw new LyntraCompileException("E0308", fileName, b.line, b.col,
                        "Binary '" + b.op + "' operand mismatch: " + lt + " vs " + rt);
            }
            if ("==".equals(b.op) || "!=".equals(b.op)) {
                expr.resolvedType = LyntraType.prim(BaseType.BOOL);
                return expr.resolvedType;
            }
            if ("<".equals(b.op) || "<=".equals(b.op) || ">".equals(b.op) || ">=".equals(b.op)) {
                if (!lt.base.isNumeric() && lt.base != BaseType.PTR && lt.base != BaseType.ENUM) {
                    throw new LyntraCompileException("E0308", fileName, b.line, b.col,
                            "Ordering comparison '" + b.op + "' requires numeric, pointer, or enum operands, got " + lt);
                }
                expr.resolvedType = LyntraType.prim(BaseType.BOOL);
                return expr.resolvedType;
            }
            if (lt.base == BaseType.PTR) {
                throw new LyntraCompileException("E0308", fileName, b.line, b.col,
                        "Direct arithmetic on 'ptr' is disallowed; use ptr_add(p, byteOffset) inside unsafe");
            }
            if (lt.base == BaseType.COLOR) {
                throw new LyntraCompileException("E0308", fileName, b.line, b.col,
                        "Direct arithmetic on 'color' is disallowed; use color_mix/mix_colors, color_shade/shade_color, or cast to i32");
            }
            if (lt.base == BaseType.STR || lt.base == BaseType.BOOL) {
                throw new LyntraCompileException("E0308", fileName, b.line, b.col,
                        "Arithmetic/bitwise '" + b.op + "' is disallowed on " + lt);
            }
            if (("&".equals(b.op) || "|".equals(b.op) || "^".equals(b.op)) && !lt.base.isIntLike()) {
                throw new LyntraCompileException("E0308", fileName, b.line, b.col,
                        "Bitwise '" + b.op + "' requires integer operands, got " + lt);
            }
            expr.resolvedType = lt;
            return lt;
        }
        if (expr instanceof CallExpr) {
            return checkCall((CallExpr) expr);
        }
        throw new LyntraCompileException("E0099", fileName, expr.line, expr.col, "Unknown expression node");
    }

    private void requireUnsafe(String opName, int line, int col) {
        if (unsafeDepth <= 0) {
            throw new LyntraCompileException("E0133", fileName, line, col,
                    "Call to unsafe JVM-breaker intrinsic '" + opName + "()' requires an 'unsafe { ... }' block");
        }
    }

    private LyntraType checkCall(CallExpr call) {
        String n = LyntraIntrinsics.normalize(call.name);
        // ---- Safe Built-in Intrinsics ----
        if ("len".equals(n)) {
            expectArgCount(call, 1);
            LyntraType at = checkExpr(call.args.get(0), null);
            if (!at.isArray) throw new LyntraCompileException("E0308", fileName, call.line, call.col, "len() requires an array");
            return call.resolvedType = LyntraType.prim(BaseType.I32);
        }
        if ("popcnt".equals(n) || "ctz".equals(n) || "clz".equals(n)) {
            expectArgCount(call, 1);
            LyntraType at = checkExpr(call.args.get(0), null);
            if (at.isArray || (at.base != BaseType.I32 && at.base != BaseType.I64)) {
                throw new LyntraCompileException("E0308", fileName, call.line, call.col, n + "() requires i32 or i64");
            }
            return call.resolvedType = LyntraType.prim(BaseType.I32);
        }
        if ("bswap".equals(n)) {
            expectArgCount(call, 1);
            LyntraType at = checkExpr(call.args.get(0), null);
            if (at.isArray || (at.base != BaseType.I32 && at.base != BaseType.I64)) {
                throw new LyntraCompileException("E0308", fileName, call.line, call.col, "bswap() requires i32 or i64");
            }
            return call.resolvedType = at;
        }
        if ("rotl".equals(n) || "rotr".equals(n)) {
            expectArgCount(call, 2);
            LyntraType a = checkExpr(call.args.get(0), null);
            LyntraType b = checkExpr(call.args.get(1), LyntraType.prim(BaseType.I32));
            if (a.isArray || (a.base != BaseType.I32 && a.base != BaseType.I64) || b.base != BaseType.I32) {
                throw new LyntraCompileException("E0308", fileName, call.line, call.col, n + "() requires (i32|i64, i32)");
            }
            return call.resolvedType = a;
        }
        if ("abs".equals(n)) {
            expectArgCount(call, 1);
            LyntraType at = checkExpr(call.args.get(0), null);
            if (at.isArray || !at.base.isNumeric()) throw new LyntraCompileException("E0308", fileName, call.line, call.col, "abs() requires numeric");
            return call.resolvedType = at;
        }
        if ("sqrt".equals(n) || "rsqrt".equals(n)) {
            expectArgCount(call, 1);
            LyntraType at = checkExpr(call.args.get(0), LyntraType.prim(BaseType.F64));
            if (at.isArray || !at.base.isFloatLike()) {
                throw new LyntraCompileException("E0308", fileName, call.line, call.col, n + "() requires f32 or f64");
            }
            return call.resolvedType = at;
        }
        if ("floor_i32".equals(n)) {
            expectArgCount(call, 1);
            LyntraType at = checkExpr(call.args.get(0), LyntraType.prim(BaseType.F64));
            if (at.isArray || !at.base.isFloatLike()) {
                throw new LyntraCompileException("E0308", fileName, call.line, call.col, "floor_i32() requires f32 or f64");
            }
            return call.resolvedType = LyntraType.prim(BaseType.I32);
        }
        if ("min".equals(n) || "max".equals(n)) {
            expectArgCount(call, 2);
            LyntraType a = checkExpr(call.args.get(0), null);
            LyntraType b = checkExpr(call.args.get(1), a);
            if (!a.sameRuntimeType(b) || a.isArray || !a.base.isNumeric()) {
                throw new LyntraCompileException("E0308", fileName, call.line, call.col, n + "() requires matching numerics");
            }
            return call.resolvedType = a;
        }
        if ("clamp".equals(n)) {
            expectArgCount(call, 3);
            LyntraType v = checkExpr(call.args.get(0), null);
            LyntraType lo = checkExpr(call.args.get(1), v);
            LyntraType hi = checkExpr(call.args.get(2), v);
            if (!v.sameRuntimeType(lo) || !v.sameRuntimeType(hi) || v.isArray || !v.base.isNumeric()) {
                throw new LyntraCompileException("E0308", fileName, call.line, call.col, "clamp() requires 3 matching numerics");
            }
            return call.resolvedType = v;
        }
        if ("fma".equals(n) || "lerp".equals(n)) {
            expectArgCount(call, 3);
            LyntraType a = checkExpr(call.args.get(0), null);
            LyntraType b = checkExpr(call.args.get(1), a);
            LyntraType c = checkExpr(call.args.get(2), a);
            if (!a.sameRuntimeType(b) || !a.sameRuntimeType(c) || a.isArray || !a.base.isFloatLike()) {
                throw new LyntraCompileException("E0308", fileName, call.line, call.col, n + "() requires 3 matching f32 or f64 args");
            }
            return call.resolvedType = a;
        }
        if ("select".equals(n)) {
            expectArgCount(call, 3);
            LyntraType cond = checkExpr(call.args.get(0), LyntraType.prim(BaseType.BOOL));
            LyntraType a = checkExpr(call.args.get(1), null);
            LyntraType b = checkExpr(call.args.get(2), a);
            if (cond.base != BaseType.BOOL || !a.sameRuntimeType(b) || a.isArray || a.isStruct()) {
                throw new LyntraCompileException("E0308", fileName, call.line, call.col, "select(bool, T, T) type mismatch");
            }
            return call.resolvedType = a;
        }
        if ("f32_to_bits".equals(n)) {
            expectArgCount(call, 1);
            LyntraType a = checkExpr(call.args.get(0), LyntraType.prim(BaseType.F32));
            if (a.base != BaseType.F32) throw new LyntraCompileException("E0308", fileName, call.line, call.col, "f32_to_bits requires f32");
            return call.resolvedType = LyntraType.prim(BaseType.I32);
        }
        if ("bits_to_f32".equals(n)) {
            expectArgCount(call, 1);
            LyntraType a = checkExpr(call.args.get(0), LyntraType.prim(BaseType.I32));
            if (a.base != BaseType.I32) throw new LyntraCompileException("E0308", fileName, call.line, call.col, "bits_to_f32 requires i32");
            return call.resolvedType = LyntraType.prim(BaseType.F32);
        }
        if ("f64_to_bits".equals(n)) {
            expectArgCount(call, 1);
            LyntraType a = checkExpr(call.args.get(0), LyntraType.prim(BaseType.F64));
            if (a.base != BaseType.F64) throw new LyntraCompileException("E0308", fileName, call.line, call.col, "f64_to_bits requires f64");
            return call.resolvedType = LyntraType.prim(BaseType.I64);
        }
        if ("bits_to_f64".equals(n)) {
            expectArgCount(call, 1);
            LyntraType a = checkExpr(call.args.get(0), LyntraType.prim(BaseType.I64));
            if (a.base != BaseType.I64) throw new LyntraCompileException("E0308", fileName, call.line, call.col, "bits_to_f64 requires i64");
            return call.resolvedType = LyntraType.prim(BaseType.F64);
        }
        if ("ptr_null".equals(n)) {
            expectArgCount(call, 0);
            return call.resolvedType = LyntraType.prim(BaseType.PTR);
        }
        if ("ptr_is_null".equals(n)) {
            expectArgCount(call, 1);
            LyntraType p = checkExpr(call.args.get(0), LyntraType.prim(BaseType.PTR));
            if (p.base != BaseType.PTR) throw new LyntraCompileException("E0308", fileName, call.line, call.col, "ptr_is_null requires ptr");
            return call.resolvedType = LyntraType.prim(BaseType.BOOL);
        }

        // ---- Lyntra 1.0 Minecraft-Native Coordinate, Voxel & Visual-Quality Intrinsics ----
        if ("pack_blockpos".equals(n) || "pack_sectionpos".equals(n)) {
            expectArgCount(call, 3);
            for (int i = 0; i < 3; i++) {
                LyntraType t = checkExpr(call.args.get(i), LyntraType.prim(BaseType.I32));
                if (t.isArray || t.base != BaseType.I32) throw new LyntraCompileException("E0308", fileName, call.line, call.col, n + " requires (i32, i32, i32)");
            }
            return call.resolvedType = LyntraType.prim(BaseType.I64);
        }
        if ("unpack_bx".equals(n) || "unpack_by".equals(n) || "unpack_bz".equals(n)) {
            expectArgCount(call, 1);
            LyntraType t = checkExpr(call.args.get(0), LyntraType.prim(BaseType.I64));
            if (t.isArray || t.base != BaseType.I64) throw new LyntraCompileException("E0308", fileName, call.line, call.col, n + " requires i64");
            return call.resolvedType = LyntraType.prim(BaseType.I32);
        }
        if ("pack_chunkpos".equals(n)) {
            expectArgCount(call, 2);
            for (int i = 0; i < 2; i++) {
                LyntraType t = checkExpr(call.args.get(i), LyntraType.prim(BaseType.I32));
                if (t.isArray || t.base != BaseType.I32) throw new LyntraCompileException("E0308", fileName, call.line, call.col, "pack_chunkpos requires (i32, i32)");
            }
            return call.resolvedType = LyntraType.prim(BaseType.I64);
        }
        if ("section_idx".equals(n) || "tensor_coarse".equals(n) || "tensor_fine".equals(n)) {
            expectArgCount(call, 3);
            for (int i = 0; i < 3; i++) {
                LyntraType t = checkExpr(call.args.get(i), LyntraType.prim(BaseType.I32));
                if (t.isArray || t.base != BaseType.I32) throw new LyntraCompileException("E0308", fileName, call.line, call.col, n + " requires (i32, i32, i32)");
            }
            return call.resolvedType = LyntraType.prim(BaseType.I32);
        }
        if ("pack_light".equals(n)) {
            expectArgCount(call, 2);
            for (int i = 0; i < 2; i++) {
                LyntraType t = checkExpr(call.args.get(i), LyntraType.prim(BaseType.I32));
                if (t.isArray || t.base != BaseType.I32) throw new LyntraCompileException("E0308", fileName, call.line, call.col, "pack_light requires (i32, i32)");
            }
            return call.resolvedType = LyntraType.prim(BaseType.I32);
        }
        if ("unpack_block_light".equals(n) || "unpack_sky_light".equals(n)) {
            expectArgCount(call, 1);
            LyntraType t = checkExpr(call.args.get(0), LyntraType.prim(BaseType.I32));
            if (t.isArray || t.base != BaseType.I32) throw new LyntraCompileException("E0308", fileName, call.line, call.col, n + " requires i32");
            return call.resolvedType = LyntraType.prim(BaseType.I32);
        }
        if ("pack_abgr".equals(n)) {
            expectArgCount(call, 4);
            for (int i = 0; i < 4; i++) {
                LyntraType t = checkExpr(call.args.get(i), LyntraType.prim(BaseType.I32));
                if (t.isArray || t.base != BaseType.I32) throw new LyntraCompileException("E0308", fileName, call.line, call.col, "pack_abgr requires (i32, i32, i32, i32)");
            }
            return call.resolvedType = LyntraType.prim(BaseType.I32);
        }
        if ("smoothstep".equals(n)) {
            expectArgCount(call, 3);
            for (int i = 0; i < 3; i++) {
                LyntraType t = checkExpr(call.args.get(i), LyntraType.prim(BaseType.F32));
                if (t.isArray || t.base != BaseType.F32) throw new LyntraCompileException("E0308", fileName, call.line, call.col, "smoothstep requires (f32, f32, f32)");
            }
            return call.resolvedType = LyntraType.prim(BaseType.F32);
        }
        if ("srgb_to_linear".equals(n) || "linear_to_srgb".equals(n) || "aces_tonemap".equals(n)) {
            expectArgCount(call, 1);
            LyntraType t = checkExpr(call.args.get(0), LyntraType.prim(BaseType.F32));
            if (t.isArray || t.base != BaseType.F32) throw new LyntraCompileException("E0308", fileName, call.line, call.col, n + " requires f32");
            return call.resolvedType = LyntraType.prim(BaseType.F32);
        }

        // ---- Lyntra 1.0 First-Class Color & Minecraft Formatting Code Intrinsics ----
        if ("rgb".equals(n)) {
            expectArgCount(call, 3);
            for (int i = 0; i < 3; i++) {
                LyntraType t = checkExpr(call.args.get(i), LyntraType.prim(BaseType.I32));
                if (t.isArray || t.base != BaseType.I32) throw new LyntraCompileException("E0308", fileName, call.line, call.col, "rgb requires (i32, i32, i32)");
            }
            return call.resolvedType = LyntraType.prim(BaseType.COLOR);
        }
        if ("rgba".equals(n)) {
            expectArgCount(call, 4);
            for (int i = 0; i < 4; i++) {
                LyntraType t = checkExpr(call.args.get(i), LyntraType.prim(BaseType.I32));
                if (t.isArray || t.base != BaseType.I32) throw new LyntraCompileException("E0308", fileName, call.line, call.col, "rgba requires (i32, i32, i32, i32)");
            }
            return call.resolvedType = LyntraType.prim(BaseType.COLOR);
        }
        if ("hsl_to_color".equals(n)) {
            expectArgCount(call, 3);
            for (int i = 0; i < 3; i++) {
                LyntraType t = checkExpr(call.args.get(i), LyntraType.prim(BaseType.F32));
                if (t.isArray || t.base != BaseType.F32) throw new LyntraCompileException("E0308", fileName, call.line, call.col, "hsl_to_color requires (f32, f32, f32)");
            }
            return call.resolvedType = LyntraType.prim(BaseType.COLOR);
        }
        if ("mc_color".equals(n)) {
            expectArgCount(call, 1);
            LyntraType t = checkExpr(call.args.get(0), LyntraType.prim(BaseType.I32));
            if (t.isArray || t.base != BaseType.I32) throw new LyntraCompileException("E0308", fileName, call.line, call.col, "mc_color requires i32 code (0..15)");
            return call.resolvedType = LyntraType.prim(BaseType.COLOR);
        }
        if ("color_r".equals(n) || "color_g".equals(n) || "color_b".equals(n) || "color_a".equals(n)
                || "color_to_abgr".equals(n) || "color_to_argb".equals(n)) {
            expectArgCount(call, 1);
            LyntraType t = checkExpr(call.args.get(0), LyntraType.prim(BaseType.COLOR));
            if (t.isArray || t.base != BaseType.COLOR) throw new LyntraCompileException("E0308", fileName, call.line, call.col, n + " requires color");
            return call.resolvedType = LyntraType.prim(BaseType.I32);
        }
        if ("abgr_to_color".equals(n) || "argb_to_color".equals(n)) {
            expectArgCount(call, 1);
            LyntraType t = checkExpr(call.args.get(0), LyntraType.prim(BaseType.I32));
            if (t.isArray || t.base != BaseType.I32) throw new LyntraCompileException("E0308", fileName, call.line, call.col, n + " requires i32");
            return call.resolvedType = LyntraType.prim(BaseType.COLOR);
        }
        if ("color_luma".equals(n)) {
            expectArgCount(call, 1);
            LyntraType t = checkExpr(call.args.get(0), LyntraType.prim(BaseType.COLOR));
            if (t.isArray || t.base != BaseType.COLOR) throw new LyntraCompileException("E0308", fileName, call.line, call.col, "color_luma requires color");
            return call.resolvedType = LyntraType.prim(BaseType.F32);
        }
        if ("color_mix".equals(n)) {
            expectArgCount(call, 3);
            LyntraType a = checkExpr(call.args.get(0), LyntraType.prim(BaseType.COLOR));
            LyntraType b = checkExpr(call.args.get(1), LyntraType.prim(BaseType.COLOR));
            LyntraType t = checkExpr(call.args.get(2), LyntraType.prim(BaseType.F32));
            if (a.base != BaseType.COLOR || b.base != BaseType.COLOR || t.base != BaseType.F32) {
                throw new LyntraCompileException("E0308", fileName, call.line, call.col, "color_mix requires (color, color, f32)");
            }
            return call.resolvedType = LyntraType.prim(BaseType.COLOR);
        }
        if ("color_shade".equals(n) || "color_saturate".equals(n)) {
            expectArgCount(call, 2);
            LyntraType c = checkExpr(call.args.get(0), LyntraType.prim(BaseType.COLOR));
            LyntraType f = checkExpr(call.args.get(1), LyntraType.prim(BaseType.F32));
            if (c.base != BaseType.COLOR || f.base != BaseType.F32) {
                throw new LyntraCompileException("E0308", fileName, call.line, call.col, n + " requires (color, f32)");
            }
            return call.resolvedType = LyntraType.prim(BaseType.COLOR);
        }

        // ---- Console I/O Intrinsics (`print` / `println` / `say` / `show` / `write` — Variadic!) ----
        if ("println".equals(n) && call.args.isEmpty()) {
            return call.resolvedType = LyntraType.prim(BaseType.VOID);
        }
        if ("print".equals(n) || "println".equals(n)) {
            if (call.args.isEmpty()) {
                expectArgCount(call, 1);
            }
            for (int i = 0; i < call.args.size(); i++) {
                LyntraType argT = checkExpr(call.args.get(i), null);
                if (argT.isArray || argT.isStruct() || argT.base == BaseType.VOID) {
                    throw new LyntraCompileException("E0308", fileName, call.line, call.col,
                            call.name + "() supports scalar values, text/str, pointer/ptr, and color, got " + argT);
                }
            }
            return call.resolvedType = LyntraType.prim(BaseType.VOID);
        }

        // ---- Lyntra 1.1 Specialist Spatial, WyHash64, SWAR64 & 3D Lighting Intrinsics ----
        if ("morton2d".equals(n)) {
            expectArgCount(call, 2);
            for (int i = 0; i < 2; i++) {
                LyntraType t = checkExpr(call.args.get(i), LyntraType.prim(BaseType.I32));
                if (t.isArray || t.base != BaseType.I32) throw new LyntraCompileException("E0308", fileName, call.line, call.col, call.name + " requires (int, int)");
            }
            return call.resolvedType = LyntraType.prim(BaseType.I32);
        }
        if ("morton3d".equals(n)) {
            expectArgCount(call, 3);
            for (int i = 0; i < 3; i++) {
                LyntraType t = checkExpr(call.args.get(i), LyntraType.prim(BaseType.I32));
                if (t.isArray || t.base != BaseType.I32) throw new LyntraCompileException("E0308", fileName, call.line, call.col, call.name + " requires (int, int, int)");
            }
            return call.resolvedType = LyntraType.prim(BaseType.I32);
        }
        if ("wyhash64".equals(n) || "swar_flood64".equals(n)) {
            expectArgCount(call, 2);
            for (int i = 0; i < 2; i++) {
                LyntraType t = checkExpr(call.args.get(i), LyntraType.prim(BaseType.I64));
                if (t.isArray || t.base != BaseType.I64) throw new LyntraCompileException("E0308", fileName, call.line, call.col, call.name + " requires (long, long)");
            }
            return call.resolvedType = LyntraType.prim(BaseType.I64);
        }
        if ("ao_vertex".equals(n)) {
            expectArgCount(call, 3);
            for (int i = 0; i < 3; i++) {
                LyntraType t = checkExpr(call.args.get(i), LyntraType.prim(BaseType.I32));
                if (t.isArray || t.base != BaseType.I32) throw new LyntraCompileException("E0308", fileName, call.line, call.col, call.name + " requires (int, int, int)");
            }
            return call.resolvedType = LyntraType.prim(BaseType.F32);
        }
        if ("normal_shade".equals(n)) {
            expectArgCount(call, 5);
            for (int i = 0; i < 5; i++) {
                LyntraType t = checkExpr(call.args.get(i), LyntraType.prim(BaseType.F32));
                if (t.isArray || t.base != BaseType.F32) throw new LyntraCompileException("E0308", fileName, call.line, call.col, call.name + " requires 5 float args");
            }
            return call.resolvedType = LyntraType.prim(BaseType.F32);
        }

        // ---- Unsafe Off-Heap / Arena / Raw-Pointer / Bounds-Unchecked Intrinsics (Rust E0133!) ----
        if ("ptr_add".equals(n)) {
            requireUnsafe(n, call.line, call.col);
            expectArgCount(call, 2);
            LyntraType p = checkExpr(call.args.get(0), LyntraType.prim(BaseType.PTR));
            LyntraType off = checkExpr(call.args.get(1), LyntraType.prim(BaseType.I64));
            if (p.base != BaseType.PTR || (off.base != BaseType.I64 && off.base != BaseType.I32)) {
                throw new LyntraCompileException("E0308", fileName, call.line, call.col, "ptr_add requires (ptr, i64|i32)");
            }
            return call.resolvedType = LyntraType.prim(BaseType.PTR);
        }
        if ("arena_mark".equals(n)) {
            requireUnsafe(n, call.line, call.col);
            expectArgCount(call, 0);
            return call.resolvedType = LyntraType.prim(BaseType.I64);
        }
        if ("arena_alloc".equals(n) || "offheap_alloc".equals(n)) {
            requireUnsafe(n, call.line, call.col);
            expectArgCount(call, 1);
            LyntraType b = checkExpr(call.args.get(0), LyntraType.prim(BaseType.I64));
            if (b.base != BaseType.I64 && b.base != BaseType.I32) {
                throw new LyntraCompileException("E0308", fileName, call.line, call.col, n + " requires i64 or i32 byte count");
            }
            return call.resolvedType = LyntraType.prim(BaseType.PTR);
        }
        if ("arena_reset".equals(n)) {
            requireUnsafe(n, call.line, call.col);
            expectArgCount(call, 1);
            LyntraType m = checkExpr(call.args.get(0), LyntraType.prim(BaseType.I64));
            if (m.base != BaseType.I64) throw new LyntraCompileException("E0308", fileName, call.line, call.col, "arena_reset requires i64 mark");
            return call.resolvedType = LyntraType.prim(BaseType.VOID);
        }
        if ("offheap_free".equals(n)) {
            requireUnsafe(n, call.line, call.col);
            expectArgCount(call, 1);
            LyntraType p = checkExpr(call.args.get(0), LyntraType.prim(BaseType.PTR));
            if (p.base != BaseType.PTR) throw new LyntraCompileException("E0308", fileName, call.line, call.col, "offheap_free requires ptr");
            return call.resolvedType = LyntraType.prim(BaseType.VOID);
        }
        if ("offheap_zero".equals(n)) {
            requireUnsafe(n, call.line, call.col);
            expectArgCount(call, 2);
            LyntraType p = checkExpr(call.args.get(0), LyntraType.prim(BaseType.PTR));
            LyntraType b = checkExpr(call.args.get(1), LyntraType.prim(BaseType.I64));
            if (p.base != BaseType.PTR || (b.base != BaseType.I64 && b.base != BaseType.I32)) {
                throw new LyntraCompileException("E0308", fileName, call.line, call.col, "offheap_zero requires (ptr, i64|i32)");
            }
            return call.resolvedType = LyntraType.prim(BaseType.VOID);
        }
        if ("offheap_copy".equals(n)) {
            requireUnsafe(n, call.line, call.col);
            expectArgCount(call, 3);
            LyntraType s = checkExpr(call.args.get(0), LyntraType.prim(BaseType.PTR));
            LyntraType d = checkExpr(call.args.get(1), LyntraType.prim(BaseType.PTR));
            LyntraType b = checkExpr(call.args.get(2), LyntraType.prim(BaseType.I64));
            if (s.base != BaseType.PTR || d.base != BaseType.PTR || (b.base != BaseType.I64 && b.base != BaseType.I32)) {
                throw new LyntraCompileException("E0308", fileName, call.line, call.col, "offheap_copy requires (ptr, ptr, i64|i32)");
            }
            return call.resolvedType = LyntraType.prim(BaseType.VOID);
        }
        if (n.startsWith("raw_load_")) {
            requireUnsafe(n, call.line, call.col);
            expectArgCount(call, 2);
            BaseType ret = parseRawSuffix(n.substring("raw_load_".length()), call.line, call.col);
            LyntraType p = checkExpr(call.args.get(0), LyntraType.prim(BaseType.PTR));
            LyntraType off = checkExpr(call.args.get(1), LyntraType.prim(BaseType.I64));
            if (p.base != BaseType.PTR || (off.base != BaseType.I64 && off.base != BaseType.I32)) {
                throw new LyntraCompileException("E0308", fileName, call.line, call.col, n + " requires (ptr, i64|i32)");
            }
            return call.resolvedType = LyntraType.prim(ret);
        }
        if (n.startsWith("raw_store_")) {
            requireUnsafe(n, call.line, call.col);
            expectArgCount(call, 3);
            BaseType elem = parseRawSuffix(n.substring("raw_store_".length()), call.line, call.col);
            LyntraType p = checkExpr(call.args.get(0), LyntraType.prim(BaseType.PTR));
            LyntraType off = checkExpr(call.args.get(1), LyntraType.prim(BaseType.I64));
            LyntraType val = checkExpr(call.args.get(2), LyntraType.prim(elem));
            if (p.base != BaseType.PTR || (off.base != BaseType.I64 && off.base != BaseType.I32) || val.base != elem) {
                throw new LyntraCompileException("E0308", fileName, call.line, call.col, n + " requires (ptr, i64|i32, " + elem + ")");
            }
            return call.resolvedType = LyntraType.prim(BaseType.VOID);
        }
        if (n.startsWith("fast_load_")) {
            requireUnsafe(n, call.line, call.col);
            expectArgCount(call, 2);
            BaseType elem = parseRawSuffix(n.substring("fast_load_".length()), call.line, call.col);
            LyntraType arr = checkExpr(call.args.get(0), null);
            LyntraType idx = checkExpr(call.args.get(1), LyntraType.prim(BaseType.I32));
            if (!arr.isArray || arr.base != elem || idx.base != BaseType.I32) {
                throw new LyntraCompileException("E0308", fileName, call.line, call.col, n + " requires (" + elem + "[], i32)");
            }
            return call.resolvedType = LyntraType.prim(elem);
        }
        if (n.startsWith("fast_store_")) {
            requireUnsafe(n, call.line, call.col);
            expectArgCount(call, 3);
            BaseType elem = parseRawSuffix(n.substring("fast_store_".length()), call.line, call.col);
            LyntraType arr = checkExpr(call.args.get(0), null);
            LyntraType idx = checkExpr(call.args.get(1), LyntraType.prim(BaseType.I32));
            LyntraType val = checkExpr(call.args.get(2), LyntraType.prim(elem));
            if (!arr.isArray || arr.base != elem || idx.base != BaseType.I32 || val.base != elem) {
                throw new LyntraCompileException("E0308", fileName, call.line, call.col, n + " requires (&mut " + elem + "[], i32, " + elem + ")");
            }
            if (arr.ownership == Ownership.BORROW_SHARED) {
                throw new LyntraCompileException("E0502", fileName, call.line, call.col,
                        "Cannot call " + n + " on immutable shared borrow '&" + elem.name().toLowerCase() + "[]'");
            }
            return call.resolvedType = LyntraType.prim(BaseType.VOID);
        }

        FnDecl target = functions.get(n);
        if (target == null) {
            throw new LyntraCompileException("E0425", fileName, call.line, call.col, "Unknown function '" + n + "'");
        }
        checkCallArgs(target, call.args, call.line, call.col);
        call.resolvedType = target.returnType;
        return target.returnType;
    }

    private BaseType parseRawSuffix(String s, int line, int col) {
        if ("i8".equals(s)) return BaseType.I8;
        if ("i16".equals(s)) return BaseType.I16;
        if ("i32".equals(s)) return BaseType.I32;
        if ("i64".equals(s)) return BaseType.I64;
        if ("f32".equals(s)) return BaseType.F32;
        if ("f64".equals(s)) return BaseType.F64;
        throw new LyntraCompileException("E0425", fileName, line, col, "Unknown raw memory type suffix '" + s + "'");
    }

    private void expectArgCount(CallExpr call, int expected) {
        if (call.args.size() != expected) {
            throw new LyntraCompileException("E0061", fileName, call.line, call.col,
                    call.name + "() expects " + expected + " args, got " + call.args.size());
        }
    }

    private void checkCallArgs(FnDecl target, java.util.List<Expr> args, int line, int col) {
        if (args.size() != target.params.size()) {
            throw new LyntraCompileException("E0061", fileName, line, col,
                    "Function '" + target.name + "' expects " + target.params.size() + " args, got " + args.size());
        }
        Set<String> allArrayArgs = new HashSet<String>();
        Set<String> mutBorrowArgs = new HashSet<String>();
        for (int i = 0; i < args.size(); i++) {
            Param p = target.params.get(i);
            Expr arg = args.get(i);
            LyntraType at = checkExpr(arg, p.type);
            if (!p.type.sameRuntimeType(at)) {
                throw new LyntraCompileException("E0308", fileName, arg.line, arg.col,
                        "Arg #" + i + " of '" + target.name + "' expects " + p.type + ", got " + at);
            }
            if (p.type.isArray && arg instanceof VarRefExpr) {
                String vName = ((VarRefExpr) arg).name;
                if (p.type.ownership == Ownership.BORROW_MUT) {
                    if (at.ownership == Ownership.BORROW_SHARED) {
                        throw new LyntraCompileException("E0502", fileName, arg.line, arg.col,
                                "Cannot pass immutable borrow '&' ('" + vName + "') as '&mut'");
                    }
                    if (!mutBorrowArgs.add(vName) || allArrayArgs.contains(vName)) {
                        throw new LyntraCompileException("E0502", fileName, arg.line, arg.col,
                                "Aliasing violation: buffer '" + vName + "' cannot be borrowed mutably (&mut) while also borrowed elsewhere in the same call");
                    }
                } else if (mutBorrowArgs.contains(vName)) {
                    throw new LyntraCompileException("E0502", fileName, arg.line, arg.col,
                            "Aliasing violation: buffer '" + vName + "' is already mutably borrowed (&mut) in this call");
                }
                allArrayArgs.add(vName);
            }
        }
    }

    private static boolean isShiftAssignOp(String op) {
        return "<<=".equals(op) || ">>=".equals(op) || ">>>=".equals(op);
    }

    private void pushScope() { scopes.push(new HashMap<String, Symbol>()); }
    private void popScope() { scopes.pop(); }

    private void declare(String name, LyntraType type, boolean mutable, boolean isConst, int line, int col) {
        Map<String, Symbol> top = scopes.peek();
        if (top.containsKey(name)) {
            throw new LyntraCompileException("E0428", fileName, line, col, "Variable '" + name + "' already declared in scope");
        }
        top.put(name, new Symbol(name, type, mutable, isConst));
    }

    private Symbol lookup(String name, int line, int col) {
        for (Map<String, Symbol> scope : scopes) {
            Symbol s = scope.get(name);
            if (s != null) return s;
        }
        throw new LyntraCompileException("E0425", fileName, line, col, "Undefined identifier '" + name + "'");
    }
}
