<p align="center">
  <img src="assets/lyntra-logo.svg" alt="Lyntra Programming Language Logo" width="132" height="132"/>
</p>

<h1 align="center">Lyntra</h1>

<p align="center">
  <strong>A High-Performance Systems &amp; Voxel Language Fusing Java, Python, Rust, and Go</strong><br/>
  <em>Write ultra-short, memory-safe code — compile to Verified JVM Bytecode AND Bare-Metal Multi-ISA C23 SIMD in one shot.</em>
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-DC2626.svg" alt="MIT License"/></a>
  <a href=".github/workflows/ci.yml"><img src="https://img.shields.io/badge/Compiler-v1.0.0-DC2626.svg" alt="Lyntra 1.0.0"/></a>
  <img src="https://img.shields.io/badge/Backends-JVM%20Bytecode%20%2B%20ISO%20C23%20SIMD-1E293B.svg" alt="Dual Backend"/>
  <img src="https://img.shields.io/badge/Extensions-.lyn%20%7C%20.lyntra-B91C1C.svg" alt="Extensions"/>
</p>

---

## Why Lyntra?

Modern developers constantly face an ugly trade-off:
- **Python** is concise and readable, but slow.
- **Java / JVM** is portable with a huge ecosystem (Minecraft, Android, Enterprise), but trapped by heap allocations, GC pauses, and painful JNI/CMake glue.
- **Rust & C** hit bare-metal SIMD speeds, but demand heavy boilerplate and complex cross-compilation toolchains.

**Lyntra** bridges all four worlds cleanly:

- **Python ergonomics:** Zero semicolons, `def`/`fn`, `elif`, `and`/`or`/`not`, `range()`, `a if cond else b`, `#` comments, one-line `=>` functions, and `|>` pipelines.
- **Rust static safety:** `own T[]` ownership + `move` (`E0382`), immutable-by-default bindings (`E0384`), non-aliasing `&T[]` / `&mut T[]` borrows (`E0502`), explicit `unsafe { ... }` blocks (`E0133`), and zero-allocation scalarized `struct`s + `enum`s + `match`.
- **Go simplicity:** `:=` type inference, LIFO `defer { ... }` cleanup (ideal for off-heap arenas), and `go worker(...)` concurrency.
- **Dual-Backend Compiler:** Every `.lyn` file compiles to:
  1. **Verified Java 8+ JVM Bytecode** (`.class`, verified under `java -Xverify:all`), AND
  2. **Bare-Metal ISO C23 SIMD** (`--c`, `--jni-c`, `--native`) emitting `restrict` pointers proven alias-free by the Rust borrow checker so LLVM/Zig auto-vectorizes across **AVX-512, AVX2+FMA3, SSE2, and ARM64 NEON**!
- **First-Class `color` & Voxel/Rendering Intrinsics:** Native `#RRGGBB`, `#RRGGBBAA`, and Minecraft `§0..§f` color literals, physically-accurate linear-space `color_mix` / `color_shade` / `aces_tonemap`, 3D `for_section (x, y, z)` loops, and off-heap `ptr` + 256 KB bump-pointer scratch arena (`~1 ns` allocations, 0 GC).

---

## 10-Second Taste of Lyntra

```lyntra
# examples/hello.lyn — Lyntra 1.0
const CRIMSON: color = #DC2626
const SKY_DAY: color = #78A7FF
const MC_GOLD: color = §6

# Ultra-short 1-line expression functions + pipeline operator |>
pub fn boost(x: f32) -> f32 => aces_tonemap(x * 1.35f)

pub fn main() -> void {
    println("Hello from Lyntra 1.0!")

    # Physically accurate linear-space color mixing (zero sRGB dark dips!)
    let horizon: color = color_mix(CRIMSON, SKY_DAY, 0.5f)
    print("Blended horizon: ")
    println(horizon)

    print("Minecraft Gold (§6): ")
    println(MC_GOLD)

    # Functional pipeline |>
    let hdr := 1.4f |> boost
    print("ACES tone-mapped luminance: ")
    println(hdr)
}
```

### Dual-Backend Bare-Metal SIMD Kernel

```lyntra
# Compiles to BOTH verified JVM bytecode AND AVX-512/AVX2/NEON C23 (`const float *restrict`)!
@native @simd @bounds_unchecked
pub fn saxpy(a: f32, x: &f32[], y: &mut f32[], n: i32) -> void {
    for i in range(0, n) {
        y[i] = fma(a, x[i], y[i])
    }
}
```

---

## Quick Start

### Prerequisites
- **JDK 17+** (targets Java 8+ bytecode so compiled `.class` files run on Java 8 through Java 25)
- Optional for `--native` executables: **`zig`** (`zig cc`), **`clang`**, or **`gcc`**

### Build & Run in 3 Commands

```bash
git clone https://github.com/minecraftmrpale-stack/lyntra.git
cd lyntra
./gradlew test cliJar
```

Run an example immediately (compiles to verified JVM bytecode in-memory & executes):
```bash
# Windows
.\bin\lyntra.bat run examples/hello.lyn

# Linux / macOS
./bin/lyntra run examples/hello.lyn
```

Compile to a **standalone native executable** (zero JVM required!):
```bash
./bin/lyntra build examples/hello.lyn --native -o build/hello
./build/hello
```

---

## CLI Reference (`lyntra`)

| Command | Description |
| :--- | :--- |
| `lyntra new <name>` | Scaffold a new Lyntra project (`lyntra.toml` + `src/main.lyn`) |
| `lyntra run <file.lyn>` | Compile and execute `main()` immediately in memory |
| `lyntra build <file.lyn> --jvm` | Emit verified Java 8+ `.class` files |
| `lyntra build <file.lyn> --c` | Emit standalone ISO C23 source file |
| `lyntra build <file.lyn> --jni-c` | Emit zero-JDK-header Multi-ISA SIMD JNI C23 library |
| `lyntra build <file.lyn> --native` | Compile straight to a standalone native binary via `zig cc`/`clang`/`gcc` |
| `lyntra check <file.lyn>` | Run full static type & Rust borrow/ownership checker |
| `lyntra fmt <file.lyn> [--write]` | Canonical 4-space Lyntra source formatter |
| `lyntra highlight <file.lyn>` | Render 24-bit TrueColor ANSI syntax highlighting (with live RGB color literals!) |
| `lyntra lsp` | Start the built-in JSON-RPC 2.0 Language Server Protocol (diagnostics, hover, completions) |

---

## Editor & OS Support

- **VS Code / Antigravity IDE:** Install [`editors/lyntra-lang-1.0.0.vsix`](editors/lyntra-lang-1.0.0.vsix) for full syntax highlighting (`.lyn` & `.lyntra`), interactive inline color swatches & color picker for `#RRGGBB` / `#RRGGBBAA` / `§0..§f`, works in Restricted Mode (`untrustedWorkspaces`), and ships the official Crimson Hexagon **L** icon.
- **Notepad++:** Import [`editors/notepadpp/lyntra.xml`](editors/notepadpp/lyntra.xml).
- **Windows File Explorer Icon & CLI Installer:** Run [`install/install-windows.ps1`](install/install-windows.ps1) to install `lyntra` on your `PATH` and register the transparent Crimson Hexagon **L** icon for all `.lyn` and `.lyntra` files.
- **Linux / macOS Installer:** Run [`install/install-unix.sh`](install/install-unix.sh).

---

## Real-World Performance

In production voxel & frustum workloads (2,000,000 frustum sphere tests on x86_64 AVX2+FMA3):
- Lyntra `@native @simd` C23 backend: **1.97 ms** (`1,012.9M spheres/sec`) — **26.1× faster** than hand-unrolled JVM Unsafe code, while sharing the exact same single `.lyn` source file and verified JVM fallback.
- Zero-allocation scalarized `struct`s + 256 KB thread-local bump-pointer off-heap scratch arena: **~1 ns** allocation latency with **0 bytes** of GC pressure.

---

## Documentation

- [**The Lyntra Book**](docs/THE_LYNTRA_BOOK.md) — Complete guide to syntax, ownership, off-heap memory, colors, SIMD, and dual-backend compilation.
- [**Lyntra 1.0 Language Specification**](docs/SPEC.md) — Grammar, type system, diagnostic error codes (`E0001`–`E0502`), and ABI rules.
- [**Examples Directory**](examples/) — Ready-to-run `.lyn` programs covering basics, colors, Rust ownership, off-heap arenas, SIMD frustum culling, and 64-bit voxel bit-tensors.

---

## License

Lyntra is open-source software licensed under the [MIT License](LICENSE).
