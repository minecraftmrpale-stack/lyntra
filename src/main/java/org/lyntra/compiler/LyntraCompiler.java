package org.lyntra.compiler;

import org.lyntra.compiler.LyntraAst.ModuleNode;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Lyntra 1.0 Dual-Backend Compiler Driver.
 *
 * Pipeline:
 *   Source (.lyn / .lyntra)
 *     -> LyntraLexer (Java + Python + Rust + Go tokens + #RRGGBB / §0-§f colors + strings)
 *     -> LyntraParser (1-line =>, pipelines |>, structs, enums, unsafe, @native/@simd/@unroll/@bounds_unchecked)
 *     -> LyntraSemanticAndBorrowChecker (E0133 unsafe, E0382 move, E0384 mut, E0502 borrow/alias, E0308 type)
 *     -> Backend 1: LyntraJvmBytecodeEmitter (Verified Java 8+ V1_8 .class bytecode, zero-alloc scalarized structs)
 *     -> Backend 2: LyntraNativeCEmitter (ISO C23 Multi-ISA SIMD JNI libraries OR standalone native executables!)
 */
public final class LyntraCompiler {
    public static final String VERSION = "1.0.0";

    private LyntraCompiler() {
    }

    public static ModuleNode parseAndCheck(String fileName, String source) {
        List<LyntraLexer.Token> tokens = new LyntraLexer(fileName, source).tokenize();
        ModuleNode mod = new LyntraParser(fileName, tokens).parseModule();
        new LyntraSemanticAndBorrowChecker(fileName).checkModule(mod);
        return mod;
    }

    public static Map<String, byte[]> compileSource(String fileName, String source) {
        ModuleNode mod = parseAndCheck(fileName, source);
        return new LyntraJvmBytecodeEmitter(mod).emitAllClasses();
    }

    public static String compileSourceToNativeC23(String fileName, String source) {
        ModuleNode mod = parseAndCheck(fileName, source);
        List<ModuleNode> one = new ArrayList<ModuleNode>(1);
        one.add(mod);
        return LyntraNativeCEmitter.emitUnifiedC23File(one);
    }

    public static String compileSourceToStandaloneC23(String fileName, String source) {
        ModuleNode mod = parseAndCheck(fileName, source);
        return LyntraNativeCEmitter.emitStandaloneC23Executable(mod);
    }

    public static ModuleNode compileFile(Path inputFile, Path outputDir, int[] emittedCountOut) throws IOException {
        String source = new String(Files.readAllBytes(inputFile), StandardCharsets.UTF_8);
        ModuleNode mod = parseAndCheck(inputFile.getFileName().toString(), source);
        Map<String, byte[]> classes = new LyntraJvmBytecodeEmitter(mod).emitAllClasses();
        for (Map.Entry<String, byte[]> e : classes.entrySet()) {
            Path outFile = outputDir.resolve(e.getKey() + ".class");
            Files.createDirectories(outFile.getParent());
            Files.write(outFile, e.getValue());
        }
        if (emittedCountOut != null && emittedCountOut.length > 0) {
            emittedCountOut[0] = classes.size();
        }
        return mod;
    }

    /** Compiles a Lyntra source module into memory and executes its `main()` function immediately! */
    public static void runSourceInMemory(String fileName, String source) throws Exception {
        ModuleNode mod = parseAndCheck(fileName, source);
        Map<String, byte[]> classes = new LyntraJvmBytecodeEmitter(mod).emitAllClasses();
        InMemoryClassLoader loader = new InMemoryClassLoader(LyntraCompiler.class.getClassLoader(), classes);
        Class<?> mainClass = loader.loadClass(mod.moduleName);
        try {
            Method m = mainClass.getMethod("main", String[].class);
            m.invoke(null, (Object) new String[0]);
        } catch (NoSuchMethodException e) {
            Method m0 = mainClass.getMethod("main");
            m0.invoke(null);
        }
    }

    public static final class InMemoryClassLoader extends ClassLoader {
        private final Map<String, byte[]> bytecode;

        public InMemoryClassLoader(ClassLoader parent, Map<String, byte[]> bytecode) {
            super(parent);
            this.bytecode = bytecode;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            String internal = name.replace('.', '/');
            byte[] bytes = bytecode.get(internal);
            if (bytes != null) {
                return defineClass(name, bytes, 0, bytes.length);
            }
            return super.findClass(name);
        }
    }
}
