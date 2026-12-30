# Lyntra 1.0 Language Specification

## 1. File Extensions & Encoding
- Source files use UTF-8 encoding with `.lyn` (primary) or `.lyntra` extension.
- Comments: `# ...` (disambiguated from 6/8-digit `#RRGGBB`/`#RRGGBBAA` color literals), `// ...`, and `/* ... */`.

## 2. Module System
- Optional header: `module a.b.ClassName` (alias: `package a.b.ClassName`).
- If omitted, the compiler derives a PascalCase module class name from the source filename.

## 3. Diagnostic Error Taxonomy
| Code | Meaning |
| :--- | :--- |
| `E0001`–`E0099` | Lexical, syntax, arity (`E0061`), and struct completeness (`E0063`) errors |
| `E0133` | Unsafe operation (`ptr`, `arena_*`, `offheap_*`, `raw_*`, `fast_*`) outside `unsafe { ... }` |
| `E0268` | `break` or `continue` outside a loop |
| `E0308` | Static type mismatch (including strong `color` isolation) |
| `E0382` | Use of moved owned value (`own T[]`) |
| `E0384` | Assignment to immutable binding (`let` without `mut`) |
| `E0412` / `E0425` / `E0428` | Unknown type, undefined identifier, or duplicate symbol in scope |
| `E0502` | Borrow or mutable-aliasing violation (`&T[]` mutation or overlapping `&mut T[]`) |

## 4. Memory Layout & ABI Guarantees
- `struct` fields are naturally aligned (`1, 2, 4, 8` bytes) with deterministic `sizeof(S)` and `offsetof(S, f)` across both JVM `LyntraRuntime` off-heap `ptr` operations and ISO C23 `typedef struct`.
- `color` values are 32-bit little-endian packed ABGR (`R | (G << 8) | (B << 16) | (A << 24)`), directly compatible with OpenGL/Vulkan vertex color buffers; `color_to_argb` / `argb_to_color` swap R/B in 3 bitwise ops.
- JVM Backend targets ClassFile version `V1_8` (Java 8..25) passing strict bytecode verification (`-Xverify:all`).
- Native Backend targets ISO C23 (`-std=c23 -O3`) with `restrict` qualifiers derived directly from verified non-aliasing Rust borrows.
