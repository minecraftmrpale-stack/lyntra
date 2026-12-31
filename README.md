<p align="center">
  <img src="assets/lyntra-logo.svg" alt="Lyntra Programming Language Logo" width="132" height="132"/>
</p>

<h1 align="center">Lyntra</h1>

<p align="center">
  <strong>A High-Performance Systems, Voxel &amp; Natural-English Language Fusing Spoken English, Java, Python, Rust, and Go</strong><br/>
  <em>Write code that reads like everyday English — compile to Verified JVM Bytecode AND Bare-Metal Multi-ISA C23 SIMD in one shot.</em>
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-DC2626.svg" alt="MIT License"/></a>
  <a href=".github/workflows/ci.yml"><img src="https://img.shields.io/badge/Compiler-v1.1.0-DC2626.svg" alt="Lyntra 1.1.0"/></a>
  <img src="https://img.shields.io/badge/Backends-JVM%20Bytecode%20%2B%20ISO%20C23%20SIMD-1E293B.svg" alt="Dual Backend"/>
  <img src="https://img.shields.io/badge/Extensions-.lyn%20%7C%20.lyntra-B91C1C.svg" alt="Extensions"/>
</p>

---

## What's New in Lyntra 1.1?

**Lyntra 1.1** introduces a zero-overhead **Natural Spoken-English Syntax Layer** alongside 12 compiler & backend upgrades — allowing you to write code that reads like spoken English while compiling down to the **exact same single-instruction Verified JVM Bytecode & Bare-Metal ISO C23 AVX-512 / AVX2+FMA3 / ARM64 NEON machine code** (with 100% backward compatibility for all `1.0` `.lyn` files!):

| Traditional Systems (`1.0` & `1.1`) | Natural Spoken English (`1.1`) |
| :--- | :--- |
| `pub fn add(a: i32, b: i32) -> i32` | `public define add(a: int, b: int) gives int` |
| `const MAX: i32 = 100` | `constant MAX be 100` |
| `let mut score: i32 = 0` / `score += 5` | `var score be 0` / `increase score by 5` / `set score to 42` |
| `struct Player { ... }` / `enum Tier { ... }` | `record Player { ... }` / `choice Tier { ... }` |
| `x: &f32[], y: &mut f32[]` | `x: readonly float[], y: writable float[]` |
| `if x >= 10 && x != 0 { ... } else { ... }` | `when x is at least 10 and x is not 0 { ... } otherwise { ... }` |
| `if !ready { ... }` / `while !done { ... }` | `unless ready { ... }` / `until done { ... }` |
| `for i in range(0, n, 2)` / `0..=15` | `repeat i from 0 below n by 2` / `repeat i from 0 to 15` / `repeat 5 times` |
| `for_section (x, y, z)` | `for each voxel (x, y, z) in section` |
| `x \|> clamp(0, 100)` | `x into keep_between(0, 100)` |
| `print("Score: "); println(score)` | `say("Score: ", score)` *(variadic multi-argument `say` / `println`!)* |

---

## 10-Second Taste of Lyntra 1.1

### Natural Spoken-English Mode (`examples/natural_english.lyn`)

```lyntra
constant SUNSET    be #FF5E3A
constant NIGHT_SKY be #141B38

choice Tier { Bronze, Silver, Apex }

public define bonus_for(tier: Tier) gives int {
    check tier {
        when Tier.Apex then give back 60
        when Tier.Silver then give back 30
        otherwise then give back 10
    }
}

public define main() gives nothing {
    var score be 75
    increase score by bonus_for(Tier.Apex)

    let clamped be score into keep_between(0, 150)
    when clamped is at least 100 {
        say("Reached Apex! Score = ", clamped)
    } otherwise {
        say("Keep climbing!")
    }

    let dusk be mix_colors(SUNSET, NIGHT_SKY, 0.5f)
    say("Dusk horizon color: ", dusk)
}
```

### Dual-Backend Bare-Metal SIMD Kernel (Spoken English OR Classic Rust/Python Style!)

```lyntra
# Rust borrow-checked non-aliasing buffers -> emits `const float *restrict` & `float *restrict` in ISO C23!
@native @simd @bounds_unchecked
public define scale_and_accumulate(
    gain: float,
    samples: readonly float[],
    output: writable float[],
    total: int
) gives nothing {
    repeat i from 0 below total {
        set output[i] to multiply_add(gain, samples[i], output[i])
    }
}
```

---

## Why Lyntra?

- **Spoken English + Python Ergonomics:** Zero semicolons, natural English phrases (`when ... is at least ...`, `repeat i from 0 below n`, `set x to ...`, `increase x by ...`, `into`, `say(...)`), `#` comments, `'...'` & `"..."` strings, one-line `=>` / `then` functions, and `|>` / `into` pipelines.
- **Rust Static Safety:** `owned T[]` (`own T[]`) ownership + `transfer` (`move`, `E0382`), immutable-by-default `let` bindings (`E0384`), non-aliasing `readonly T[]` (`&T[]`) / `writable T[]` (`&mut T[]`) borrows (`E0502`), explicit `lowlevel` (`unsafe`, `E0133`) blocks, and zero-allocation scalarized `record`s (`struct`) + `choice`s (`enum`).
- **Go Simplicity:** `:=` type inference, LIFO `cleanup` / `later` / `defer { ... }` blocks, and `background` / `go worker(...)` concurrency.
- **Smart Tiered Dual-Backend Compiler (`v1.1.0`):**
  1. **Verified Java 8+ JVM Bytecode** (`.class`, verified under `java -Xverify:all`, with `@hot_c2` direct C2 emission & `< 96`-element zero-JNI-overhead tiered dispatch), AND
  2. **Bare-Metal ISO C23 SIMD** (`--c`, `--jni-c`, `--native`) auto-vectorizing across **AVX-512, AVX2+FMA3, SSE2, and ARM64 NEON**!
- **First-Class `color` & Voxel/Spatial Intrinsics:** Native `#RRGGBB`, `#RRGGBBAA`, and Minecraft `§0..§f` literals, linear-space `mix_colors` / `shade_color` / `tonemap_hdr`, `morton2d` / `morton3d`, `wyhash64`, `swar_flood64`, `ao_vertex`, `normal_shade`, and 256 KB thread-local off-heap scratch arena (`~1 ns`, 0 GC).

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
.\bin\lyntra.bat run examples/natural_english.lyn

# Linux / macOS
./bin/lyntra run examples/natural_english.lyn
```

Compile to a **standalone native executable** (zero JVM required!):
```bash
./bin/lyntra build examples/natural_english.lyn --native -o build/natural_english
./build/natural_english
```

---

## CLI Reference (`lyntra`)

| Command | Description |
| :--- | :--- |
| `lyntra new <name>` | Scaffold a new Lyntra 1.1 project (`lyntra.toml` + `src/main.lyn`) |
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

- **VS Code / Antigravity IDE:** Install [`editors/lyntra-lang-1.1.0.vsix`](editors/lyntra-lang-1.1.0.vsix) for full Natural-English & Systems syntax highlighting (`.lyn` & `.lyntra`), interactive inline color swatches & color picker for `#RRGGBB` / `#RRGGBBAA` / `§0..§f`, Restricted Mode support, and the Crimson Hexagon **L** icon.
- **Notepad++:** Import [`editors/notepadpp/lyntra.xml`](editors/notepadpp/lyntra.xml).
- **Windows File Explorer Icon & CLI Installer:** Run [`install/install-windows.ps1`](install/install-windows.ps1).
- **Linux / macOS Installer:** Run [`install/install-unix.sh`](install/install-unix.sh).

---

## Documentation

- [**The Lyntra Book (v1.1)**](docs/THE_LYNTRA_BOOK.md) — Complete guide to Natural-English syntax, systems kernels, ownership, off-heap memory, colors, and SIMD.
- [**Lyntra 1.1 Language Specification**](docs/SPEC.md) — Grammar, English keyword mapping table, type system, diagnostic codes (`E0001`–`E0502`), and ABI rules.
- [**Examples Directory**](examples/) — Ready-to-run `.lyn` programs including [`natural_english.lyn`](examples/natural_english.lyn), [`hello.lyn`](examples/hello.lyn), [`colors_and_minecraft.lyn`](examples/colors_and_minecraft.lyn), [`ownership_safety.lyn`](examples/ownership_safety.lyn), [`simd_frustum.lyn`](examples/simd_frustum.lyn), and [`voxel_bit_tensor.lyn`](examples/voxel_bit_tensor.lyn).

---

## License

Lyntra is open-source software licensed under the [MIT License](LICENSE).
