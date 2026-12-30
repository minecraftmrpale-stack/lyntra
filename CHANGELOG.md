# Changelog

## [1.0.0] - 2026-12-30
### Added
- **Lyntra 1.0 Dual-Backend Compiler (`org.lyntra.compiler`)**:
  - Lexer, recursive-descent parser, static type checker, and Rust-style ownership/borrow checker (`E0133`, `E0308`, `E0382`, `E0384`, `E0502`).
  - **Backend 1:** Verified Java 8+ (`V1_8`) JVM bytecode emitter with zero-allocation scalarized `struct`s, `@unroll(N)`, `@bounds_unchecked`, Go `defer` LIFO cleanup, and `go` ForkJoinPool spawning.
  - **Backend 2:** ISO C23 Multi-ISA SIMD emitter (`--c`, `--jni-c`, `--native`) supporting AVX-512, AVX2+FMA3, SSE2, and ARM64 NEON, plus standalone native executable compilation.
- **First-Class `color` Primitive & Voxel/Rendering Intrinsics**:
  - Native `#RRGGBB`, `#RRGGBBAA`, and Minecraft `§0..§f` literals with linear-space `color_mix`, `color_shade`, `color_saturate`, `hsl_to_color`, `aces_tonemap`, `smoothstep`, `srgb_to_linear`, `linear_to_srgb`, `pack_blockpos`, `for_section`, and `for_chunk`.
- **Cargo-Style CLI (`lyntra`)**: `new`, `run`, `build`, `check`, `fmt`, `highlight`, `lsp`, `version`.
- **Built-in Language Server Protocol (`lyntra lsp`)**: Real-time diagnostics, hover docs, and autocomplete over JSON-RPC 2.0 stdio.
- **Editor & OS Ecosystem**: Official VS Code / Antigravity extension (`lyntra-lang-1.0.0.vsix`), Notepad++ UDL, Windows/Unix installers, and transparent Crimson Hexagon **L** SVG/PNG/ICO brand kit.
