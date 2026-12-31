# Changelog

## [1.1.0] - 2026-12-31
### Added — Natural Spoken-English Syntax Layer (Zero Runtime Overhead, 100% Backward Compatible)
- **Spoken-English Declarations & Types**:
  - `public define name(...) gives Type` (`returns Type`), `constant NAME be val` (with automatic type inference!), `record` (`struct`), `choice` (`enum`), `var x be val`, `let mutable` / `changeable`, `lowlevel` / `unchecked` (`unsafe`), `cleanup` / `later` (`defer`), `background` / `spawn` (`go`).
  - Human-readable primitive & buffer types: `byte` (`i8`), `short` (`i16`), `int` / `integer` / `number` (`i32`), `long` (`i64`), `float` / `decimal` (`f32`), `double` (`f64`), `boolean` (`bool`), `text` / `string` (`str`), `pointer` / `address` (`ptr`), `colour` (`color`), `nothing` (`void`), `yes` / `no`, plus Rust borrow-checked `readonly T[]` / `shared T[]` (`&T[]`), `writable T[]` (`&mut T[]`), `owned T[]` (`own T[]`), and `transfer` (`move`).
- **Spoken-English Statements, Comparisons, Loops & Pipelines**:
  - Natural mutations on locals, record fields, and arrays: `set x to v`, `increase x by v`, `decrease x by v`, `multiply x by v`, `divide x by v`, `modulo x by v`, and `give back v` (`return`).
  - Natural conditionals & pattern checks: `when ... then ... otherwise when ... otherwise`, `unless cond`, `until cond`, and `check val { when A or B then ... otherwise ... }`.
  - Natural English comparison phrases: `is`, `is equal to`, `equals`, `is not`, `is not equal to`, `isnt`, `does not equal`, `is greater than`, `is more than`, `is above`, `is over`, `exceeds`, `is less than`, `is fewer than`, `is below`, `is under`, `is at least`, `is at most`.
  - Natural counted, ranged & 3D voxel loops: `repeat N times`, `repeat i from a to b [by s]` (inclusive), `repeat i from a below b [by s]` (exclusive), `for each voxel (x, y, z) in section`, `for each column (x, z) in chunk`, and pipeline `into` (`|>`).
- **36 Spoken-English Built-In Function Aliases + Variadic `say(...)` / `println(...)`**:
  - Multi-argument `say(a, b, c, ...)` / `println(...)` and `show(...)` / `write(...)` / `print(...)` across both JVM Bytecode and ISO C23.
  - `mix_colors`, `shade_color`, `saturate_color`, `brightness_of`, `red_of`/`green_of`/`blue_of`/`alpha_of`, `color_from_hsl`, `tonemap_hdr`, `keep_between`, `limit`, `multiply_add`, `blend_numbers`, `smallest`, `largest`, `length_of`, `count_of`, `square_root`, `fast_inv_sqrt`, `round_down`, `absolute`, `choose`, `count_ones`, `trailing_zeros`, `leading_zeros`, `save_arena`, `borrow_arena`, `release_arena`, `null_pointer`, `is_null`.
- **Smart Tiered Dispatcher, `@hot_c2` & 6 New Hardware/Voxel Intrinsics**:
  - `@hot_c2` (`@fast_jvm`) direct HotSpot C2 emission + `< 96`-element Smart Cost-Model Tiered Native Dispatch (zero JNI transition on scalar/micro-batches).
  - Added `morton2d` (`morton_2d`), `morton3d` (`morton_3d`), `wyhash64` (`hash_64`), `swar_flood64` (`flood_bits_64`), `ao_vertex` (`vertex_ao`), and `normal_shade` (`slope_sunlight`).

### Fixed
- Fixed JVM `VerifyError` (`DCMPL` on `String`) and C23 pointer-comparison bug when comparing `text`/`str` values with `==`, `!=`, `is`, or `is not` (now uses value equality `strEquals` / `strcmp`).
- Fixed Java auto-unboxing `Double` cast bug on `const X: f32` fields and added `String` `ConstantValue` + `<clinit>` dynamic constant initialization.
- Fixed top-level `pub const` / `public constant`, `pub struct` / `public record`, and `pub enum` / `public choice` declarations failing with `E0010`.
- Fixed ISO C23 signed left-shift `<<` undefined behavior when shifting into bit 31 / bit 63 by casting via `uint32_t`/`uint64_t` and masking shift widths (`& 31U` / `& 63U`).
- Added missing `%=` modulo-assignment operator and `'...'` single-quoted string literals (matching the VS Code & Notepad++ grammars).
- Fixed `LyntraFormatter` misidentifying `# 8hexdigits_ident` comments as hex color literals and added multi-line `/* ... */` block-comment tracking.
- Fixed `lyntra_print_color` availability in `--jni-c` C23 output and upgraded `LyntraSyntaxHighlighter`, `LyntraLspServer`, and `lyntra-lang-1.1.0.vsix`.

## [1.0.0] - 2026-12-30
### Added
- Initial public release of the Lyntra Dual-Backend JVM + ISO C23 SIMD compiler, CLI, LSP, and VS Code / Antigravity extension.
