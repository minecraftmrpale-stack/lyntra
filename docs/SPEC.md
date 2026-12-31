# Lyntra 1.1 Language Specification

## 1. File Extensions & Encoding
- Source files use UTF-8 encoding with `.lyn` (primary) or `.lyntra` extension.
- Comments: `# ...` (disambiguated from 6/8-digit `#RRGGBB`/`#RRGGBBAA` color literals), `// ...`, and `/* ... */`.
- String literals: `"..."` or `'...'` with `\n`, `\r`, `\t`, `\\`, `\"`, `\'` escapes.

## 2. Module System
- Optional header: `module a.b.ClassName` (alias: `package a.b.ClassName`).
- If omitted, the compiler derives a PascalCase module class name from the source filename.

## 3. Natural Spoken-English Equivalence Table (`Lyntra 1.1`)
Every Natural-English keyword or phrase desugars deterministically during lexing/parsing to the exact same typed AST node as its systems counterpart (zero runtime cost):

| Spoken English (`1.1`) | Systems Form (`1.0` / `1.1`) | Semantics |
| :--- | :--- | :--- |
| `public define f(...) gives T` | `pub fn f(...) -> T` | Static function declaration |
| `constant K be expr` | `const K: T = expr` | Compile-time / `<clinit>` constant |
| `record S { ... }` / `choice E { ... }` | `struct S { ... }` / `enum E { ... }` | Zero-alloc value struct / int-backed enum |
| `var x be expr` / `let mutable x be expr` | `let mut x = expr` | Mutable local variable |
| `readonly T[]` / `writable T[]` / `owned T[]` | `&T[]` / `&mut T[]` / `own T[]` | Rust borrow-checked array buffers |
| `set x to v` / `increase x by v` | `x = v` / `x += v` | Checked assignment (`decrease`, `multiply`, `divide`, `modulo`) |
| `when c then ... otherwise ...` | `if c => ... else ...` | Conditional branching |
| `unless c { ... }` / `until c { ... }` | `if !c { ... }` / `while !c { ... }` | Negated conditional / loop |
| `repeat N times` / `repeat i from a to b by s` | `for _ in 0..N` / `for i in range(...)` | Counted, inclusive (`to`), or exclusive (`below`/`until`) loop |
| `for each voxel (x, y, z) in section` | `for_section (x, y, z)` | YZX cache-ordered 16×16×16 loop |
| `check v { when P then ... otherwise ... }` | `match v { P => ..., _ => ... }` | Pattern matching |
| `a is b` / `a is not b` / `a is at least b` | `a == b` / `a != b` / `a >= b` | Value equality & ordering (`is above`, `is below`, `is at most`, `exceeds`) |
| `x into f(y)` | `x \|> f(y)` | Functional pipeline |
| `say(a, b, ...)` / `show(a, b, ...)` | `println(a, b, ...)` / `print(a, b, ...)` | Variadic console output |
| `byte, short, int, long, float, double, boolean, text, pointer, nothing` | `i8, i16, i32, i64, f32, f64, bool, str, ptr, void` | Primitive types |

## 4. Diagnostic Error Taxonomy
| Code | Meaning |
| :--- | :--- |
| `E0001`–`E0099` | Lexical, syntax, arity (`E0061`), and struct completeness (`E0063`) errors |
| `E0133` | Unsafe operation (`ptr`/`pointer`, `arena_*`, `offheap_*`, `raw_*`, `fast_*`) outside `unsafe` / `lowlevel` |
| `E0268` | `break`/`stop` or `continue`/`skip` outside a loop |
| `E0308` | Static type mismatch (including strong `color` isolation & disallowing invalid `<`/`+` on `text`/`bool`/`color`) |
| `E0382` | Use of moved owned value (`own`/`owned T[]` after `move`/`transfer`) |
| `E0384` | Assignment to immutable binding (`let` without `mut`/`mutable` or `var`) |
| `E0412` / `E0425` / `E0428` | Unknown type, undefined identifier, or duplicate symbol in scope |
| `E0502` | Borrow or mutable-aliasing violation (`readonly`/`&T[]` mutation or overlapping `writable`/`&mut T[]`) |

## 5. Memory Layout & ABI Guarantees
- `struct` / `record` fields are naturally aligned (`1, 2, 4, 8` bytes) with deterministic `sizeof(S)` and `offsetof(S, f)` across JVM off-heap `ptr` operations and ISO C23 `typedef struct`.
- `color` values are 32-bit little-endian packed ABGR (`R | (G << 8) | (B << 16) | (A << 24)`).
- JVM Backend targets ClassFile version `V1_8` (Java 8..25) passing strict `-Xverify:all`, with `@hot_c2` direct C2 emission and `< 96`-element Smart Tiered Native Dispatch.
- Native Backend targets ISO C23 (`-std=c23 -O3`) with UB-free bit shifts and `restrict` qualifiers derived from verified non-aliasing Rust borrows.
