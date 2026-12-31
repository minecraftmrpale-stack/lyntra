package org.lyntra.compiler;

import org.lyntra.compiler.LyntraAst.*;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lyntra 1.0 ("JVM-Breaker Edition") Verified Java 8+ JVM Bytecode Backend (ASM 9.5 -> V1_8).
 *
 * JVM-Breaking Capabilities:
 *  - Scalarized Zero-Allocation Value `struct`s (flattened into JVM local registers — ZERO `new`, ZERO GC!)
 *  - Dual-Backend `@native` Dispatch: calls compiled C23 AVX-512/AVX2/SSE2/ARM64 NEON silicon when loaded,
 *    with automatic zero-overhead Java 8 JVM bytecode fallback on every platform
 *  - Automatic `@unroll(N)` loop unrolling with clean scalar remainder loop
 *  - `@bounds_unchecked` + `unsafe` raw array access (`LyntraRuntime.fastLoad*` / `fastStore*` -> sun.misc.Unsafe)
 *  - First-class 64-bit off-heap `ptr` & 256 KB thread-local bump-pointer `LyntraRuntime` scratch arena
 *  - Compile-time constant folding, `sizeof`/`offsetof`, power-of-2 strength reduction (`* 2^k` -> `<< k`)
 *  - Go `defer` LIFO finalizers, Go `go fn(...)` ForkJoinPool concurrency, Rust multi-pattern & enum `match`
 */
public final class LyntraJvmBytecodeEmitter {
    private static final String RUNTIME_INTERNAL = "org/lyntra/runtime/LyntraRuntime";

    private static final class LocalSlot {
        final int slot;
        final LyntraType type;
        final Map<String, LocalSlot> structFields; // non-null for scalarized struct locals

        LocalSlot(int slot, LyntraType type) {
            this.slot = slot;
            this.type = type;
            this.structFields = null;
        }

        LocalSlot(LyntraType structType, Map<String, LocalSlot> fields) {
            this.slot = -1;
            this.type = structType;
            this.structFields = fields;
        }
    }

    private static final class LoopLabels {
        final Label breakLabel;
        final Label continueLabel;

        LoopLabels(Label breakLabel, Label continueLabel) {
            this.breakLabel = breakLabel;
            this.continueLabel = continueLabel;
        }
    }

    private final ModuleNode module;
    private final String internalName;
    private final Map<String, ConstDecl> constMap = new LinkedHashMap<String, ConstDecl>();
    private final Map<String, StructDecl> structMap = new LinkedHashMap<String, StructDecl>();
    private final Map<String, EnumDecl> enumMap = new LinkedHashMap<String, EnumDecl>();
    private final Map<String, FnDecl> fnMap = new LinkedHashMap<String, FnDecl>();
    private final Map<String, byte[]> extraClasses = new LinkedHashMap<String, byte[]>();
    private int goTaskCounter = 0;

    public LyntraJvmBytecodeEmitter(ModuleNode module) {
        this.module = module;
        this.internalName = module.moduleName.replace('.', '/');
        for (ConstDecl c : module.consts) constMap.put(c.name, c);
        for (StructDecl s : module.structs) structMap.put(s.name, s);
        for (EnumDecl e : module.enums) enumMap.put(e.name, e);
        for (FnDecl f : module.functions) fnMap.put(f.name, f);
    }

    private static ClassWriter newSafeClassWriter() {
        return new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS) {
            @Override
            protected String getCommonSuperClass(String type1, String type2) {
                try {
                    return super.getCommonSuperClass(type1, type2);
                } catch (Throwable ignored) {
                    return "java/lang/Object";
                }
            }
        };
    }

    public Map<String, byte[]> emitAllClasses() {
        ClassWriter cw = newSafeClassWriter();
        cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SUPER,
                internalName, null, "java/lang/Object", null);

        MethodVisitor ctor = cw.visitMethod(Opcodes.ACC_PRIVATE, "<init>", "()V", null, null);
        ctor.visitCode();
        ctor.visitVarInsn(Opcodes.ALOAD, 0);
        ctor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        ctor.visitInsn(Opcodes.RETURN);
        ctor.visitMaxs(0, 0);
        ctor.visitEnd();

        // Constants as static final fields (compile-time literals in ConstantValue; computed constants in <clinit>)
        List<ConstDecl> dynamicConsts = new ArrayList<ConstDecl>();
        for (ConstDecl c : module.consts) {
            Object constantVal = evalConstValue(c);
            cw.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL,
                    c.name, c.type.jvmDescriptor(), null, constantVal).visitEnd();
            if (constantVal == null) {
                dynamicConsts.add(c);
            }
        }
        if (!dynamicConsts.isEmpty()) {
            MethodVisitor clinit = cw.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
            clinit.visitCode();
            FnEmitCtx cctx = new FnEmitCtx(new FnDecl(false, "<clinit>",
                    new ArrayList<Param>(0), LyntraType.prim(BaseType.VOID),
                    new BlockStmt(new ArrayList<Stmt>(0), 1, 1), new ArrayList<Annotation>(0), 1, 1), clinit);
            for (ConstDecl dc : dynamicConsts) {
                emitExpr(cctx, dc.value);
                clinit.visitFieldInsn(Opcodes.PUTSTATIC, internalName, dc.name, dc.type.jvmDescriptor());
            }
            clinit.visitInsn(Opcodes.RETURN);
            clinit.visitMaxs(0, 0);
            clinit.visitEnd();
        }

        // Enum constants exposed as public static final int fields `<EnumName>_<Variant>`
        for (EnumDecl ed : module.enums) {
            for (Map.Entry<String, Integer> e : ed.variants.entrySet()) {
                cw.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL,
                        ed.name + "_" + e.getKey(), "I", null, e.getValue()).visitEnd();
            }
        }

        FnDecl zeroArgMain = null;
        for (FnDecl fn : module.functions) {
            if (fn.isNative) {
                emitDualBackendFunction(cw, fn);
            } else {
                emitFunctionBody(cw, fn, fn.name, Opcodes.ACC_STATIC | (fn.isPublic ? Opcodes.ACC_PUBLIC : 0));
            }
            if ("main".equals(fn.name) && fn.params.isEmpty()) {
                zeroArgMain = fn;
            }
        }

        // Emit standard JVM `public static void main(String[] args)` entry bridge when `fn main()` is defined!
        if (zeroArgMain != null) {
            MethodVisitor mmv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "main", "([Ljava/lang/String;)V", null, null);
            mmv.visitCode();
            mmv.visitMethodInsn(Opcodes.INVOKESTATIC, internalName, "main", zeroArgMain.jvmDescriptor(), false);
            if (zeroArgMain.returnType.base != BaseType.VOID) {
                mmv.visitInsn(zeroArgMain.returnType.isWideSlot() ? Opcodes.POP2 : Opcodes.POP);
            }
            mmv.visitInsn(Opcodes.RETURN);
            mmv.visitMaxs(0, 0);
            mmv.visitEnd();
        }

        cw.visitEnd();
        Map<String, byte[]> result = new LinkedHashMap<String, byte[]>();
        result.put(internalName, cw.toByteArray());
        result.putAll(extraClasses);
        return result;
    }

    private void emitDualBackendFunction(ClassWriter cw, FnDecl fn) {
        String desc = fn.jvmDescriptor();
        String nativeMethodName = fn.name + "Native";
        String jvmMethodName = fn.name + "Jvm";

        // 1. Native JNI binding (public static native so LyntraRuntime / tests can probe directly!)
        cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_NATIVE,
                nativeMethodName, desc, null, null).visitEnd();

        // 2. Verified Java 8 JVM bytecode implementation (package-private/public fallback)
        emitFunctionBody(cw, fn, jvmMethodName, Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC);

        int acc = Opcodes.ACC_STATIC | (fn.isPublic ? Opcodes.ACC_PUBLIC : 0);
        // @hot_c2 / @fast_jvm: emit zero-branch direct HotSpot C2 body on primary entrypoint!
        if (fn.isHotC2) {
            emitFunctionBody(cw, fn, fn.name, acc);
            return;
        }

        // 3. Smart Cost-Model Tiered Dispatcher:
        //    - ptr kernels -> direct native when loaded (0 JNI pinning)
        //    - array kernels -> native SIMD when total elements >= 96, else C2 inline
        //    - scalar kernels -> C2 inline by default (unless forceAllCalls enabled)
        MethodVisitor mv = cw.visitMethod(acc, fn.name, desc, null, null);
        mv.visitCode();
        Label jvmFallback = new Label();
        boolean hasPtrParam = false;
        List<Integer> arrayParamSlots = new ArrayList<Integer>();
        int probeSlot = 0;
        for (Param p : fn.params) {
            if (p.type.isArray) arrayParamSlots.add(Integer.valueOf(probeSlot));
            else if (p.type.base == BaseType.PTR) hasPtrParam = true;
            probeSlot += p.type.isWideSlot() ? 2 : 1;
        }
        if (hasPtrParam) {
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "isNativeSiliconActive", "()Z", false);
        } else if (!arrayParamSlots.isEmpty()) {
            boolean firstArr = true;
            for (int i = 0; i < arrayParamSlots.size(); i++) {
                int aSlot = arrayParamSlots.get(i).intValue();
                Label nullArr = new Label();
                Label afterLen = new Label();
                mv.visitVarInsn(Opcodes.ALOAD, aSlot);
                mv.visitJumpInsn(Opcodes.IFNULL, nullArr);
                mv.visitVarInsn(Opcodes.ALOAD, aSlot);
                mv.visitInsn(Opcodes.ARRAYLENGTH);
                mv.visitJumpInsn(Opcodes.GOTO, afterLen);
                mv.visitLabel(nullArr);
                mv.visitInsn(Opcodes.ICONST_0);
                mv.visitLabel(afterLen);
                if (!firstArr) mv.visitInsn(Opcodes.IADD);
                firstArr = false;
            }
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "shouldDispatchNativeBatchChecked", "(I)Z", false);
        } else {
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "shouldDispatchNativeScalar", "()Z", false);
        }
        mv.visitJumpInsn(Opcodes.IFEQ, jvmFallback);

        int slot = 0;
        for (Param p : fn.params) {
            emitLoad(mv, slot, p.type);
            slot += p.type.isWideSlot() ? 2 : 1;
        }
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, internalName, nativeMethodName, desc, false);
        emitReturnInsn(mv, fn.returnType);

        mv.visitLabel(jvmFallback);
        slot = 0;
        for (Param p : fn.params) {
            emitLoad(mv, slot, p.type);
            slot += p.type.isWideSlot() ? 2 : 1;
        }
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, internalName, jvmMethodName, desc, false);
        emitReturnInsn(mv, fn.returnType);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private Object evalConstValue(ConstDecl c) {
        Long iv = tryEvalConstInt(c.value);
        if (iv != null) {
            if (c.type.base == BaseType.I64 || c.type.base == BaseType.PTR) return iv;
            return Integer.valueOf(iv.intValue());
        }
        Expr v = c.value;
        boolean neg = false;
        if (v instanceof UnaryExpr && "-".equals(((UnaryExpr) v).op)) {
            neg = true;
            v = ((UnaryExpr) v).operand;
        }
        if (v instanceof FloatLitExpr) {
            double val = ((FloatLitExpr) v).rawValue;
            if (neg) val = -val;
            if (c.type.base == BaseType.F32) return Float.valueOf((float) val);
            return Double.valueOf(val);
        }
        if (v instanceof BoolLitExpr) {
            return Integer.valueOf(((BoolLitExpr) v).value ? 1 : 0);
        }
        if (v instanceof StringLitExpr && c.type.base == BaseType.STR) {
            return ((StringLitExpr) v).value;
        }
        return null;
    }

    private Long tryEvalConstInt(Expr e) {
        if (e instanceof IntLitExpr) return Long.valueOf(((IntLitExpr) e).rawValue);
        if (e instanceof ColorLitExpr) return Long.valueOf(((ColorLitExpr) e).abgrValue);
        if (e instanceof SizeofExpr) return Long.valueOf(((SizeofExpr) e).resolvedBytes);
        if (e instanceof OffsetofExpr) return Long.valueOf(((OffsetofExpr) e).resolvedOffset);
        if (e instanceof FieldGetExpr && ((FieldGetExpr) e).isEnumVariant) {
            return Long.valueOf(((FieldGetExpr) e).resolvedEnumValue);
        }
        if (e instanceof UnaryExpr) {
            UnaryExpr u = (UnaryExpr) e;
            Long inner = tryEvalConstInt(u.operand);
            if (inner == null) return null;
            if ("-".equals(u.op)) return Long.valueOf(-inner.longValue());
            if ("~".equals(u.op)) return Long.valueOf(~inner.longValue());
        }
        if (e instanceof BinaryExpr) {
            BinaryExpr b = (BinaryExpr) e;
            if (b.resolvedType != null && (b.resolvedType.base == BaseType.I32 || b.resolvedType.base == BaseType.I64)) {
                Long l = tryEvalConstInt(b.left);
                Long r = tryEvalConstInt(b.right);
                if (l != null && r != null) {
                    long lv = l.longValue(), rv = r.longValue();
                    if ("+".equals(b.op)) return Long.valueOf(lv + rv);
                    if ("-".equals(b.op)) return Long.valueOf(lv - rv);
                    if ("*".equals(b.op)) return Long.valueOf(lv * rv);
                    if ("/".equals(b.op) && rv != 0L) return Long.valueOf(lv / rv);
                    if ("&".equals(b.op)) return Long.valueOf(lv & rv);
                    if ("|".equals(b.op)) return Long.valueOf(lv | rv);
                    if ("^".equals(b.op)) return Long.valueOf(lv ^ rv);
                    if ("<<".equals(b.op)) return Long.valueOf(lv << rv);
                    if (">>".equals(b.op)) return Long.valueOf(lv >> rv);
                    if (">>>".equals(b.op)) return Long.valueOf(lv >>> rv);
                }
            }
        }
        return null;
    }

    private void emitFunctionBody(ClassWriter cw, FnDecl fn, String methodName, int acc) {
        MethodVisitor mv = cw.visitMethod(acc, methodName, fn.jvmDescriptor(), null, null);
        mv.visitCode();

        FnEmitCtx ctx = new FnEmitCtx(fn, mv);
        for (Param p : fn.params) {
            ctx.allocLocal(p.name, p.type);
        }

        emitBlock(ctx, fn.body, false);

        boolean endsWithReturn = !fn.body.stmts.isEmpty()
                && fn.body.stmts.get(fn.body.stmts.size() - 1) instanceof ReturnStmt;
        if (!endsWithReturn) {
            if (fn.returnType.base == BaseType.VOID && !fn.returnType.isArray) {
                emitDefersLifo(ctx);
                mv.visitInsn(Opcodes.RETURN);
            } else {
                emitDefersLifo(ctx);
                emitDefaultReturn(mv, fn.returnType);
            }
        }
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private final class FnEmitCtx {
        final FnDecl fn;
        final MethodVisitor mv;
        final Deque<Map<String, LocalSlot>> scopes = new ArrayDeque<Map<String, LocalSlot>>();
        final Deque<List<BlockStmt>> deferScopes = new ArrayDeque<List<BlockStmt>>();
        final Deque<LoopLabels> loops = new ArrayDeque<LoopLabels>();
        int nextSlot = 0;

        FnEmitCtx(FnDecl fn, MethodVisitor mv) {
            this.fn = fn;
            this.mv = mv;
            this.scopes.push(new HashMap<String, LocalSlot>());
            this.deferScopes.push(new ArrayList<BlockStmt>());
        }

        LocalSlot allocLocal(String name, LyntraType type) {
            if (type.isStruct()) {
                StructDecl sd = structMap.get(type.typeName);
                Map<String, LocalSlot> fieldSlots = new LinkedHashMap<String, LocalSlot>();
                for (StructField sf : sd.fields) {
                    LocalSlot fs = new LocalSlot(nextSlot, sf.type);
                    nextSlot += sf.type.isWideSlot() ? 2 : 1;
                    fieldSlots.put(sf.name, fs);
                }
                LocalSlot structSlot = new LocalSlot(type, fieldSlots);
                scopes.peek().put(name, structSlot);
                return structSlot;
            }
            LocalSlot ls = new LocalSlot(nextSlot, type);
            nextSlot += type.isWideSlot() ? 2 : 1;
            scopes.peek().put(name, ls);
            return ls;
        }

        int allocTemp(LyntraType type) {
            int s = nextSlot;
            nextSlot += type.isWideSlot() ? 2 : 1;
            return s;
        }

        LocalSlot lookup(String name) {
            for (Map<String, LocalSlot> s : scopes) {
                LocalSlot ls = s.get(name);
                if (ls != null) return ls;
            }
            return null;
        }

        void pushScope() {
            scopes.push(new HashMap<String, LocalSlot>());
            deferScopes.push(new ArrayList<BlockStmt>());
        }
        void popScope() {
            scopes.pop();
            deferScopes.pop();
        }
    }

    private void emitBlock(FnEmitCtx ctx, BlockStmt block, boolean pushScope) {
        if (pushScope) ctx.pushScope();
        for (Stmt s : block.stmts) {
            emitStmt(ctx, s);
        }
        if (pushScope) {
            boolean endsWithJump = !block.stmts.isEmpty()
                    && (block.stmts.get(block.stmts.size() - 1) instanceof ReturnStmt
                    || block.stmts.get(block.stmts.size() - 1) instanceof BreakStmt
                    || block.stmts.get(block.stmts.size() - 1) instanceof ContinueStmt);
            if (!endsWithJump) {
                emitTopScopeDefersLifo(ctx);
            }
            ctx.popScope();
        }
    }

    private void emitTopScopeDefersLifo(FnEmitCtx ctx) {
        List<BlockStmt> top = ctx.deferScopes.peek();
        if (top == null || top.isEmpty()) return;
        List<BlockStmt> snap = new ArrayList<BlockStmt>(top);
        top.clear();
        for (int i = snap.size() - 1; i >= 0; i--) {
            emitBlock(ctx, snap.get(i), true);
        }
        top.addAll(snap);
    }

    private void emitDefersLifo(FnEmitCtx ctx) {
        // Snapshot all active defer scopes from innermost to outermost, clear during emission to avoid recursion
        List<List<BlockStmt>> scopeSnaps = new ArrayList<List<BlockStmt>>();
        for (List<BlockStmt> sc : ctx.deferScopes) {
            if (!sc.isEmpty()) {
                scopeSnaps.add(new ArrayList<BlockStmt>(sc));
            }
        }
        if (scopeSnaps.isEmpty()) return;
        List<List<BlockStmt>> origs = new ArrayList<List<BlockStmt>>(ctx.deferScopes);
        List<List<BlockStmt>> backups = new ArrayList<List<BlockStmt>>(origs.size());
        for (List<BlockStmt> sc : origs) {
            backups.add(new ArrayList<BlockStmt>(sc));
            sc.clear();
        }
        for (List<BlockStmt> snap : scopeSnaps) {
            for (int i = snap.size() - 1; i >= 0; i--) {
                emitBlock(ctx, snap.get(i), true);
            }
        }
        for (int i = 0; i < origs.size(); i++) {
            origs.get(i).addAll(backups.get(i));
        }
    }

    private void emitStmt(FnEmitCtx ctx, Stmt stmt) {
        MethodVisitor mv = ctx.mv;
        if (stmt instanceof BlockStmt) {
            emitBlock(ctx, (BlockStmt) stmt, true);
        } else if (stmt instanceof UnsafeBlockStmt) {
            emitBlock(ctx, ((UnsafeBlockStmt) stmt).body, true);
        } else if (stmt instanceof VarDeclStmt) {
            VarDeclStmt v = (VarDeclStmt) stmt;
            if (v.resolvedType.isStruct()) {
                LocalSlot dst = ctx.allocLocal(v.name, v.resolvedType);
                if (v.init instanceof StructLitExpr) {
                    StructLitExpr sl = (StructLitExpr) v.init;
                    for (Map.Entry<String, LocalSlot> fe : dst.structFields.entrySet()) {
                        emitExpr(ctx, sl.fieldInits.get(fe.getKey()));
                        emitStore(mv, fe.getValue().slot, fe.getValue().type);
                    }
                } else if (v.init instanceof VarRefExpr) {
                    LocalSlot src = ctx.lookup(((VarRefExpr) v.init).name);
                    for (Map.Entry<String, LocalSlot> fe : dst.structFields.entrySet()) {
                        LocalSlot srcF = src.structFields.get(fe.getKey());
                        emitLoad(mv, srcF.slot, srcF.type);
                        emitStore(mv, fe.getValue().slot, fe.getValue().type);
                    }
                }
            } else {
                emitExpr(ctx, v.init);
                LocalSlot slot = ctx.allocLocal(v.name, v.resolvedType);
                emitStore(mv, slot.slot, slot.type);
            }
        } else if (stmt instanceof AssignStmt) {
            AssignStmt a = (AssignStmt) stmt;
            LocalSlot slot = ctx.lookup(a.target);
            if (slot.type.isStruct() && "=".equals(a.op)) {
                if (a.value instanceof StructLitExpr) {
                    StructLitExpr sl = (StructLitExpr) a.value;
                    for (Map.Entry<String, LocalSlot> fe : slot.structFields.entrySet()) {
                        emitExpr(ctx, sl.fieldInits.get(fe.getKey()));
                        emitStore(mv, fe.getValue().slot, fe.getValue().type);
                    }
                } else if (a.value instanceof VarRefExpr) {
                    LocalSlot src = ctx.lookup(((VarRefExpr) a.value).name);
                    for (Map.Entry<String, LocalSlot> fe : slot.structFields.entrySet()) {
                        LocalSlot srcF = src.structFields.get(fe.getKey());
                        emitLoad(mv, srcF.slot, srcF.type);
                        emitStore(mv, fe.getValue().slot, fe.getValue().type);
                    }
                }
                return;
            }
            if ("=".equals(a.op)) {
                emitExpr(ctx, a.value);
            } else {
                emitLoad(mv, slot.slot, slot.type);
                emitExpr(ctx, a.value);
                emitCompoundOp(mv, a.op, slot.type.base);
            }
            emitStore(mv, slot.slot, slot.type);
        } else if (stmt instanceof FieldAssignStmt) {
            FieldAssignStmt fa = (FieldAssignStmt) stmt;
            LocalSlot sSlot = ctx.lookup(fa.targetVar);
            LocalSlot fSlot = sSlot.structFields.get(fa.fieldName);
            if ("=".equals(fa.op)) {
                emitExpr(ctx, fa.value);
            } else {
                emitLoad(mv, fSlot.slot, fSlot.type);
                emitExpr(ctx, fa.value);
                emitCompoundOp(mv, fa.op, fSlot.type.base);
            }
            emitStore(mv, fSlot.slot, fSlot.type);
        } else if (stmt instanceof IndexAssignStmt) {
            IndexAssignStmt ia = (IndexAssignStmt) stmt;
            LocalSlot arr = ctx.lookup(ia.arrayName);
            BaseType elem = arr.type.base;
            if ("=".equals(ia.op)) {
                mv.visitVarInsn(Opcodes.ALOAD, arr.slot);
                emitExpr(ctx, ia.index);
                emitExpr(ctx, ia.value);
                if (ia.uncheckedFast) {
                    emitFastArrayStore(mv, elem);
                } else {
                    emitArrayStore(mv, elem);
                }
            } else {
                int idxTmp = ctx.allocTemp(LyntraType.prim(BaseType.I32));
                emitExpr(ctx, ia.index);
                mv.visitVarInsn(Opcodes.ISTORE, idxTmp);
                mv.visitVarInsn(Opcodes.ALOAD, arr.slot);
                mv.visitVarInsn(Opcodes.ILOAD, idxTmp);
                mv.visitVarInsn(Opcodes.ALOAD, arr.slot);
                mv.visitVarInsn(Opcodes.ILOAD, idxTmp);
                if (ia.uncheckedFast) {
                    emitFastArrayLoad(mv, elem);
                } else {
                    emitArrayLoad(mv, elem);
                }
                emitExpr(ctx, ia.value);
                emitCompoundOp(mv, ia.op, elem);
                if (ia.uncheckedFast) {
                    emitFastArrayStore(mv, elem);
                } else {
                    emitArrayStore(mv, elem);
                }
            }
        } else if (stmt instanceof IfStmt) {
            IfStmt ifs = (IfStmt) stmt;
            Label endLabel = new Label();
            for (IfBranch br : ifs.branches) {
                Label nextLabel = new Label();
                emitExpr(ctx, br.condition);
                mv.visitJumpInsn(Opcodes.IFEQ, nextLabel);
                emitBlock(ctx, br.body, true);
                mv.visitJumpInsn(Opcodes.GOTO, endLabel);
                mv.visitLabel(nextLabel);
            }
            if (ifs.elseBody != null) {
                emitBlock(ctx, ifs.elseBody, true);
            }
            mv.visitLabel(endLabel);
        } else if (stmt instanceof WhileStmt) {
            WhileStmt ws = (WhileStmt) stmt;
            Label head = new Label();
            Label end = new Label();
            ctx.loops.push(new LoopLabels(end, head));
            mv.visitLabel(head);
            emitExpr(ctx, ws.condition);
            mv.visitJumpInsn(Opcodes.IFEQ, end);
            emitBlock(ctx, ws.body, true);
            mv.visitJumpInsn(Opcodes.GOTO, head);
            mv.visitLabel(end);
            ctx.loops.pop();
        } else if (stmt instanceof ForRangeStmt) {
            emitForRange(ctx, (ForRangeStmt) stmt);
        } else if (stmt instanceof MatchStmt) {
            MatchStmt ms = (MatchStmt) stmt;
            emitExpr(ctx, ms.subject);
            int subjSlot = ctx.allocTemp(LyntraType.prim(BaseType.I32));
            mv.visitVarInsn(Opcodes.ISTORE, subjSlot);
            Label endLabel = new Label();
            for (MatchArm arm : ms.arms) {
                if (arm.isWildcard) {
                    emitBlock(ctx, arm.body, true);
                    mv.visitJumpInsn(Opcodes.GOTO, endLabel);
                } else {
                    Label bodyLabel = new Label();
                    Label nextArm = new Label();
                    for (MatchPattern mp : arm.patterns) {
                        mv.visitVarInsn(Opcodes.ILOAD, subjSlot);
                        emitIntConst(mv, mp.resolvedValue);
                        mv.visitJumpInsn(Opcodes.IF_ICMPEQ, bodyLabel);
                    }
                    mv.visitJumpInsn(Opcodes.GOTO, nextArm);
                    mv.visitLabel(bodyLabel);
                    emitBlock(ctx, arm.body, true);
                    mv.visitJumpInsn(Opcodes.GOTO, endLabel);
                    mv.visitLabel(nextArm);
                }
            }
            mv.visitLabel(endLabel);
        } else if (stmt instanceof DeferStmt) {
            ctx.deferScopes.peek().add(((DeferStmt) stmt).body);
        } else if (stmt instanceof GoSpawnStmt) {
            emitGoSpawn(ctx, (GoSpawnStmt) stmt);
        } else if (stmt instanceof ReturnStmt) {
            ReturnStmt rs = (ReturnStmt) stmt;
            if (rs.value != null) {
                emitDefersLifo(ctx);
                emitExpr(ctx, rs.value);
                emitReturnInsn(mv, ctx.fn.returnType);
            } else {
                emitDefersLifo(ctx);
                mv.visitInsn(Opcodes.RETURN);
            }
        } else if (stmt instanceof BreakStmt) {
            mv.visitJumpInsn(Opcodes.GOTO, ctx.loops.peek().breakLabel);
        } else if (stmt instanceof ContinueStmt) {
            mv.visitJumpInsn(Opcodes.GOTO, ctx.loops.peek().continueLabel);
        } else if (stmt instanceof ExprStmt) {
            Expr e = ((ExprStmt) stmt).expr;
            emitExpr(ctx, e);
            if (e.resolvedType != null && e.resolvedType.base != BaseType.VOID) {
                mv.visitInsn(e.resolvedType.isWideSlot() ? Opcodes.POP2 : Opcodes.POP);
            }
        }
    }

    private void emitForRange(FnEmitCtx ctx, ForRangeStmt fr) {
        MethodVisitor mv = ctx.mv;
        ctx.pushScope();
        emitExpr(ctx, fr.startExpr);
        LocalSlot varSlot = ctx.allocLocal(fr.varName, LyntraType.prim(BaseType.I32));
        mv.visitVarInsn(Opcodes.ISTORE, varSlot.slot);
        emitExpr(ctx, fr.endExpr);
        int endSlot = ctx.allocTemp(LyntraType.prim(BaseType.I32));
        mv.visitVarInsn(Opcodes.ISTORE, endSlot);

        int effUnroll = fr.unrollFactor;
        if (effUnroll > 1 && fr.stepExpr == null && !fr.inclusive && !hasControlFlowEscape(fr.body)) {
            // Automatic N-way unrolled main loop + clean scalar tail!
            int limitSlot = ctx.allocTemp(LyntraType.prim(BaseType.I32));
            mv.visitVarInsn(Opcodes.ILOAD, endSlot);
            emitIntConst(mv, effUnroll - 1);
            mv.visitInsn(Opcodes.ISUB);
            mv.visitVarInsn(Opcodes.ISTORE, limitSlot);

            Label unrollHead = new Label();
            Label tailHead = new Label();
            Label tailStep = new Label();
            Label endLabel = new Label();

            mv.visitLabel(unrollHead);
            mv.visitVarInsn(Opcodes.ILOAD, varSlot.slot);
            mv.visitVarInsn(Opcodes.ILOAD, limitSlot);
            mv.visitJumpInsn(Opcodes.IF_ICMPGE, tailHead);
            for (int u = 0; u < effUnroll; u++) {
                emitBlock(ctx, fr.body, true);
                mv.visitIincInsn(varSlot.slot, 1);
            }
            mv.visitJumpInsn(Opcodes.GOTO, unrollHead);

            // Scalar tail
            ctx.loops.push(new LoopLabels(endLabel, tailStep));
            mv.visitLabel(tailHead);
            mv.visitVarInsn(Opcodes.ILOAD, varSlot.slot);
            mv.visitVarInsn(Opcodes.ILOAD, endSlot);
            mv.visitJumpInsn(Opcodes.IF_ICMPGE, endLabel);
            emitBlock(ctx, fr.body, true);
            mv.visitLabel(tailStep);
            mv.visitIincInsn(varSlot.slot, 1);
            mv.visitJumpInsn(Opcodes.GOTO, tailHead);
            mv.visitLabel(endLabel);
            ctx.loops.pop();
            ctx.popScope();
            return;
        }

        int stepSlot = -1;
        if (fr.stepExpr != null) {
            emitExpr(ctx, fr.stepExpr);
            stepSlot = ctx.allocTemp(LyntraType.prim(BaseType.I32));
            mv.visitVarInsn(Opcodes.ISTORE, stepSlot);
        }

        Label condLabel = new Label();
        Label stepLabel = new Label();
        Label endLabel = new Label();
        ctx.loops.push(new LoopLabels(endLabel, stepLabel));

        mv.visitLabel(condLabel);
        mv.visitVarInsn(Opcodes.ILOAD, varSlot.slot);
        mv.visitVarInsn(Opcodes.ILOAD, endSlot);
        mv.visitJumpInsn(fr.inclusive ? Opcodes.IF_ICMPGT : Opcodes.IF_ICMPGE, endLabel);
        emitBlock(ctx, fr.body, true);
        mv.visitLabel(stepLabel);
        if (stepSlot < 0) {
            mv.visitIincInsn(varSlot.slot, 1);
        } else {
            mv.visitVarInsn(Opcodes.ILOAD, varSlot.slot);
            mv.visitVarInsn(Opcodes.ILOAD, stepSlot);
            mv.visitInsn(Opcodes.IADD);
            mv.visitVarInsn(Opcodes.ISTORE, varSlot.slot);
        }
        mv.visitJumpInsn(Opcodes.GOTO, condLabel);
        mv.visitLabel(endLabel);

        ctx.loops.pop();
        ctx.popScope();
    }

    private static boolean hasControlFlowEscape(Stmt s) {
        if (s instanceof BreakStmt || s instanceof ContinueStmt || s instanceof ReturnStmt || s instanceof DeferStmt) {
            return true;
        }
        if (s instanceof BlockStmt) {
            for (Stmt c : ((BlockStmt) s).stmts) if (hasControlFlowEscape(c)) return true;
        } else if (s instanceof UnsafeBlockStmt) {
            return hasControlFlowEscape(((UnsafeBlockStmt) s).body);
        } else if (s instanceof IfStmt) {
            IfStmt ifs = (IfStmt) s;
            for (IfBranch br : ifs.branches) if (hasControlFlowEscape(br.body)) return true;
            if (ifs.elseBody != null && hasControlFlowEscape(ifs.elseBody)) return true;
        } else if (s instanceof MatchStmt) {
            for (MatchArm a : ((MatchStmt) s).arms) if (hasControlFlowEscape(a.body)) return true;
        }
        return false;
    }

    private void emitGoSpawn(FnEmitCtx ctx, GoSpawnStmt gs) {
        FnDecl target = fnMap.get(gs.fnName);
        String taskInternal = internalName + "$GoTask" + (++goTaskCounter);

        ClassWriter tcw = newSafeClassWriter();
        tcw.visit(Opcodes.V1_8, Opcodes.ACC_FINAL | Opcodes.ACC_SUPER,
                taskInternal, null, "java/lang/Object", new String[]{"java/lang/Runnable"});

        StringBuilder ctorDesc = new StringBuilder("(");
        for (int i = 0; i < target.params.size(); i++) {
            String fd = target.params.get(i).type.jvmDescriptor();
            tcw.visitField(Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL, "a" + i, fd, null, null).visitEnd();
            ctorDesc.append(fd);
        }
        ctorDesc.append(")V");

        MethodVisitor cmv = tcw.visitMethod(0, "<init>", ctorDesc.toString(), null, null);
        cmv.visitCode();
        cmv.visitVarInsn(Opcodes.ALOAD, 0);
        cmv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        int slot = 1;
        for (int i = 0; i < target.params.size(); i++) {
            LyntraType pt = target.params.get(i).type;
            cmv.visitVarInsn(Opcodes.ALOAD, 0);
            emitLoad(cmv, slot, pt);
            cmv.visitFieldInsn(Opcodes.PUTFIELD, taskInternal, "a" + i, pt.jvmDescriptor());
            slot += pt.isWideSlot() ? 2 : 1;
        }
        cmv.visitInsn(Opcodes.RETURN);
        cmv.visitMaxs(0, 0);
        cmv.visitEnd();

        MethodVisitor rmv = tcw.visitMethod(Opcodes.ACC_PUBLIC, "run", "()V", null, null);
        rmv.visitCode();
        for (int i = 0; i < target.params.size(); i++) {
            LyntraType pt = target.params.get(i).type;
            rmv.visitVarInsn(Opcodes.ALOAD, 0);
            rmv.visitFieldInsn(Opcodes.GETFIELD, taskInternal, "a" + i, pt.jvmDescriptor());
        }
        rmv.visitMethodInsn(Opcodes.INVOKESTATIC, internalName, target.name, target.jvmDescriptor(), false);
        if (target.returnType.base != BaseType.VOID) {
            rmv.visitInsn(target.returnType.isWideSlot() ? Opcodes.POP2 : Opcodes.POP);
        }
        rmv.visitInsn(Opcodes.RETURN);
        rmv.visitMaxs(0, 0);
        rmv.visitEnd();
        tcw.visitEnd();
        extraClasses.put(taskInternal, tcw.toByteArray());

        MethodVisitor mv = ctx.mv;
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/util/concurrent/ForkJoinPool",
                "commonPool", "()Ljava/util/concurrent/ForkJoinPool;", false);
        mv.visitTypeInsn(Opcodes.NEW, taskInternal);
        mv.visitInsn(Opcodes.DUP);
        for (Expr arg : gs.args) {
            emitExpr(ctx, arg);
        }
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, taskInternal, "<init>", ctorDesc.toString(), false);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/util/concurrent/ForkJoinPool",
                "execute", "(Ljava/lang/Runnable;)V", false);
    }

    private void emitExpr(FnEmitCtx ctx, Expr expr) {
        MethodVisitor mv = ctx.mv;
        // Compile-time constant folding for integer expressions!
        if (expr instanceof BinaryExpr || expr instanceof SizeofExpr || expr instanceof OffsetofExpr) {
            Long folded = tryEvalConstInt(expr);
            if (folded != null && expr.resolvedType != null && !expr.resolvedType.isArray) {
                if (expr.resolvedType.base == BaseType.I64 || expr.resolvedType.base == BaseType.PTR) {
                    emitLongConst(mv, folded.longValue());
                    return;
                }
                if (expr.resolvedType.base.isInt32Jvm()) {
                    emitIntConst(mv, folded.intValue());
                    return;
                }
            }
        }
        if (expr instanceof IntLitExpr) {
            IntLitExpr il = (IntLitExpr) expr;
            if (il.resolvedType.base == BaseType.I64 || il.resolvedType.base == BaseType.PTR) {
                emitLongConst(mv, il.rawValue);
            } else {
                emitIntConst(mv, (int) il.rawValue);
            }
            return;
        }
        if (expr instanceof FloatLitExpr) {
            FloatLitExpr fl = (FloatLitExpr) expr;
            if (fl.resolvedType.base == BaseType.F32) {
                emitFloatConst(mv, (float) fl.rawValue);
            } else {
                emitDoubleConst(mv, fl.rawValue);
            }
            return;
        }
        if (expr instanceof BoolLitExpr) {
            mv.visitInsn(((BoolLitExpr) expr).value ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
            return;
        }
        if (expr instanceof ColorLitExpr) {
            emitIntConst(mv, ((ColorLitExpr) expr).abgrValue);
            return;
        }
        if (expr instanceof StringLitExpr) {
            mv.visitLdcInsn(((StringLitExpr) expr).value);
            return;
        }
        if (expr instanceof FieldGetExpr) {
            FieldGetExpr fg = (FieldGetExpr) expr;
            if (fg.isEnumVariant) {
                emitIntConst(mv, fg.resolvedEnumValue);
            } else {
                LocalSlot sSlot = ctx.lookup(fg.targetName);
                LocalSlot fSlot = sSlot.structFields.get(fg.fieldName);
                emitLoad(mv, fSlot.slot, fSlot.type);
            }
            return;
        }
        if (expr instanceof TernaryExpr) {
            TernaryExpr te = (TernaryExpr) expr;
            Label elseLbl = new Label();
            Label endLbl = new Label();
            emitExpr(ctx, te.condExpr);
            mv.visitJumpInsn(Opcodes.IFEQ, elseLbl);
            emitExpr(ctx, te.thenExpr);
            mv.visitJumpInsn(Opcodes.GOTO, endLbl);
            mv.visitLabel(elseLbl);
            emitExpr(ctx, te.elseExpr);
            mv.visitLabel(endLbl);
            return;
        }
        if (expr instanceof VarRefExpr) {
            VarRefExpr vr = (VarRefExpr) expr;
            ConstDecl c = constMap.get(vr.name);
            if (c != null) {
                mv.visitFieldInsn(Opcodes.GETSTATIC, internalName, c.name, c.type.jvmDescriptor());
                return;
            }
            LocalSlot ls = ctx.lookup(vr.name);
            emitLoad(mv, ls.slot, ls.type);
            return;
        }
        if (expr instanceof MoveExpr) {
            LocalSlot ls = ctx.lookup(((MoveExpr) expr).varName);
            emitLoad(mv, ls.slot, ls.type);
            return;
        }
        if (expr instanceof UnaryExpr) {
            UnaryExpr u = (UnaryExpr) expr;
            emitExpr(ctx, u.operand);
            BaseType bt = u.operand.resolvedType.base;
            if ("-".equals(u.op)) {
                mv.visitInsn(bt == BaseType.I64 ? Opcodes.LNEG
                        : bt == BaseType.F32 ? Opcodes.FNEG
                        : bt == BaseType.F64 ? Opcodes.DNEG : Opcodes.INEG);
            } else if ("~".equals(u.op)) {
                if (bt == BaseType.I64) {
                    mv.visitLdcInsn(Long.valueOf(-1L));
                    mv.visitInsn(Opcodes.LXOR);
                } else {
                    mv.visitInsn(Opcodes.ICONST_M1);
                    mv.visitInsn(Opcodes.IXOR);
                }
            } else if ("!".equals(u.op)) {
                mv.visitInsn(Opcodes.ICONST_1);
                mv.visitInsn(Opcodes.IXOR);
            }
            return;
        }
        if (expr instanceof CastExpr) {
            CastExpr ce = (CastExpr) expr;
            emitExpr(ctx, ce.value);
            emitCast(mv, ce.value.resolvedType.base, ce.target);
            return;
        }
        if (expr instanceof IndexGetExpr) {
            IndexGetExpr ig = (IndexGetExpr) expr;
            LocalSlot arr = ctx.lookup(ig.arrayName);
            mv.visitVarInsn(Opcodes.ALOAD, arr.slot);
            emitExpr(ctx, ig.index);
            if (ig.uncheckedFast) {
                emitFastArrayLoad(mv, arr.type.base);
            } else {
                emitArrayLoad(mv, arr.type.base);
            }
            return;
        }
        if (expr instanceof BinaryExpr) {
            emitBinary(ctx, (BinaryExpr) expr);
            return;
        }
        if (expr instanceof CallExpr) {
            emitCall(ctx, (CallExpr) expr);
        }
    }

    private void emitBinary(FnEmitCtx ctx, BinaryExpr b) {
        MethodVisitor mv = ctx.mv;
        if ("&&".equals(b.op)) {
            Label falseLbl = new Label();
            Label endLbl = new Label();
            emitExpr(ctx, b.left);
            mv.visitJumpInsn(Opcodes.IFEQ, falseLbl);
            emitExpr(ctx, b.right);
            mv.visitJumpInsn(Opcodes.GOTO, endLbl);
            mv.visitLabel(falseLbl);
            mv.visitInsn(Opcodes.ICONST_0);
            mv.visitLabel(endLbl);
            return;
        }
        if ("||".equals(b.op)) {
            Label trueLbl = new Label();
            Label endLbl = new Label();
            emitExpr(ctx, b.left);
            mv.visitJumpInsn(Opcodes.IFNE, trueLbl);
            emitExpr(ctx, b.right);
            mv.visitJumpInsn(Opcodes.GOTO, endLbl);
            mv.visitLabel(trueLbl);
            mv.visitInsn(Opcodes.ICONST_1);
            mv.visitLabel(endLbl);
            return;
        }

        BaseType lt = b.left.resolvedType.base;
        // Strength reduction: integer multiply by positive power of 2 -> shift left!
        if ("*".equals(b.op) && (lt == BaseType.I32 || lt == BaseType.I64)) {
            Long rc = tryEvalConstInt(b.right);
            if (rc != null && rc.longValue() > 0L && (rc.longValue() & (rc.longValue() - 1L)) == 0L) {
                int shift = Long.numberOfTrailingZeros(rc.longValue());
                emitExpr(ctx, b.left);
                if (shift > 0) {
                    emitIntConst(mv, shift);
                    mv.visitInsn(lt == BaseType.I64 ? Opcodes.LSHL : Opcodes.ISHL);
                }
                return;
            }
        }

        emitExpr(ctx, b.left);
        emitExpr(ctx, b.right);
        if ("==".equals(b.op) || "!=".equals(b.op) || "<".equals(b.op)
                || "<=".equals(b.op) || ">".equals(b.op) || ">=".equals(b.op)) {
            emitCompare(mv, b.op, lt);
            return;
        }
        emitArithOp(mv, b.op, lt);
    }

    private void emitCall(FnEmitCtx ctx, CallExpr call) {
        MethodVisitor mv = ctx.mv;
        String n = LyntraIntrinsics.normalize(call.name);
        List<Expr> a = call.args;

        if ("len".equals(n)) {
            emitExpr(ctx, a.get(0));
            mv.visitInsn(Opcodes.ARRAYLENGTH);
            return;
        }
        if ("popcnt".equals(n)) {
            emitExpr(ctx, a.get(0));
            boolean is64 = a.get(0).resolvedType.base == BaseType.I64;
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, is64 ? "java/lang/Long" : "java/lang/Integer",
                    "bitCount", is64 ? "(J)I" : "(I)I", false);
            return;
        }
        if ("ctz".equals(n)) {
            emitExpr(ctx, a.get(0));
            boolean is64 = a.get(0).resolvedType.base == BaseType.I64;
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, is64 ? "java/lang/Long" : "java/lang/Integer",
                    "numberOfTrailingZeros", is64 ? "(J)I" : "(I)I", false);
            return;
        }
        if ("clz".equals(n)) {
            emitExpr(ctx, a.get(0));
            boolean is64 = a.get(0).resolvedType.base == BaseType.I64;
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, is64 ? "java/lang/Long" : "java/lang/Integer",
                    "numberOfLeadingZeros", is64 ? "(J)I" : "(I)I", false);
            return;
        }
        if ("rotl".equals(n) || "rotr".equals(n)) {
            emitExpr(ctx, a.get(0));
            emitExpr(ctx, a.get(1));
            boolean is64 = a.get(0).resolvedType.base == BaseType.I64;
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, is64 ? "java/lang/Long" : "java/lang/Integer",
                    "rotl".equals(n) ? "rotateLeft" : "rotateRight", is64 ? "(JI)J" : "(II)I", false);
            return;
        }
        if ("bswap".equals(n)) {
            emitExpr(ctx, a.get(0));
            boolean is64 = a.get(0).resolvedType.base == BaseType.I64;
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, is64 ? "java/lang/Long" : "java/lang/Integer",
                    "reverseBytes", is64 ? "(J)J" : "(I)I", false);
            return;
        }
        if ("abs".equals(n)) {
            emitExpr(ctx, a.get(0));
            String d = a.get(0).resolvedType.base.isInt32Jvm() ? "I" : a.get(0).resolvedType.base.jvmDesc;
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Math", "abs", "(" + d + ")" + d, false);
            return;
        }
        if ("sqrt".equals(n)) {
            boolean isF32 = a.get(0).resolvedType.base == BaseType.F32;
            emitExpr(ctx, a.get(0));
            if (isF32) mv.visitInsn(Opcodes.F2D);
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Math", "sqrt", "(D)D", false);
            if (isF32) mv.visitInsn(Opcodes.D2F);
            return;
        }
        if ("rsqrt".equals(n)) {
            boolean isF32 = a.get(0).resolvedType.base == BaseType.F32;
            emitExpr(ctx, a.get(0));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL,
                    isF32 ? "fastRsqrtF32" : "fastRsqrtF64", isF32 ? "(F)F" : "(D)D", false);
            return;
        }
        if ("floor_i32".equals(n)) {
            boolean isF32 = a.get(0).resolvedType.base == BaseType.F32;
            emitExpr(ctx, a.get(0));
            if (isF32) mv.visitInsn(Opcodes.F2D);
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Math", "floor", "(D)D", false);
            mv.visitInsn(Opcodes.D2I);
            return;
        }
        if ("min".equals(n) || "max".equals(n)) {
            emitExpr(ctx, a.get(0));
            emitExpr(ctx, a.get(1));
            String d = a.get(0).resolvedType.base.isInt32Jvm() ? "I" : a.get(0).resolvedType.base.jvmDesc;
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Math", n, "(" + d + d + ")" + d, false);
            return;
        }
        if ("clamp".equals(n)) {
            String d = a.get(0).resolvedType.base.isInt32Jvm() ? "I" : a.get(0).resolvedType.base.jvmDesc;
            emitExpr(ctx, a.get(0));
            emitExpr(ctx, a.get(1));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Math", "max", "(" + d + d + ")" + d, false);
            emitExpr(ctx, a.get(2));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Math", "min", "(" + d + d + ")" + d, false);
            return;
        }
        if ("fma".equals(n)) {
            // Java 8 safe (no Math.fma java 9+ dependency); @native C23 emits real FMA3/NEON fmaf/fma!
            boolean isF32 = a.get(0).resolvedType.base == BaseType.F32;
            emitExpr(ctx, a.get(0));
            emitExpr(ctx, a.get(1));
            mv.visitInsn(isF32 ? Opcodes.FMUL : Opcodes.DMUL);
            emitExpr(ctx, a.get(2));
            mv.visitInsn(isF32 ? Opcodes.FADD : Opcodes.DADD);
            return;
        }
        if ("lerp".equals(n)) {
            boolean isF32 = a.get(0).resolvedType.base == BaseType.F32;
            int aTmp = ctx.allocTemp(a.get(0).resolvedType);
            emitExpr(ctx, a.get(0));
            emitStore(mv, aTmp, a.get(0).resolvedType);
            emitLoad(mv, aTmp, a.get(0).resolvedType);
            emitExpr(ctx, a.get(1));
            emitLoad(mv, aTmp, a.get(0).resolvedType);
            mv.visitInsn(isF32 ? Opcodes.FSUB : Opcodes.DSUB);
            emitExpr(ctx, a.get(2));
            mv.visitInsn(isF32 ? Opcodes.FMUL : Opcodes.DMUL);
            mv.visitInsn(isF32 ? Opcodes.FADD : Opcodes.DADD);
            return;
        }
        if ("select".equals(n)) {
            Label falseLbl = new Label();
            Label endLbl = new Label();
            emitExpr(ctx, a.get(0));
            mv.visitJumpInsn(Opcodes.IFEQ, falseLbl);
            emitExpr(ctx, a.get(1));
            mv.visitJumpInsn(Opcodes.GOTO, endLbl);
            mv.visitLabel(falseLbl);
            emitExpr(ctx, a.get(2));
            mv.visitLabel(endLbl);
            return;
        }
        if ("f32_to_bits".equals(n)) {
            emitExpr(ctx, a.get(0));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Float", "floatToRawIntBits", "(F)I", false);
            return;
        }
        if ("bits_to_f32".equals(n)) {
            emitExpr(ctx, a.get(0));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Float", "intBitsToFloat", "(I)F", false);
            return;
        }
        if ("f64_to_bits".equals(n)) {
            emitExpr(ctx, a.get(0));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Double", "doubleToRawLongBits", "(D)J", false);
            return;
        }
        if ("bits_to_f64".equals(n)) {
            emitExpr(ctx, a.get(0));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Double", "longBitsToDouble", "(J)D", false);
            return;
        }
        if ("ptr_null".equals(n)) {
            mv.visitInsn(Opcodes.LCONST_0);
            return;
        }
        if ("ptr_is_null".equals(n)) {
            emitExpr(ctx, a.get(0));
            mv.visitInsn(Opcodes.LCONST_0);
            emitCompare(mv, "==", BaseType.PTR);
            return;
        }
        // ---- Lyntra 1.0 Minecraft-Native & Visual-Quality Intrinsics ----
        if ("pack_blockpos".equals(n)) {
            emitExpr(ctx, a.get(0)); emitExpr(ctx, a.get(1)); emitExpr(ctx, a.get(2));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "packBlockPos", "(III)J", false);
            return;
        }
        if ("unpack_bx".equals(n)) {
            emitExpr(ctx, a.get(0));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "unpackBx", "(J)I", false);
            return;
        }
        if ("unpack_by".equals(n)) {
            emitExpr(ctx, a.get(0));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "unpackBy", "(J)I", false);
            return;
        }
        if ("unpack_bz".equals(n)) {
            emitExpr(ctx, a.get(0));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "unpackBz", "(J)I", false);
            return;
        }
        if ("pack_chunkpos".equals(n)) {
            emitExpr(ctx, a.get(0)); emitExpr(ctx, a.get(1));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "packChunkPos", "(II)J", false);
            return;
        }
        if ("pack_sectionpos".equals(n)) {
            emitExpr(ctx, a.get(0)); emitExpr(ctx, a.get(1)); emitExpr(ctx, a.get(2));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "packSectionPos", "(III)J", false);
            return;
        }
        if ("section_idx".equals(n)) {
            emitExpr(ctx, a.get(0)); emitExpr(ctx, a.get(1)); emitExpr(ctx, a.get(2));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "sectionIdx", "(III)I", false);
            return;
        }
        if ("tensor_coarse".equals(n)) {
            emitExpr(ctx, a.get(0)); emitExpr(ctx, a.get(1)); emitExpr(ctx, a.get(2));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "tensorCoarse", "(III)I", false);
            return;
        }
        if ("tensor_fine".equals(n)) {
            emitExpr(ctx, a.get(0)); emitExpr(ctx, a.get(1)); emitExpr(ctx, a.get(2));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "tensorFine", "(III)I", false);
            return;
        }
        if ("pack_light".equals(n)) {
            emitExpr(ctx, a.get(0)); emitExpr(ctx, a.get(1));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "packLight", "(II)I", false);
            return;
        }
        if ("unpack_block_light".equals(n)) {
            emitExpr(ctx, a.get(0));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "unpackBlockLight", "(I)I", false);
            return;
        }
        if ("unpack_sky_light".equals(n)) {
            emitExpr(ctx, a.get(0));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "unpackSkyLight", "(I)I", false);
            return;
        }
        if ("pack_abgr".equals(n)) {
            emitExpr(ctx, a.get(0)); emitExpr(ctx, a.get(1)); emitExpr(ctx, a.get(2)); emitExpr(ctx, a.get(3));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "packAbgr", "(IIII)I", false);
            return;
        }
        if ("smoothstep".equals(n)) {
            emitExpr(ctx, a.get(0)); emitExpr(ctx, a.get(1)); emitExpr(ctx, a.get(2));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "smoothstepF32", "(FFF)F", false);
            return;
        }
        if ("srgb_to_linear".equals(n)) {
            emitExpr(ctx, a.get(0));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "srgbToLinearF32", "(F)F", false);
            return;
        }
        if ("linear_to_srgb".equals(n)) {
            emitExpr(ctx, a.get(0));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "linearToSrgbF32", "(F)F", false);
            return;
        }
        if ("aces_tonemap".equals(n)) {
            emitExpr(ctx, a.get(0));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "acesTonemapF32", "(F)F", false);
            return;
        }
        // ---- Lyntra 1.0 First-Class Color & Minecraft Formatting Code Intrinsics ----
        if ("rgb".equals(n)) {
            emitExpr(ctx, a.get(0)); emitExpr(ctx, a.get(1)); emitExpr(ctx, a.get(2));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "rgbColor", "(III)I", false);
            return;
        }
        if ("rgba".equals(n)) {
            emitExpr(ctx, a.get(0)); emitExpr(ctx, a.get(1)); emitExpr(ctx, a.get(2)); emitExpr(ctx, a.get(3));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "packAbgr", "(IIII)I", false);
            return;
        }
        if ("hsl_to_color".equals(n)) {
            emitExpr(ctx, a.get(0)); emitExpr(ctx, a.get(1)); emitExpr(ctx, a.get(2));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "hslToColor", "(FFF)I", false);
            return;
        }
        if ("mc_color".equals(n)) {
            emitExpr(ctx, a.get(0));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "mcColor", "(I)I", false);
            return;
        }
        if ("color_r".equals(n)) {
            emitExpr(ctx, a.get(0));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "colorR", "(I)I", false);
            return;
        }
        if ("color_g".equals(n)) {
            emitExpr(ctx, a.get(0));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "colorG", "(I)I", false);
            return;
        }
        if ("color_b".equals(n)) {
            emitExpr(ctx, a.get(0));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "colorB", "(I)I", false);
            return;
        }
        if ("color_a".equals(n)) {
            emitExpr(ctx, a.get(0));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "colorA", "(I)I", false);
            return;
        }
        if ("color_to_abgr".equals(n) || "abgr_to_color".equals(n)) {
            emitExpr(ctx, a.get(0)); // Zero-cost identity!
            return;
        }
        if ("color_to_argb".equals(n) || "argb_to_color".equals(n)) {
            emitExpr(ctx, a.get(0));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "colorSwapRb", "(I)I", false);
            return;
        }
        if ("color_luma".equals(n)) {
            emitExpr(ctx, a.get(0));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "colorLuma", "(I)F", false);
            return;
        }
        if ("color_mix".equals(n)) {
            emitExpr(ctx, a.get(0)); emitExpr(ctx, a.get(1)); emitExpr(ctx, a.get(2));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "colorMixLinear", "(IIF)I", false);
            return;
        }
        if ("color_shade".equals(n)) {
            emitExpr(ctx, a.get(0)); emitExpr(ctx, a.get(1));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "colorShadeLinear", "(IF)I", false);
            return;
        }
        if ("color_saturate".equals(n)) {
            emitExpr(ctx, a.get(0)); emitExpr(ctx, a.get(1));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "colorSaturate", "(IF)I", false);
            return;
        }
        if ("println".equals(n) && a.isEmpty()) {
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "printlnEmpty", "()V", false);
            return;
        }
        if ("print".equals(n) || "println".equals(n)) {
            boolean endWithNewline = "println".equals(n);
            for (int i = 0; i < a.size(); i++) {
                Expr arg = a.get(i);
                emitExpr(ctx, arg);
                BaseType bt = arg.resolvedType.base;
                boolean isLast = (i == a.size() - 1);
                String pfx = (endWithNewline && isLast) ? "println" : "print";
                if (bt == BaseType.STR) mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, pfx + "Str", "(Ljava/lang/String;)V", false);
                else if (bt == BaseType.COLOR) mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, pfx + "Color", "(I)V", false);
                else if (bt == BaseType.BOOL) mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, pfx + "Bool", "(Z)V", false);
                else if (bt == BaseType.PTR) mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, pfx + "Ptr", "(J)V", false);
                else if (bt == BaseType.I64) mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, pfx + "I64", "(J)V", false);
                else if (bt == BaseType.F32) mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, pfx + "F32", "(F)V", false);
                else if (bt == BaseType.F64) mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, pfx + "F64", "(D)V", false);
                else mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, pfx + "I32", "(I)V", false);
            }
            return;
        }
        if ("morton2d".equals(n)) {
            emitExpr(ctx, a.get(0)); emitExpr(ctx, a.get(1));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "morton2d", "(II)I", false);
            return;
        }
        if ("morton3d".equals(n)) {
            emitExpr(ctx, a.get(0)); emitExpr(ctx, a.get(1)); emitExpr(ctx, a.get(2));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "morton3d", "(III)I", false);
            return;
        }
        if ("wyhash64".equals(n)) {
            emitExpr(ctx, a.get(0)); emitExpr(ctx, a.get(1));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "wyhash64", "(JJ)J", false);
            return;
        }
        if ("swar_flood64".equals(n)) {
            emitExpr(ctx, a.get(0)); emitExpr(ctx, a.get(1));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "swarFlood64", "(JJ)J", false);
            return;
        }
        if ("ao_vertex".equals(n)) {
            emitExpr(ctx, a.get(0)); emitExpr(ctx, a.get(1)); emitExpr(ctx, a.get(2));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "aoVertex", "(III)F", false);
            return;
        }
        if ("normal_shade".equals(n)) {
            for (int i = 0; i < 5; i++) emitExpr(ctx, a.get(i));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "normalShade", "(FFFFF)F", false);
            return;
        }
        if ("ptr_add".equals(n)) {
            emitExpr(ctx, a.get(0));
            emitAsLong(ctx, a.get(1));
            mv.visitInsn(Opcodes.LADD);
            return;
        }
        if ("arena_mark".equals(n)) {
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "arenaMark", "()J", false);
            return;
        }
        if ("arena_alloc".equals(n)) {
            emitAsLong(ctx, a.get(0));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "arenaAlloc", "(J)J", false);
            return;
        }
        if ("arena_reset".equals(n)) {
            emitExpr(ctx, a.get(0));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "arenaReset", "(J)V", false);
            return;
        }
        if ("offheap_alloc".equals(n)) {
            emitAsLong(ctx, a.get(0));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "offheapAlloc", "(J)J", false);
            return;
        }
        if ("offheap_free".equals(n)) {
            emitExpr(ctx, a.get(0));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "offheapFree", "(J)V", false);
            return;
        }
        if ("offheap_zero".equals(n)) {
            emitExpr(ctx, a.get(0));
            emitAsLong(ctx, a.get(1));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "offheapZero", "(JJ)V", false);
            return;
        }
        if ("offheap_copy".equals(n)) {
            emitExpr(ctx, a.get(0));
            emitExpr(ctx, a.get(1));
            emitAsLong(ctx, a.get(2));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "offheapCopy", "(JJJ)V", false);
            return;
        }
        if (n.startsWith("raw_load_")) {
            emitExpr(ctx, a.get(0));
            emitAsLong(ctx, a.get(1));
            String suf = n.substring("raw_load_".length()).toUpperCase();
            String retDesc = ("I8".equals(suf) || "I16".equals(suf) || "I32".equals(suf)) ? "I"
                    : ("I64".equals(suf) ? "J" : ("F32".equals(suf) ? "F" : "D"));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "rawLoad" + suf, "(JJ)" + retDesc, false);
            return;
        }
        if (n.startsWith("raw_store_")) {
            emitExpr(ctx, a.get(0));
            emitAsLong(ctx, a.get(1));
            emitExpr(ctx, a.get(2));
            String suf = n.substring("raw_store_".length()).toUpperCase();
            String valDesc = ("I8".equals(suf) || "I16".equals(suf) || "I32".equals(suf)) ? "I"
                    : ("I64".equals(suf) ? "J" : ("F32".equals(suf) ? "F" : "D"));
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "rawStore" + suf, "(JJ" + valDesc + ")V", false);
            return;
        }
        if (n.startsWith("fast_load_")) {
            emitExpr(ctx, a.get(0));
            emitExpr(ctx, a.get(1));
            emitFastArrayLoad(mv, a.get(0).resolvedType.base);
            return;
        }
        if (n.startsWith("fast_store_")) {
            emitExpr(ctx, a.get(0));
            emitExpr(ctx, a.get(1));
            emitExpr(ctx, a.get(2));
            emitFastArrayStore(mv, a.get(0).resolvedType.base);
            return;
        }

        FnDecl target = fnMap.get(n);
        for (Expr arg : a) {
            emitExpr(ctx, arg);
        }
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, internalName, target.name, target.jvmDescriptor(), false);
    }

    private void emitAsLong(FnEmitCtx ctx, Expr e) {
        emitExpr(ctx, e);
        if (e.resolvedType.base != BaseType.I64 && e.resolvedType.base != BaseType.PTR) {
            ctx.mv.visitInsn(Opcodes.I2L);
        }
    }

    private static void emitFastArrayLoad(MethodVisitor mv, BaseType elem) {
        switch (elem) {
            case I32: mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "fastLoadI32", "([II)I", false); break;
            case I64: mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "fastLoadI64", "([JI)J", false); break;
            case F32: mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "fastLoadF32", "([FI)F", false); break;
            case F64: mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "fastLoadF64", "([DI)D", false); break;
            default: emitArrayLoad(mv, elem); break;
        }
    }

    private static void emitFastArrayStore(MethodVisitor mv, BaseType elem) {
        switch (elem) {
            case I32: mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "fastStoreI32", "([III)V", false); break;
            case I64: mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "fastStoreI64", "([JIJ)V", false); break;
            case F32: mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "fastStoreF32", "([FIF)V", false); break;
            case F64: mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "fastStoreF64", "([DID)V", false); break;
            default: emitArrayStore(mv, elem); break;
        }
    }

    private static void emitCompoundOp(MethodVisitor mv, String op, BaseType bt) {
        String bin = op.substring(0, op.length() - 1);
        emitArithOp(mv, bin, bt);
    }

    private static void emitArithOp(MethodVisitor mv, String op, BaseType bt) {
        if ("+".equals(op)) {
            mv.visitInsn(bt == BaseType.I64 ? Opcodes.LADD : bt == BaseType.F32 ? Opcodes.FADD : bt == BaseType.F64 ? Opcodes.DADD : Opcodes.IADD);
        } else if ("-".equals(op)) {
            mv.visitInsn(bt == BaseType.I64 ? Opcodes.LSUB : bt == BaseType.F32 ? Opcodes.FSUB : bt == BaseType.F64 ? Opcodes.DSUB : Opcodes.ISUB);
        } else if ("*".equals(op)) {
            mv.visitInsn(bt == BaseType.I64 ? Opcodes.LMUL : bt == BaseType.F32 ? Opcodes.FMUL : bt == BaseType.F64 ? Opcodes.DMUL : Opcodes.IMUL);
        } else if ("/".equals(op)) {
            mv.visitInsn(bt == BaseType.I64 ? Opcodes.LDIV : bt == BaseType.F32 ? Opcodes.FDIV : bt == BaseType.F64 ? Opcodes.DDIV : Opcodes.IDIV);
        } else if ("%".equals(op)) {
            mv.visitInsn(bt == BaseType.I64 ? Opcodes.LREM : bt == BaseType.F32 ? Opcodes.FREM : bt == BaseType.F64 ? Opcodes.DREM : Opcodes.IREM);
        } else if ("&".equals(op)) {
            mv.visitInsn(bt == BaseType.I64 ? Opcodes.LAND : Opcodes.IAND);
        } else if ("|".equals(op)) {
            mv.visitInsn(bt == BaseType.I64 ? Opcodes.LOR : Opcodes.IOR);
        } else if ("^".equals(op)) {
            mv.visitInsn(bt == BaseType.I64 ? Opcodes.LXOR : Opcodes.IXOR);
        } else if ("<<".equals(op)) {
            mv.visitInsn(bt == BaseType.I64 ? Opcodes.LSHL : Opcodes.ISHL);
        } else if (">>".equals(op)) {
            mv.visitInsn(bt == BaseType.I64 ? Opcodes.LSHR : Opcodes.ISHR);
        } else if (">>>".equals(op)) {
            mv.visitInsn(bt == BaseType.I64 ? Opcodes.LUSHR : Opcodes.IUSHR);
        }
    }

    private static void emitCompare(MethodVisitor mv, String op, BaseType bt) {
        if (bt == BaseType.STR) {
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME_INTERNAL, "strEquals",
                    "(Ljava/lang/String;Ljava/lang/String;)Z", false);
            if ("!=".equals(op)) {
                mv.visitInsn(Opcodes.ICONST_1);
                mv.visitInsn(Opcodes.IXOR);
            }
            return;
        }
        Label trueLbl = new Label();
        Label endLbl = new Label();
        if (bt.isInt32Jvm() || bt == BaseType.BOOL) {
            int jmp = "==".equals(op) ? Opcodes.IF_ICMPEQ
                    : "!=".equals(op) ? Opcodes.IF_ICMPNE
                    : "<".equals(op) ? Opcodes.IF_ICMPLT
                    : "<=".equals(op) ? Opcodes.IF_ICMPLE
                    : ">".equals(op) ? Opcodes.IF_ICMPGT : Opcodes.IF_ICMPGE;
            mv.visitJumpInsn(jmp, trueLbl);
        } else {
            if (bt == BaseType.I64 || bt == BaseType.PTR) {
                mv.visitInsn(Opcodes.LCMP);
            } else if (bt == BaseType.F32) {
                mv.visitInsn(("<".equals(op) || "<=".equals(op)) ? Opcodes.FCMPG : Opcodes.FCMPL);
            } else {
                mv.visitInsn(("<".equals(op) || "<=".equals(op)) ? Opcodes.DCMPG : Opcodes.DCMPL);
            }
            int jmp = "==".equals(op) ? Opcodes.IFEQ
                    : "!=".equals(op) ? Opcodes.IFNE
                    : "<".equals(op) ? Opcodes.IFLT
                    : "<=".equals(op) ? Opcodes.IFLE
                    : ">".equals(op) ? Opcodes.IFGT : Opcodes.IFGE;
            mv.visitJumpInsn(jmp, trueLbl);
        }
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitJumpInsn(Opcodes.GOTO, endLbl);
        mv.visitLabel(trueLbl);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitLabel(endLbl);
    }

    private static void emitCast(MethodVisitor mv, BaseType from, BaseType to) {
        if (from == to) return;
        if ((from == BaseType.I64 && to == BaseType.PTR) || (from == BaseType.PTR && to == BaseType.I64)) return;
        if ((from == BaseType.ENUM && to == BaseType.I32) || (from == BaseType.COLOR && to == BaseType.I32) || (from == BaseType.I32 && to == BaseType.COLOR)) return;
        if (from.isInt32Jvm()) {
            if (to == BaseType.I8) mv.visitInsn(Opcodes.I2B);
            else if (to == BaseType.I16) mv.visitInsn(Opcodes.I2S);
            else if (to == BaseType.I64 || to == BaseType.PTR) mv.visitInsn(Opcodes.I2L);
            else if (to == BaseType.F32) mv.visitInsn(Opcodes.I2F);
            else if (to == BaseType.F64) mv.visitInsn(Opcodes.I2D);
        } else if (from == BaseType.I64 || from == BaseType.PTR) {
            if (to == BaseType.I8) { mv.visitInsn(Opcodes.L2I); mv.visitInsn(Opcodes.I2B); }
            else if (to == BaseType.I16) { mv.visitInsn(Opcodes.L2I); mv.visitInsn(Opcodes.I2S); }
            else if (to == BaseType.I32) mv.visitInsn(Opcodes.L2I);
            else if (to == BaseType.F32) mv.visitInsn(Opcodes.L2F);
            else if (to == BaseType.F64) mv.visitInsn(Opcodes.L2D);
        } else if (from == BaseType.F32) {
            if (to == BaseType.I8) { mv.visitInsn(Opcodes.F2I); mv.visitInsn(Opcodes.I2B); }
            else if (to == BaseType.I16) { mv.visitInsn(Opcodes.F2I); mv.visitInsn(Opcodes.I2S); }
            else if (to == BaseType.I32) mv.visitInsn(Opcodes.F2I);
            else if (to == BaseType.I64) mv.visitInsn(Opcodes.F2L);
            else if (to == BaseType.F64) mv.visitInsn(Opcodes.F2D);
        } else if (from == BaseType.F64) {
            if (to == BaseType.I8) { mv.visitInsn(Opcodes.D2I); mv.visitInsn(Opcodes.I2B); }
            else if (to == BaseType.I16) { mv.visitInsn(Opcodes.D2I); mv.visitInsn(Opcodes.I2S); }
            else if (to == BaseType.I32) mv.visitInsn(Opcodes.D2I);
            else if (to == BaseType.I64) mv.visitInsn(Opcodes.D2L);
            else if (to == BaseType.F32) mv.visitInsn(Opcodes.D2F);
        }
    }

    private static void emitLoad(MethodVisitor mv, int slot, LyntraType t) {
        if (t.isArray || t.base == BaseType.STR) { mv.visitVarInsn(Opcodes.ALOAD, slot); return; }
        switch (t.base) {
            case I8:
            case I16:
            case I32:
            case ENUM:
            case COLOR:
            case BOOL: mv.visitVarInsn(Opcodes.ILOAD, slot); break;
            case I64:
            case PTR: mv.visitVarInsn(Opcodes.LLOAD, slot); break;
            case F32: mv.visitVarInsn(Opcodes.FLOAD, slot); break;
            case F64: mv.visitVarInsn(Opcodes.DLOAD, slot); break;
            default: break;
        }
    }

    private static void emitStore(MethodVisitor mv, int slot, LyntraType t) {
        if (t.isArray || t.base == BaseType.STR) { mv.visitVarInsn(Opcodes.ASTORE, slot); return; }
        switch (t.base) {
            case I8:
            case I16:
            case I32:
            case ENUM:
            case COLOR:
            case BOOL: mv.visitVarInsn(Opcodes.ISTORE, slot); break;
            case I64:
            case PTR: mv.visitVarInsn(Opcodes.LSTORE, slot); break;
            case F32: mv.visitVarInsn(Opcodes.FSTORE, slot); break;
            case F64: mv.visitVarInsn(Opcodes.DSTORE, slot); break;
            default: break;
        }
    }

    private static void emitArrayLoad(MethodVisitor mv, BaseType elem) {
        switch (elem) {
            case I8: mv.visitInsn(Opcodes.BALOAD); break;
            case I16: mv.visitInsn(Opcodes.SALOAD); break;
            case I32:
            case ENUM:
            case COLOR: mv.visitInsn(Opcodes.IALOAD); break;
            case I64:
            case PTR: mv.visitInsn(Opcodes.LALOAD); break;
            case F32: mv.visitInsn(Opcodes.FALOAD); break;
            case F64: mv.visitInsn(Opcodes.DALOAD); break;
            case BOOL: mv.visitInsn(Opcodes.BALOAD); break;
            default: break;
        }
    }

    private static void emitArrayStore(MethodVisitor mv, BaseType elem) {
        switch (elem) {
            case I8: mv.visitInsn(Opcodes.BASTORE); break;
            case I16: mv.visitInsn(Opcodes.SASTORE); break;
            case I32:
            case ENUM:
            case COLOR: mv.visitInsn(Opcodes.IASTORE); break;
            case I64:
            case PTR: mv.visitInsn(Opcodes.LASTORE); break;
            case F32: mv.visitInsn(Opcodes.FASTORE); break;
            case F64: mv.visitInsn(Opcodes.DASTORE); break;
            case BOOL: mv.visitInsn(Opcodes.BASTORE); break;
            default: break;
        }
    }

    private static void emitReturnInsn(MethodVisitor mv, LyntraType t) {
        if (t.isArray || t.base == BaseType.STR) { mv.visitInsn(Opcodes.ARETURN); return; }
        switch (t.base) {
            case I8:
            case I16:
            case I32:
            case ENUM:
            case COLOR:
            case BOOL: mv.visitInsn(Opcodes.IRETURN); break;
            case I64:
            case PTR: mv.visitInsn(Opcodes.LRETURN); break;
            case F32: mv.visitInsn(Opcodes.FRETURN); break;
            case F64: mv.visitInsn(Opcodes.DRETURN); break;
            default: mv.visitInsn(Opcodes.RETURN); break;
        }
    }

    private static void emitDefaultReturn(MethodVisitor mv, LyntraType t) {
        if (t.isArray || t.base == BaseType.STR) { mv.visitInsn(Opcodes.ACONST_NULL); mv.visitInsn(Opcodes.ARETURN); return; }
        switch (t.base) {
            case I8:
            case I16:
            case I32:
            case ENUM:
            case COLOR:
            case BOOL: mv.visitInsn(Opcodes.ICONST_0); mv.visitInsn(Opcodes.IRETURN); break;
            case I64:
            case PTR: mv.visitInsn(Opcodes.LCONST_0); mv.visitInsn(Opcodes.LRETURN); break;
            case F32: mv.visitInsn(Opcodes.FCONST_0); mv.visitInsn(Opcodes.FRETURN); break;
            case F64: mv.visitInsn(Opcodes.DCONST_0); mv.visitInsn(Opcodes.DRETURN); break;
            default: mv.visitInsn(Opcodes.RETURN); break;
        }
    }

    private static void emitIntConst(MethodVisitor mv, int v) {
        if (v >= -1 && v <= 5) mv.visitInsn(Opcodes.ICONST_0 + v);
        else if (v >= Byte.MIN_VALUE && v <= Byte.MAX_VALUE) mv.visitIntInsn(Opcodes.BIPUSH, v);
        else if (v >= Short.MIN_VALUE && v <= Short.MAX_VALUE) mv.visitIntInsn(Opcodes.SIPUSH, v);
        else mv.visitLdcInsn(Integer.valueOf(v));
    }

    private static void emitLongConst(MethodVisitor mv, long v) {
        if (v == 0L) mv.visitInsn(Opcodes.LCONST_0);
        else if (v == 1L) mv.visitInsn(Opcodes.LCONST_1);
        else mv.visitLdcInsn(Long.valueOf(v));
    }

    private static void emitFloatConst(MethodVisitor mv, float v) {
        if (v == 0.0f) mv.visitInsn(Opcodes.FCONST_0);
        else if (v == 1.0f) mv.visitInsn(Opcodes.FCONST_1);
        else if (v == 2.0f) mv.visitInsn(Opcodes.FCONST_2);
        else mv.visitLdcInsn(Float.valueOf(v));
    }

    private static void emitDoubleConst(MethodVisitor mv, double v) {
        if (v == 0.0d) mv.visitInsn(Opcodes.DCONST_0);
        else if (v == 1.0d) mv.visitInsn(Opcodes.DCONST_1);
        else mv.visitLdcInsn(Double.valueOf(v));
    }
}
