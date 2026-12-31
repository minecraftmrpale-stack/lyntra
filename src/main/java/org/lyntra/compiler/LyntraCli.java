package org.lyntra.compiler;

import org.lyntra.compiler.LyntraAst.ModuleNode;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Lyntra 1.0 Cargo-Style Command-Line Interface (`lyntra`).
 *
 * Commands:
 *   lyntra new <name>                       Create a new Lyntra project
 *   lyntra run <file.lyn>                   Compile & execute immediately in memory
 *   lyntra build <file.lyn> [options]       Build JVM .class (--jvm), C23 (--c), or native binary (--native)
 *   lyntra check <file.lyn>                 Type-check & Rust borrow-check without emitting output
 *   lyntra fmt <file.lyn> [--write]         Format Lyntra source code
 *   lyntra highlight <file.lyn>             Print 24-bit TrueColor ANSI highlighted source
 *   lyntra lsp                              Start the Lyntra Language Server Protocol (stdio)
 *   lyntra version                          Show Lyntra version
 */
public final class LyntraCli {
    private LyntraCli() {
    }

    public static void main(String[] args) {
        int code = execute(args);
        if (code != 0) {
            System.exit(code);
        }
    }

    public static int execute(String[] args) {
        try {
            if (args == null || args.length == 0) {
                printHelp();
                return 0;
            }
            String cmd = args[0];
            if ("version".equals(cmd) || "--version".equals(cmd) || "-V".equals(cmd)) {
                System.out.println("lyntra " + LyntraCompiler.VERSION + " (Dual-Backend JVM V1_8 + ISO C23 SIMD)");
                return 0;
            }
            if ("help".equals(cmd) || "--help".equals(cmd) || "-h".equals(cmd)) {
                printHelp();
                return 0;
            }
            if ("lsp".equals(cmd)) {
                LyntraLspServer.runStdio();
                return 0;
            }
            if ("new".equals(cmd)) {
                if (args.length < 2) {
                    System.err.println("Usage: lyntra new <project-name>");
                    return 1;
                }
                return cmdNew(Paths.get(args[1]));
            }
            if ("run".equals(cmd)) {
                if (args.length < 2) {
                    System.err.println("Usage: lyntra run <file.lyn>");
                    return 1;
                }
                Path f = Paths.get(args[1]);
                String src = readUtf8(f);
                LyntraCompiler.runSourceInMemory(f.getFileName().toString(), src);
                return 0;
            }
            if ("check".equals(cmd)) {
                if (args.length < 2) {
                    System.err.println("Usage: lyntra check <file.lyn>");
                    return 1;
                }
                Path f = Paths.get(args[1]);
                ModuleNode mod = LyntraCompiler.parseAndCheck(f.getFileName().toString(), readUtf8(f));
                System.out.println("[lyntra check] OK: " + mod.moduleName + " (" + mod.functions.size() + " fn, "
                        + mod.structs.size() + " struct, " + mod.enums.size() + " enum, 0 borrow/type errors)");
                return 0;
            }
            if ("fmt".equals(cmd)) {
                if (args.length < 2) {
                    System.err.println("Usage: lyntra fmt <file.lyn> [--write]");
                    return 1;
                }
                Path f = Paths.get(args[1]);
                boolean write = args.length >= 3 && ("--write".equals(args[2]) || "-w".equals(args[2]));
                String formatted = LyntraFormatter.format(readUtf8(f));
                if (write) {
                    Files.write(f, formatted.getBytes(StandardCharsets.UTF_8));
                    System.out.println("[lyntra fmt] Formatted " + f);
                } else {
                    System.out.print(formatted);
                }
                return 0;
            }
            if ("highlight".equals(cmd) || "--highlight".equals(cmd)) {
                if (args.length < 2) {
                    System.err.println("Usage: lyntra highlight <file.lyn>");
                    return 1;
                }
                Path f = Paths.get(args[1]);
                System.out.println(LyntraSyntaxHighlighter.highlightAnsi(f.getFileName().toString(), readUtf8(f)));
                return 0;
            }
            if ("build".equals(cmd)) {
                return cmdBuild(args);
            }
            System.err.println("Unknown command '" + cmd + "'. Run `lyntra help` for usage.");
            return 1;
        } catch (LyntraCompileException ex) {
            System.err.println(ex.getMessage());
            return 2;
        } catch (Exception ex) {
            System.err.println("error: " + ex.getMessage());
            return 1;
        }
    }

    private static int cmdNew(Path projectDir) throws IOException {
        Files.createDirectories(projectDir.resolve("src"));
        String projName = projectDir.getFileName().toString();
        String toml = "[package]\nname = \"" + projName + "\"\nversion = \"0.1.0\"\nedition = \"2026\"\nlyntra = \"1.1.0\"\n";
        String mainLyn = "# " + projName + " — Built with Lyntra 1.1 (Natural English & Dual-Backend SIMD)\n"
                + "constant ACCENT be #DC2626\n"
                + "constant SKY    be #78A7FF\n\n"
                + "public define double_and_add(x: int) gives int => x * 2 + 10\n\n"
                + "public define main() gives nothing {\n"
                + "    say(\"Hello from Lyntra 1.1!\")\n"
                + "    let blended be mix_colors(ACCENT, SKY, 0.5f)\n"
                + "    say(\"Blended accent color: \", blended)\n"
                + "    let score be 16 into double_and_add\n"
                + "    when score is at least 40 then say(\"Pipeline score: \", score)\n"
                + "}\n";
        Files.write(projectDir.resolve("lyntra.toml"), toml.getBytes(StandardCharsets.UTF_8));
        Files.write(projectDir.resolve("src/main.lyn"), mainLyn.getBytes(StandardCharsets.UTF_8));
        System.out.println("[lyntra new] Created project '" + projName + "' at " + projectDir.toAbsolutePath());
        System.out.println("Next: lyntra run " + projectDir.resolve("src/main.lyn"));
        return 0;
    }

    private static int cmdBuild(String[] args) throws Exception {
        Path input = null;
        Path outPath = null;
        boolean emitC = false;
        boolean emitNativeExe = false;
        boolean emitJniC = false;
        for (int i = 1; i < args.length; i++) {
            String a = args[i];
            if ("--c".equals(a)) emitC = true;
            else if ("--jni-c".equals(a)) emitJniC = true;
            else if ("--native".equals(a)) emitNativeExe = true;
            else if ("--jvm".equals(a)) { emitC = false; emitNativeExe = false; }
            else if (("-o".equals(a) || "--out".equals(a)) && i + 1 < args.length) outPath = Paths.get(args[++i]);
            else if (!a.startsWith("-")) input = Paths.get(a);
        }
        if (input == null) {
            System.err.println("Usage: lyntra build <file.lyn> [--jvm | --c | --jni-c | --native] [-o <out>]");
            return 1;
        }
        String src = readUtf8(input);
        String fname = input.getFileName().toString();
        String baseName = fname.replaceAll("\\.(lyn|lyntra|lusty)$", "");

        if (emitJniC) {
            String c23 = LyntraCompiler.compileSourceToNativeC23(fname, src);
            Path target = outPath != null ? outPath : Paths.get("build", baseName + "_jni.c");
            if (target.getParent() != null) Files.createDirectories(target.getParent());
            Files.write(target, c23.getBytes(StandardCharsets.UTF_8));
            System.out.println("[lyntra build] Emitted Multi-ISA C23 JNI backend -> " + target + " (" + c23.length() + " bytes)");
            return 0;
        }
        if (emitC || emitNativeExe) {
            String c23 = LyntraCompiler.compileSourceToStandaloneC23(fname, src);
            Path cFile = emitC && outPath != null ? outPath : Paths.get("build", baseName + ".c");
            if (cFile.getParent() != null) Files.createDirectories(cFile.getParent());
            Files.write(cFile, c23.getBytes(StandardCharsets.UTF_8));
            System.out.println("[lyntra build] Emitted standalone ISO C23 -> " + cFile + " (" + c23.length() + " bytes)");
            if (!emitNativeExe) return 0;

            boolean isWin = System.getProperty("os.name", "").toLowerCase().contains("win");
            Path exeOut = outPath != null ? outPath : Paths.get("build", baseName + (isWin ? ".exe" : ""));
            if (exeOut.getParent() != null) Files.createDirectories(exeOut.getParent());
            List<String> ccCmd = detectNativeCompiler(cFile, exeOut, isWin);
            if (ccCmd == null) {
                System.err.println("error: No C23 compiler found (install zig, clang, or gcc) to compile " + cFile);
                return 1;
            }
            ProcessBuilder pb = new ProcessBuilder(ccCmd);
            pb.inheritIO();
            int rc = pb.start().waitFor();
            if (rc != 0) return rc;
            System.out.println("[lyntra build] Built native executable -> " + exeOut.toAbsolutePath());
            return 0;
        }

        Path outDir = outPath != null ? outPath : Paths.get("build", "classes");
        int[] cnt = new int[1];
        ModuleNode mod = LyntraCompiler.compileFile(input, outDir, cnt);
        System.out.println("[lyntra build] Compiled " + fname + " (" + mod.moduleName + ") -> "
                + cnt[0] + " verified Java 8+ .class file(s) in " + outDir);
        return 0;
    }

    private static List<String> detectNativeCompiler(Path cFile, Path exeOut, boolean isWin) {
        String userHome = System.getProperty("user.home", "");
        Path localZig = Paths.get(userHome, ".zig", isWin ? "zig.exe" : "zig");
        List<String> cmd = new ArrayList<String>();
        if (Files.isExecutable(localZig)) {
            cmd.add(localZig.toAbsolutePath().toString());
            cmd.add("cc");
        } else if (isOnPath("zig")) {
            cmd.add("zig");
            cmd.add("cc");
        } else if (isOnPath("clang")) {
            cmd.add("clang");
        } else if (isOnPath("gcc")) {
            cmd.add("gcc");
        } else {
            return null;
        }
        cmd.add("-std=c23");
        cmd.add("-O3");
        cmd.add(cFile.toAbsolutePath().toString());
        cmd.add("-o");
        cmd.add(exeOut.toAbsolutePath().toString());
        if (!isWin) cmd.add("-lm");
        return cmd;
    }

    private static boolean isOnPath(String tool) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null) return false;
        boolean isWin = System.getProperty("os.name", "").toLowerCase().contains("win");
        for (String dir : pathEnv.split(File.pathSeparator)) {
            Path p = Paths.get(dir, isWin ? tool + ".exe" : tool);
            if (Files.isRegularFile(p)) return true;
        }
        return false;
    }

    private static String readUtf8(Path f) throws IOException {
        return new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
    }

    private static void printHelp() {
        System.out.println("Lyntra " + LyntraCompiler.VERSION + " — Java + Python + Rust + Go Fusion Systems Language\n");
        System.out.println("Usage:");
        System.out.println("  lyntra new <name>                       Create a new Lyntra project");
        System.out.println("  lyntra run <file.lyn>                   Compile & execute immediately");
        System.out.println("  lyntra build <file.lyn> [--jvm|--c|--jni-c|--native] [-o <out>]");
        System.out.println("  lyntra check <file.lyn>                 Static type & Rust borrow check");
        System.out.println("  lyntra fmt <file.lyn> [--write]         Canonical source formatter");
        System.out.println("  lyntra highlight <file.lyn>             24-bit TrueColor ANSI highlight");
        System.out.println("  lyntra lsp                              Start JSON-RPC 2.0 LSP server");
        System.out.println("  lyntra version                          Print version info");
    }
}
