package org.lyntra;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lyntra.compiler.LyntraCli;
import org.lyntra.compiler.LyntraCompileException;
import org.lyntra.compiler.LyntraCompiler;
import org.lyntra.compiler.LyntraFormatter;
import org.lyntra.compiler.LyntraLspServer;
import org.lyntra.compiler.LyntraSyntaxHighlighter;
import org.lyntra.runtime.LyntraRuntime;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class LyntraCompilerAndCliTest {

    @Test
    public void testHelloWorldPipelinesColorsAndPrintExecution() throws Exception {
        String src = ""
                + "# Lyntra 1.0 script without explicit module header!\n"
                + "const CRIMSON: color = #DC2626\n"
                + "const GOLD: color = \u00A76\n"
                + "pub fn add_ten(x: i32) -> i32 => x + 10\n"
                + "pub fn main() -> void {\n"
                + "    println(\"Hello, Lyntra 1.0!\")\n"
                + "    println(CRIMSON)\n"
                + "    println(GOLD)\n"
                + "    let v := 32 |> add_ten\n"
                + "    println(v)\n"
                + "}\n";

        PrintStream oldOut = System.out;
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(baos, true, "UTF-8"));
            LyntraCompiler.runSourceInMemory("hello_demo.lyn", src);
        } finally {
            System.setOut(oldOut);
        }
        String output = baos.toString("UTF-8").replace("\r\n", "\n");
        assertTrue(output.contains("Hello, Lyntra 1.0!\n"), output);
        assertTrue(output.contains("#DC2626\n"), output);
        assertTrue(output.contains("#FFAA00\n"), output);
        assertTrue(output.contains("42\n"), output);
    }

    @Test
    public void testRustBorrowOwnershipAndUnsafeCompileErrors() {
        // E0382: Use after move
        String moveErr = "pub fn f(own a: i32[]) -> i32 {\n"
                + "    let b := move a\n"
                + "    return a[0] + b[0]\n"
                + "}\n";
        LyntraCompileException eMove = assertThrows(LyntraCompileException.class,
                () -> LyntraCompiler.parseAndCheck("e382.lyn", moveErr));
        assertEquals("E0382", eMove.errorCode);

        // E0384: Mutating immutable binding
        String immErr = "pub fn f() -> i32 {\n"
                + "    let x: i32 = 5\n"
                + "    x = 6\n"
                + "    return x\n"
                + "}\n";
        LyntraCompileException eImm = assertThrows(LyntraCompileException.class,
                () -> LyntraCompiler.parseAndCheck("e384.lyn", immErr));
        assertEquals("E0384", eImm.errorCode);

        // E0502: Mutating shared borrow &i32[]
        String borrowErr = "pub fn f(a: &i32[]) -> void {\n"
                + "    a[0] = 9\n"
                + "}\n";
        LyntraCompileException eBorrow = assertThrows(LyntraCompileException.class,
                () -> LyntraCompiler.parseAndCheck("e502.lyn", borrowErr));
        assertEquals("E0502", eBorrow.errorCode);

        // E0133: Raw pointer access outside unsafe
        String unsafeErr = "pub fn f(p: ptr) -> i32 {\n"
                + "    return raw_load_i32(p, 0L)\n"
                + "}\n";
        LyntraCompileException eUnsafe = assertThrows(LyntraCompileException.class,
                () -> LyntraCompiler.parseAndCheck("e133.lyn", unsafeErr));
        assertEquals("E0133", eUnsafe.errorCode);

        // E0308: Strong type isolation on `color` (rejects color + color)
        String colorErr = "pub fn f() -> color => #FF0000 + #00FF00\n";
        LyntraCompileException eColor = assertThrows(LyntraCompileException.class,
                () -> LyntraCompiler.parseAndCheck("e308.lyn", colorErr));
        assertEquals("E0308", eColor.errorCode);
    }

    @Test
    public void testZeroAllocStructOffHeapArenaAndDefer() throws Exception {
        String src = ""
                + "module org.lyntra.test.ArenaDemo\n"
                + "struct Vec2 { x: f32, y: f32 }\n"
                + "pub fn arena_dot(ax: f32, ay: f32, bx: f32, by: f32) -> f32 {\n"
                + "    let a: Vec2 = Vec2 { x: ax, y: ay }\n"
                + "    let b: Vec2 = Vec2 { x: bx, y: by }\n"
                + "    unsafe {\n"
                + "        let mark := arena_mark()\n"
                + "        defer { arena_reset(mark) }\n"
                + "        let p: ptr = arena_alloc(sizeof(Vec2))\n"
                + "        raw_store_f32(p, offsetof(Vec2, x), a.x * b.x)\n"
                + "        raw_store_f32(p, offsetof(Vec2, y), a.y * b.y)\n"
                + "        return raw_load_f32(p, offsetof(Vec2, x)) + raw_load_f32(p, offsetof(Vec2, y))\n"
                + "    }\n"
                + "}\n";
        long markBefore = LyntraRuntime.arenaMark();
        Map<String, byte[]> classes = LyntraCompiler.compileSource("arena.lyn", src);
        LyntraCompiler.InMemoryClassLoader cl = new LyntraCompiler.InMemoryClassLoader(getClass().getClassLoader(), classes);
        Class<?> cls = cl.loadClass("org.lyntra.test.ArenaDemo");
        Method m = cls.getMethod("arena_dot", float.class, float.class, float.class, float.class);
        float res = (Float) m.invoke(null, 3.0f, 4.0f, 2.0f, 5.0f);
        assertEquals(26.0f, res, 1e-5f);
        assertEquals(markBefore, LyntraRuntime.arenaMark(), "LIFO defer must reset scratch arena!");
    }

    @Test
    public void testNativeC23SimdAndStandaloneExecutableEmission() {
        String src = ""
                + "module org.lyntra.test.NativeDemo\n"
                + "@native @simd @bounds_unchecked\n"
                + "pub fn saxpy(a: f32, x: &f32[], y: &mut f32[], n: i32) -> void {\n"
                + "    for i in range(0, n) {\n"
                + "        y[i] = fma(a, x[i], y[i])\n"
                + "    }\n"
                + "}\n"
                + "pub fn main() -> i32 {\n"
                + "    let sky: color = color_mix(#78A7FF, #141B38, 0.5f)\n"
                + "    println(sky)\n"
                + "    return 0\n"
                + "}\n";
        String jniC = LyntraCompiler.compileSourceToNativeC23("native_demo.lyn", src);
        assertTrue(jniC.contains("Java_org_lyntra_test_NativeDemo_saxpyNative"));
        assertTrue(jniC.contains("restrict"));
        assertTrue(jniC.contains("fmaf("));

        String standaloneC = LyntraCompiler.compileSourceToStandaloneC23("native_demo.lyn", src);
        assertTrue(standaloneC.contains("int main(void)"));
        assertTrue(standaloneC.contains("lyntra_print_color("));
    }

    @Test
    public void testFormatterHighlighterLspAndCliCommands(@TempDir Path tmp) throws Exception {
        String messy = "pub fn main() -> void {\nlet c: color = #DC2626\nprintln(\"Hi\")\n}\n";
        String fmt = LyntraFormatter.format(messy);
        assertTrue(fmt.contains("    let c: color = #DC2626\n"));

        String ansi = LyntraSyntaxHighlighter.highlightAnsi("demo.lyn", messy);
        assertTrue(ansi.contains("\u001B[38;2;220;38;38m#DC2626"));

        // LSP diagnostics (clean vs borrow error)
        String okDiag = LyntraLspServer.buildDiagnosticsNotification("file:///ok.lyn", messy);
        assertTrue(okDiag.contains("\"diagnostics\":[]"));
        String errDiag = LyntraLspServer.buildDiagnosticsNotification("file:///bad.lyn", "pub fn f() -> color => #FF0000 + #00FF00\n");
        assertTrue(errDiag.contains("\"code\":\"E0308\""));
        assertNotNull(LyntraLspServer.hoverAt("let c: color = #DC2626", 0, 8));

        // CLI `new`, `check`, `run`, `build --jvm`, `build --c`
        Path proj = tmp.resolve("my_app");
        assertEquals(0, LyntraCli.execute(new String[]{"new", proj.toString()}));
        Path mainFile = proj.resolve("src/main.lyn");
        assertTrue(Files.exists(mainFile));
        assertEquals(0, LyntraCli.execute(new String[]{"check", mainFile.toString()}));
        assertEquals(0, LyntraCli.execute(new String[]{"run", mainFile.toString()}));
        Path outCls = tmp.resolve("classes");
        assertEquals(0, LyntraCli.execute(new String[]{"build", mainFile.toString(), "--jvm", "-o", outCls.toString()}));
        assertTrue(Files.exists(outCls.resolve("Main.class")));
        Path outC = tmp.resolve("main.c");
        assertEquals(0, LyntraCli.execute(new String[]{"build", mainFile.toString(), "--c", "-o", outC.toString()}));
        assertTrue(Files.exists(outC));
        assertTrue(new String(Files.readAllBytes(outC), StandardCharsets.UTF_8).contains("int main(void)"));
    }
}
