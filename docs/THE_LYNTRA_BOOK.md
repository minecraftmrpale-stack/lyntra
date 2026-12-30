# The Lyntra Programming Language Book (v1.0)

Welcome to **Lyntra** — a high-performance, memory-safe systems and voxel programming language that blends the best ergonomics of **Python**, the static ownership safety of **Rust**, the clean concurrency & `defer` of **Go**, and the portability of **Java**, compiling from a single `.lyn` source file to **both Verified Java 8+ JVM Bytecode and Bare-Metal Multi-ISA ISO C23 SIMD**.

---

## 1. Hello, Lyntra!

Create a file named `hello.lyn`:

```lyntra
# Explicit `module` header is optional for standalone scripts!
pub fn main() -> void {
    println("Hello, Lyntra!")
}
```

Run immediately in memory:
```bash
lyntra run hello.lyn
```

Or compile to a standalone native binary (zero JVM required):
```bash
lyntra build hello.lyn --native -o hello
./hello
```

---

## 2. Types & Variables

Lyntra uses Rust-style immutability by default (`let x = ...`), explicit mutability (`let mut x = ...`), and Go's walrus type inference (`x := ...`):

| Type | Width | Description |
| :--- | :--- | :--- |
| `i8`, `i16`, `i32`, `i64` | 1–8 B | Signed fixed-width integers |
| `f32`, `f64` | 4–8 B | IEEE-754 floating point |
| `bool` | 1 B | `true`/`false` (or Python `True`/`False`) |
| `color` | 4 B | Strongly-typed 32-bit packed ABGR color (`#RRGGBB`, `#RRGGBBAA`, `§0..§f`) |
| `ptr` | 8 B | Raw 64-bit off-heap memory address (`unsafe`) |
| `str` | ref | UTF-8 string value |
| `struct` | flat | Zero-allocation scalarized stack value struct |
| `enum` | 4 B | Zero-allocation integer-backed enum |
| `own T[]`, `&T[]`, `&mut T[]` | buffer | Owned, shared read-only, or exclusive mutable array buffers |

---

## 3. Concise Syntax: 1-Line `=>`, Pipelines `|>`, Ranges & 3D Loops

```lyntra
# 1-line expression functions
pub fn clamp01(x: f32) -> f32 => clamp(x, 0.0f, 1.0f)

# Functional pipeline operator |>
let toned := raw_hdr |> clamp01 |> aces_tonemap

# Inclusive & exclusive ranges
for i in 0..16 { ... }
for i in 0..=15 { ... }
for i in range(0, 64, 4) { ... }

# Built-in 3D Voxel Section (16x16x16) and Chunk (16x16) loops
for_section (x, y, z) {
    let idx := section_idx(x, y, z)
}
for_chunk (x, z) { ... }
```

---

## 4. First-Class `color` Type

Lyntra treats colors as real typed values — adding two raw colors (`#FF0000 + #00FF00`) is a compile-time error (`E0308`), preventing accidental channel overflow bugs:

```lyntra
const CRIMSON: color = #DC2626
const WATER: color   = #3F76E4CC   # 8-digit RGBA with alpha!
const GOLD: color    = §6          # Official Minecraft §0..§f palette!

let blended: color = color_mix(CRIMSON, WATER, 0.5f)   # Linear-space blend
let shaded: color  = color_shade(CRIMSON, 0.8f)        # Hue-preserving shade
let vivid: color   = color_saturate(CRIMSON, 1.2f)     # Rec.709 saturation
let sky: color     = hsl_to_color(210.0f, 0.8f, 0.55f)
```

---

## 5. Rust-Style Static Safety (Compile-Time Guarantees)

Lyntra's borrow checker catches memory and mutation hazards before generating a single instruction:
- **`E0382` (Use After Move):** Using an `own T[]` buffer after `move x`.
- **`E0384` (Immutable Assignment):** Reassigning a `let x` binding without `mut`.
- **`E0502` (Borrow / Alias Violation):** Writing through `&T[]` or passing the same array as `&mut` twice in one call — which lets the C23 backend emit `restrict` pointers for safe LLVM SIMD auto-vectorization!
- **`E0133` (Unsafe Required):** Calling `ptr_add`, `arena_alloc`, `offheap_alloc`, `raw_load_*`, `raw_store_*`, or `fast_load_*` outside an explicit `unsafe { ... }` block.

---

## 6. Off-Heap `ptr`, 256 KB Scratch Arena & Go `defer`

```lyntra
struct Particle { x: f32, y: f32, z: f32, life: i32 }

pub fn simulate() -> f32 {
    unsafe {
        let mark := arena_mark()
        defer { arena_reset(mark) }   # Guaranteed LIFO cleanup on every return path!
        let p: ptr = arena_alloc(sizeof(Particle))
        raw_store_f32(p, offsetof(Particle, x), 42.0f)
        return raw_load_f32(p, offsetof(Particle, x))
    }
}
```

---

## 7. Dual-Backend Annotations (`@native`, `@simd`, `@unroll`, `@bounds_unchecked`)

Annotate hot loops with `@native @simd @bounds_unchecked @unroll(4)` to compile them into both verified JVM bytecode and Multi-ISA C23 SIMD machine code (`lyntra build kernel.lyn --jni-c` or `--native`).

---

## 8. Editor Integration & LSP

Lyntra ships with a built-in JSON-RPC 2.0 Language Server (`lyntra lsp`) plus official extensions for **VS Code**, **Antigravity IDE**, and **Notepad++** located under `editors/`.
