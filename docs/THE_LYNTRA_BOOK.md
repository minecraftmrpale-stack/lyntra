# The Lyntra Programming Language Book (v1.1)

Welcome to **Lyntra 1.1** — a high-performance, memory-safe systems, voxel, and natural-English programming language that blends **spoken English readability**, the ergonomics of **Python**, the static ownership safety of **Rust**, the clean concurrency & `defer` of **Go**, and the portability of **Java**, compiling from a single `.lyn` source file to **both Verified Java 8+ JVM Bytecode and Bare-Metal Multi-ISA ISO C23 SIMD**.

---

## 1. Hello, Lyntra 1.1!

Create `hello.lyn` in **Natural Spoken-English style**:

```lyntra
public define main() gives nothing {
    say("Hello, Lyntra 1.1!")
}
```

Or in **compact systems style** (both compile to identical bytecode & C23!):

```lyntra
pub fn main() -> void => println("Hello, Lyntra 1.1!")
```

Run immediately in memory or compile to a native executable:
```bash
lyntra run hello.lyn
lyntra build hello.lyn --native -o hello
```

---

## 2. Spoken-English Types, Constants & Variables

| Spoken English (`1.1`) | Systems Alias | Width | Description |
| :--- | :--- | :--- | :--- |
| `byte`, `short`, `int` (`integer`/`number`), `long` | `i8`, `i16`, `i32`, `i64` | 1–8 B | Signed fixed-width integers |
| `float` (`decimal`), `double` | `f32`, `f64` | 4–8 B | IEEE-754 floating point |
| `boolean` (`yes` / `no`) | `bool` (`true` / `false`) | 1 B | Boolean logic |
| `color` (`colour`) | `color` | 4 B | Strongly-typed 32-bit ABGR (`#RRGGBB`, `#RRGGBBAA`, `§0..§f`) |
| `text` (`string`) | `str` | ref | UTF-8 string (`"..."` or `'...'`, safe `is` value equality) |
| `pointer` (`address`) | `ptr` | 8 B | Raw 64-bit off-heap memory address (`lowlevel` / `unsafe`) |
| `nothing` | `void` | 0 B | Empty return type |
| `record` / `choice` | `struct` / `enum` | flat | Zero-allocation value struct & int-backed enum |
| `owned T[]`, `readonly T[]`, `writable T[]` | `own T[]`, `&T[]`, `&mut T[]` | buffer | Rust borrow-checked array buffers |

### Declaring & Updating Variables

```lyntra
constant MAX_SCORE be 100        # Inferred immutable constant
let title be "Apex"              # Immutable local (reassigning raises E0384)
var score be 10                  # Mutable local

increase score by 25             # score += 25
decrease score by 5              # score -= 5
set score to 80                  # score = 80
```

---

## 3. Natural Comparisons, Conditionals, Loops & Pipelines

```lyntra
when score is at least 80 and title is "Apex" {
    say("Passed with score: ", score)
} otherwise when score is above 50 {
    say("Almost there!")
} otherwise {
    say("Try again")
}

unless game_over then say("Still running!")

# Counted, inclusive ('to'), and exclusive ('below' / 'until') loops
repeat 3 times { say("Ping!") }
repeat i from 1 to 10 { ... }            # 1..=10 (includes 10)
repeat i from 0 below 64 by 4 { ... }    # 0, 4, 8, ..., 60

# 3D 16x16x16 Voxel Section & 2D 16x16 Chunk loops
for each voxel (x, y, z) in section {
    let idx be section_idx(x, y, z)
}

# Functional pipelines with `into` or `|>`
let safe_score be score into keep_between(0, MAX_SCORE)
```

---

## 4. First-Class `color` Type

Adding two raw colors (`#FF0000 + #00FF00`) is a compile-time error (`E0308`), preventing channel overflow bugs:

```lyntra
constant CRIMSON be #DC2626
constant WATER   be #3F76E4CC
constant GOLD    be §6

let blended be mix_colors(CRIMSON, WATER, 0.5f)   # Linear-space blend
let shaded  be shade_color(CRIMSON, 0.8f)         # Hue-preserving shade
let vivid   be saturate_color(CRIMSON, 1.2f)      # Rec.709 saturation
```

---

## 5. Rust Static Safety & Bare-Metal SIMD

```lyntra
@native @simd @bounds_unchecked
public define fma_kernel(gain: float, src: readonly float[], dst: writable float[], n: int) gives nothing {
    repeat i from 0 below n {
        set dst[i] to multiply_add(gain, src[i], dst[i])
    }
}
```

- Passing the same buffer as both `src` and `dst` fails at compile time with **`E0502`**, proving zero aliasing so the ISO C23 backend safely emits `const float *restrict src, float *restrict dst` for AVX-512 / AVX2 / ARM64 NEON vectorization!
- Low-level 256 KB thread-local off-heap scratch arena:
```lyntra
record Vec2 { x: float, y: float }

public define demo() gives float {
    lowlevel {
        let mark be save_arena()
        later { release_arena(mark) }
        let p: pointer be borrow_arena(sizeof(Vec2))
        raw_store_f32(p, offsetof(Vec2, x), 42.0f)
        give back raw_load_f32(p, offsetof(Vec2, x))
    }
}
```
