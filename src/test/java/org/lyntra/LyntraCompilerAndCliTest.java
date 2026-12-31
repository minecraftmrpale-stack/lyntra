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

    @Test
    public void testLyntra11NaturalSpokenEnglishSyntaxAndBugfixesDualBackend() throws Exception {
        String naturalSrc = ""
                + "module org.lyntra.test.NaturalEnglish11\n"
                + "public constant TITLE be 'Lyntra 1.1 Natural'\n"
                + "public constant RATIO: float be 1.5f\n"
                + "constant BLENDED_CONST be mix_colors(#DC2626, #78A7FF, 0.5f)\n"
                + "\n"
                + "public record Stats { score: int, mult: float }\n"
                + "public choice Rank { Rookie, Veteran, Legend be 9 }\n"
                + "\n"
                + "public define rank_bonus(r: Rank) gives int {\n"
                + "    check r {\n"
                + "        when Rank.Legend then give back 50\n"
                + "        when Rank.Rookie or Rank.Veteran then give back 20\n"
                + "        otherwise then give back 0\n"
                + "    }\n"
                + "}\n"
                + "\n"
                + "@hot_c2 @native @simd @bounds_unchecked\n"
                + "public define boost_array(gain: float, src: readonly float[], dst: writable float[], n: int) gives nothing {\n"
                + "    repeat i from 0 below n {\n"
                + "        set dst[i] to multiply_add(gain, src[i], dst[i])\n"
                + "    }\n"
                + "}\n"
                + "\n"
                + "public define evaluate_player(tag: text) gives int {\n"
                + "    var st be Stats { score: 10, mult: RATIO }\n"
                + "    increase st.score by rank_bonus(Rank.Legend)\n"
                + "    decrease st.score by 4\n"
                + "    multiply st.score by 2\n"
                + "    divide st.score by 2\n"
                + "    modulo st.score by 100\n"
                + "\n"
                + "    unless tag is 'skip' {\n"
                + "        when tag is 'Lyntra 1.1 Natural' and st.score is at least 50 and st.score is not 0 {\n"
                + "            repeat 3 times {\n"
                + "                increase st.score by 1\n"
                + "            }\n"
                + "        } otherwise {\n"
                + "            set st.score to -1\n"
                + "        }\n"
                + "    }\n"
                + "\n"
                + "    var c be 0\n"
                + "    until c is at least 6 {\n"
                + "        increase c by 2\n"
                + "    }\n"
                + "    repeat k from 1 to 4 by 1 {\n"
                + "        increase c by k\n"
                + "    }\n"
                + "    let morton be morton_2d(3, 3)\n"
                + "    let h64 be hash_64(123L, 456L)\n"
                + "    when h64 is not 0L and BLENDED_CONST is not #000000 {\n"
                + "        increase c by morton\n"
                + "    }\n"
                + "    give back (st.score + c) into keep_between(0, 500)\n"
                + "}\n"
                + "\n"
                + "public define main() gives nothing {\n"
                + "    say('Title=', TITLE, ' | Result=', evaluate_player(new_tag()))\n"
                + "}\n"
                + "define new_tag() gives text => 'Lyntra 1.1 Natural'\n";

        Map<String, byte[]> classes = LyntraCompiler.compileSource("natural11.lyn", naturalSrc);
        LyntraCompiler.InMemoryClassLoader cl = new LyntraCompiler.InMemoryClassLoader(getClass().getClassLoader(), classes);
        Class<?> cls = cl.loadClass("org.lyntra.test.NaturalEnglish11");

        // Verify f32 ConstantValue & String ConstantValue & <clinit> dynamic constant!
        assertEquals("Lyntra 1.1 Natural", cls.getField("TITLE").get(null));
        assertEquals(1.5f, cls.getField("RATIO").getFloat(null), 1e-6f);
        assertNotEquals(0, cls.getField("BLENDED_CONST").getInt(null));

        // Verify non-interned runtime String value equality (`new String(...)` != literal ref, but `is` must return true!)
        Method eval = cls.getMethod("evaluate_player", String.class);
        int score = ((Integer) eval.invoke(null, new String("Lyntra 1.1 Natural"))).intValue();
        // st.score: ((10 + 50 - 4) * 2 / 2) % 100 = 56; + 3 = 59; c: 6 + (1+2+3+4)=16 + morton2d(3,3)=15 -> 31; 59 + 31 = 90!
        assertEquals(90, score);

        // Verify Spoken-English @hot_c2 @native SIMD array kernel
        float[] srcArr = new float[]{1.0f, 2.0f, 3.0f, 4.0f};
        float[] dstArr = new float[]{10.0f, 20.0f, 30.0f, 40.0f};
        cls.getMethod("boost_array", float.class, float[].class, float[].class, int.class)
                .invoke(null, 2.0f, srcArr, dstArr, 4);
        assertArrayEquals(new float[]{12.0f, 24.0f, 36.0f, 48.0f}, dstArr, 1e-5f);

        // Verify variadic `say(...)` output
        PrintStream oldOut = System.out;
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(baos, true, "UTF-8"));
            cls.getMethod("main").invoke(null);
        } finally {
            System.setOut(oldOut);
        }
        String printed = baos.toString("UTF-8").replace("\r\n", "\n");
        assertTrue(printed.contains("Title=Lyntra 1.1 Natural | Result=90\n"), printed);

        // Verify BOTH JNI C23 and Standalone C23 emit clean UB-free C23 with lyntra_str_eq and restrict!
        String jniC = LyntraCompiler.compileSourceToNativeC23("natural11.lyn", naturalSrc);
        assertTrue(jniC.contains("const float *restrict src, int32_t _len_src, float *restrict dst"));
        assertTrue(jniC.contains("Java_org_lyntra_test_NaturalEnglish11_boost_1arrayNative"));
        String standaloneC = LyntraCompiler.compileSourceToStandaloneC23("natural11.lyn", naturalSrc);
        assertTrue(standaloneC.contains("lyntra_str_eq("));

        // Verify Rust Borrow Checker still catches readonly mutation (E0502) & transfer move (E0382) in Natural English!
        LyntraCompileException e502 = assertThrows(LyntraCompileException.class, () -> LyntraCompiler.parseAndCheck(
                "ro_err.lyn",
                "public define bad(items: readonly int[]) gives nothing {\n    set items[0] to 5\n}\n"));
        assertEquals("E0502", e502.errorCode);

        LyntraCompileException e382 = assertThrows(LyntraCompileException.class, () -> LyntraCompiler.parseAndCheck(
                "tr_err.lyn",
                "public define bad(owned items: int[]) gives int {\n    let moved_items be transfer items\n    give back items[0] + moved_items[0]\n}\n"));
        assertEquals("E0382", e382.errorCode);

        // Verify Formatter bugfix on `# deadbeef_comment {` (8 hex digits followed by `_` is a comment, NOT a color!)
        String fmtComment = "public define main() gives nothing {\n# deadbeef_comment {\nsay('ok')\n}\n";
        String formatted = LyntraFormatter.format(fmtComment);
        assertTrue(formatted.endsWith("    say('ok')\n}\n"), formatted);
    }
}
