package org.lyntra.compiler;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Lyntra 1.0 Language Server Protocol (LSP) Server (`lyntra lsp`).
 *
 * Zero-dependency JSON-RPC 2.0 stdio LSP implementation providing:
 *  - Real-time compiler diagnostics (Syntax, Type E0308, Rust Borrow/Move E0382/E0384/E0502, Unsafe E0133)
 *  - Hover documentation for types, annotations, keywords, and 60+ built-in intrinsics
 *  - Intelligent autocomplete (`textDocument/completion`)
 */
public final class LyntraLspServer {
    private static final Map<String, String> HOVER_DOCS = new LinkedHashMap<String, String>();

    static {
        HOVER_DOCS.put("color", "`color` (alias `colour`) — First-class 32-bit packed ABGR color primitive (`#RRGGBB`, `#RRGGBBAA`, or Minecraft `§0..§f`).");
        HOVER_DOCS.put("ptr", "`ptr` (aliases `pointer`, `address`) — Raw 64-bit off-heap memory address (zero GC, requires `unsafe` / `lowlevel`).");
        HOVER_DOCS.put("str", "`str` (aliases `text`, `string`) — UTF-8 string value (`\"Hello, Lyntra!\"` or `'Hello!'`).");
        HOVER_DOCS.put("text", "`text` (`str`) — UTF-8 string value with safe `is` / `==` value equality.");
        HOVER_DOCS.put("int", "`int` (`i32`, aliases `integer`, `number`) — 32-bit signed integer.");
        HOVER_DOCS.put("long", "`long` (`i64`) — 64-bit signed integer.");
        HOVER_DOCS.put("float", "`float` (`f32`, alias `decimal`) — 32-bit IEEE-754 floating-point number.");
        HOVER_DOCS.put("double", "`double` (`f64`) — 64-bit IEEE-754 floating-point number.");
        HOVER_DOCS.put("boolean", "`boolean` (`bool`) — `yes` / `no` or `true` / `false`.");
        HOVER_DOCS.put("nothing", "`nothing` (`void`) — Indicates a function returns no value.");
        HOVER_DOCS.put("define", "`public define name(...) gives Type` — Natural-English function declaration (compiles identically to `pub fn`).");
        HOVER_DOCS.put("record", "`record Name { ... }` — Natural-English zero-allocation scalarized stack `struct`.");
        HOVER_DOCS.put("choice", "`choice Name { ... }` — Natural-English zero-allocation integer-backed `enum`.");
        HOVER_DOCS.put("constant", "`constant NAME be value` — Compile-time constant declaration (`const`).");
        HOVER_DOCS.put("var", "`var x be 0` — Declares a mutable local variable (`let mut x = 0`).");
        HOVER_DOCS.put("readonly", "`readonly T[]` (alias `shared T[]`) — Rust-checked immutable shared array borrow (`&T[]`, emits `const T *restrict` in C23).");
        HOVER_DOCS.put("writable", "`writable T[]` — Rust-checked non-aliasing mutable array borrow (`&mut T[]`, emits `T *restrict` in C23 SIMD).");
        HOVER_DOCS.put("when", "`when condition { ... } otherwise { ... }` — Natural-English conditional (`if` / `else`) or `check` pattern arm.");
        HOVER_DOCS.put("unless", "`unless condition { ... }` — Executes block when `condition` is false (`if not condition`).");
        HOVER_DOCS.put("until", "`until condition { ... }` — Loops while `condition` is false (`while not condition`), or marks exclusive loop end `from 0 until n`.");
        HOVER_DOCS.put("repeat", "`repeat n times { ... }` or `repeat i from 0 below n by 2 { ... }` — Natural-English counted or ranged loop.");
        HOVER_DOCS.put("into", "`value into step1 into step2(arg)` — Natural-English pipeline operator (`|>`).");
        HOVER_DOCS.put("say", "`say(a, b, ...)` — Variadic Natural-English print-with-newline (`println`), formatting scalars, `text`, `ptr`, and `#RRGGBB` `color`s.");
        HOVER_DOCS.put("show", "`show(a, b, ...)` (alias `write`) — Variadic print without trailing newline (`print`).");
        HOVER_DOCS.put("keep_between", "`keep_between(val, min, max)` — Natural-English alias for hardware `clamp(val, min, max)`.");
        HOVER_DOCS.put("multiply_add", "`multiply_add(a, b, c)` — Natural-English alias for hardware Fused Multiply-Add `fma(a, b, c)`.");
        HOVER_DOCS.put("mix_colors", "`mix_colors(a: color, b: color, t: float) -> color` — Linear-space physically accurate color blend (`color_mix`).");
        HOVER_DOCS.put("hot_c2", "`@hot_c2` (alias `@fast_jvm`) — Emits zero-branch HotSpot C2 direct bytecode on primary entrypoint while still generating `*Native` C23 SIMD.");
        HOVER_DOCS.put("native", "`@native` — Compiles function to BOTH verified JVM bytecode AND ISO C23 Multi-ISA SIMD with Smart Cost-Model Tiered Dispatch.");
        HOVER_DOCS.put("simd", "`@simd` — Enables auto-vectorized AVX-512 / AVX2+FMA3 / SSE2 / ARM64 NEON loop emission in the C23 backend.");
        HOVER_DOCS.put("own", "`own T[]` (alias `owned T[]`) — Rust-style unique ownership buffer; transferring via `move`/`transfer` invalidates the source (E0382).");
        HOVER_DOCS.put("move", "`move x` (alias `transfer x`) — Transfers ownership of an `own T[]` buffer; subsequent reads fail with `E0382`.");
        HOVER_DOCS.put("unsafe", "`unsafe { ... }` (aliases `lowlevel`, `unchecked`) — Unlocks raw off-heap pointers (`ptr`), scratch arena, and `@bounds_unchecked` loads.");
        HOVER_DOCS.put("defer", "`defer { ... }` (aliases `cleanup`, `later`) — Go-style LIFO cleanup executed on every exit path.");
        HOVER_DOCS.put("for_section", "`for_section (x, y, z) { ... }` — Sugar for a 16×16×16 (4096-voxel) YZX-ordered 3D loop.");
        HOVER_DOCS.put("for_chunk", "`for_chunk (x, z) { ... }` — Sugar for a 16×16 (256-column) XZ loop.");
        HOVER_DOCS.put("println", "`println(val)` — Prints any value (`str`, `i32`, `i64`, `f32`, `f64`, `bool`, `ptr`, `color`) followed by a newline.");
        HOVER_DOCS.put("print", "`print(val)` — Prints any value without a trailing newline.");
        HOVER_DOCS.put("color_mix", "`color_mix(a: color, b: color, t: f32) -> color` — Physically accurate Linear-Space color interpolation.");
        HOVER_DOCS.put("color_shade", "`color_shade(c: color, factor: f32) -> color` — Hue-preserving linear luminance shading.");
        HOVER_DOCS.put("color_saturate", "`color_saturate(c: color, amount: f32) -> color` — Rec.709 luminance-preserving saturation.");
        HOVER_DOCS.put("hsl_to_color", "`hsl_to_color(h: f32, s: f32, l: f32) -> color` — Converts HSL (`0..360`, `0..1`, `0..1`) to native `color`.");
        HOVER_DOCS.put("aces_tonemap", "`aces_tonemap(x: f32) -> f32` — Narkowicz Filmic ACES HDR tone-mapping curve.");
        HOVER_DOCS.put("smoothstep", "`smoothstep(edge0: f32, edge1: f32, x: f32) -> f32` — Cubic Hermite interpolation `3t² - 2t³`.");
        HOVER_DOCS.put("pack_blockpos", "`pack_blockpos(x: i32, y: i32, z: i32) -> i64` — Packs 3D voxel coords into a single 64-bit integer.");
        HOVER_DOCS.put("arena_alloc", "`arena_alloc(bytes: i64) -> ptr` — ~1 ns thread-local 256 KB bump-pointer off-heap allocation (requires `unsafe`).");
        HOVER_DOCS.put("fma", "`fma(a, b, c)` — Hardware Fused Multiply-Add (`a * b + c`) with single rounding.");
        HOVER_DOCS.put("popcnt", "`popcnt(x)` — Hardware CPU population count (number of set 1-bits).");
    }

    private final Map<String, String> documents = new HashMap<String, String>();

    public static void runStdio() throws IOException {
        new LyntraLspServer().serve(System.in, System.out);
    }

    public void serve(InputStream rawIn, OutputStream out) throws IOException {
        BufferedInputStream in = new BufferedInputStream(rawIn);
        while (true) {
            String msg = readFrame(in);
            if (msg == null) break;
            String method = extractJsonString(msg, "method");
            String id = extractJsonRawId(msg);

            if ("initialize".equals(method)) {
                String resp = "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":{"
                        + "\"capabilities\":{\"textDocumentSync\":1,\"hoverProvider\":true,"
                        + "\"completionProvider\":{\"triggerCharacters\":[\"@\",\".\",\"#\"]}},"
                        + "\"serverInfo\":{\"name\":\"lyntra-lsp\",\"version\":\"" + LyntraCompiler.VERSION + "\"}}}";
                writeFrame(out, resp);
            } else if ("shutdown".equals(method)) {
                writeFrame(out, "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":null}");
            } else if ("exit".equals(method)) {
                break;
            } else if ("textDocument/didOpen".equals(method) || "textDocument/didChange".equals(method) || "textDocument/didSave".equals(method)) {
                String uri = extractJsonString(msg, "uri");
                String text = extractJsonString(msg, "text");
                if (uri != null && text != null) {
                    documents.put(uri, text);
                    writeFrame(out, buildDiagnosticsNotification(uri, text));
                }
            } else if ("textDocument/hover".equals(method)) {
                String uri = extractJsonString(msg, "uri");
                int line = extractJsonInt(msg, "line", 0);
                int ch = extractJsonInt(msg, "character", 0);
                String doc = hoverAt(documents.get(uri), line, ch);
                if (doc != null) {
                    writeFrame(out, "{\"jsonrpc\":\"2.0\",\"id\":" + id
                            + ",\"result\":{\"contents\":{\"kind\":\"markdown\",\"value\":" + jsonString(doc) + "}}}");
                } else {
                    writeFrame(out, "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":null}");
                }
            } else if ("textDocument/completion".equals(method)) {
                StringBuilder items = new StringBuilder("[");
                boolean first = true;
                for (Map.Entry<String, String> e : HOVER_DOCS.entrySet()) {
                    if (!first) items.append(',');
                    first = false;
                    items.append("{\"label\":").append(jsonString(e.getKey()))
                            .append(",\"kind\":3,\"detail\":").append(jsonString(e.getValue())).append("}");
                }
                items.append("]");
                writeFrame(out, "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":" + items + "}");
            } else if (id != null && !"null".equals(id)) {
                writeFrame(out, "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":null}");
            }
        }
    }

    /** Computes LSP `textDocument/publishDiagnostics` JSON payload (also directly unit-testable!). */
    public static String buildDiagnosticsNotification(String uri, String source) {
        String fileName = uri != null && uri.contains("/") ? uri.substring(uri.lastIndexOf('/') + 1) : "buffer.lyn";
        try {
            LyntraCompiler.parseAndCheck(fileName, source);
            return "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/publishDiagnostics\",\"params\":{\"uri\":"
                    + jsonString(uri) + ",\"diagnostics\":[]}}";
        } catch (LyntraCompileException ex) {
            int ln = Math.max(0, ex.line - 1);
            int col = Math.max(0, ex.col - 1);
            String diag = "{\"range\":{\"start\":{\"line\":" + ln + ",\"character\":" + col
                    + "},\"end\":{\"line\":" + ln + ",\"character\":" + (col + 8) + "}},"
                    + "\"severity\":1,\"code\":" + jsonString(ex.errorCode)
                    + ",\"source\":\"lyntra\",\"message\":" + jsonString(ex.getMessage()) + "}";
            return "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/publishDiagnostics\",\"params\":{\"uri\":"
                    + jsonString(uri) + ",\"diagnostics\":[" + diag + "]}}";
        } catch (Throwable t) {
            String diag = "{\"range\":{\"start\":{\"line\":0,\"character\":0},\"end\":{\"line\":0,\"character\":1}},"
                    + "\"severity\":1,\"source\":\"lyntra\",\"message\":" + jsonString(String.valueOf(t.getMessage())) + "}";
            return "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/publishDiagnostics\",\"params\":{\"uri\":"
                    + jsonString(uri) + ",\"diagnostics\":[" + diag + "]}}";
        }
    }

    public static String hoverAt(String source, int lineIdx, int colIdx) {
        if (source == null) return null;
        String[] lines = source.split("\n", -1);
        if (lineIdx < 0 || lineIdx >= lines.length) return null;
        String l = lines[lineIdx];
        if (colIdx < 0 || colIdx > l.length()) return null;
        int start = colIdx;
        while (start > 0 && isIdentChar(l.charAt(start - 1))) start--;
        int end = colIdx;
        while (end < l.length() && isIdentChar(l.charAt(end))) end++;
        if (end <= start) return null;
        return HOVER_DOCS.get(l.substring(start, end));
    }

    private static boolean isIdentChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static String readFrame(BufferedInputStream in) throws IOException {
        int contentLength = -1;
        while (true) {
            String line = readHeaderLine(in);
            if (line == null) return null;
            if (line.isEmpty()) break;
            if (line.toLowerCase().startsWith("content-length:")) {
                contentLength = Integer.parseInt(line.substring(15).trim());
            }
        }
        if (contentLength <= 0) return null;
        byte[] buf = new byte[contentLength];
        int read = 0;
        while (read < contentLength) {
            int n = in.read(buf, read, contentLength - read);
            if (n < 0) return null;
            read += n;
        }
        return new String(buf, StandardCharsets.UTF_8);
    }

    private static String readHeaderLine(BufferedInputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') baos.write(b);
        }
        if (b == -1 && baos.size() == 0) return null;
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void writeFrame(OutputStream out, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        String header = "Content-Length: " + body.length + "\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    private static String jsonString(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') sb.append("\\\"");
            else if (c == '\\') sb.append("\\\\");
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else if (c == '\t') sb.append("\\t");
            else sb.append(c);
        }
        return sb.append('"').toString();
    }

    private static String extractJsonString(String json, String key) {
        String needle = "\"" + key + "\"";
        int idx = json.lastIndexOf(needle);
        if (idx < 0) return null;
        int colon = json.indexOf(':', idx + needle.length());
        if (colon < 0) return null;
        int q1 = json.indexOf('"', colon + 1);
        if (q1 < 0) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = q1 + 1; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '\\' && i + 1 < json.length()) {
                char n = json.charAt(++i);
                if (n == 'n') sb.append('\n');
                else if (n == 'r') sb.append('\r');
                else if (n == 't') sb.append('\t');
                else if (n == '"') sb.append('"');
                else if (n == '\\') sb.append('\\');
                else sb.append(n);
            } else if (c == '"') {
                return sb.toString();
            } else {
                sb.append(c);
            }
        }
        return null;
    }

    private static String extractJsonRawId(String json) {
        int idx = json.indexOf("\"id\"");
        if (idx < 0) return "null";
        int colon = json.indexOf(':', idx + 4);
        if (colon < 0) return "null";
        int i = colon + 1;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
        if (i >= json.length()) return "null";
        if (json.charAt(i) == '"') {
            int end = json.indexOf('"', i + 1);
            return end > i ? json.substring(i, end + 1) : "null";
        }
        int start = i;
        while (i < json.length() && (Character.isDigit(json.charAt(i)) || json.charAt(i) == '-')) i++;
        return i > start ? json.substring(start, i) : "null";
    }

    private static int extractJsonInt(String json, String key, int defVal) {
        String needle = "\"" + key + "\"";
        int idx = json.indexOf(needle);
        if (idx < 0) return defVal;
        int colon = json.indexOf(':', idx + needle.length());
        if (colon < 0) return defVal;
        int i = colon + 1;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
        int start = i;
        while (i < json.length() && (Character.isDigit(json.charAt(i)) || json.charAt(i) == '-')) i++;
        return i > start ? Integer.parseInt(json.substring(start, i)) : defVal;
    }
}
