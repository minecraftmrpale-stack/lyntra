# Contributing to Lyntra

Contributions are warmly welcome! Lyntra aims to remain fast to build, dependency-light, and empirically verified.

## Development Workflow
1. Fork and clone the repository.
2. Run the full test suite (all JVM bytecode tests execute under `-Xverify:all`):
   ```bash
   ./gradlew test cliJar
   ```
3. Format any `.lyn` examples using `lyntra fmt <file.lyn> --write`.
4. Ensure every new language feature includes unit tests in `src/test/java/org/lyntra/` covering both JVM bytecode and ISO C23 output where applicable.

## Areas Looking for Contributors
- Standard library modules (`std::collections`, `std::io`, `std::net`, `std::math`)
- Generics & traits
- Expanded LSP features (go-to-definition, rename symbol, semantic tokens)
- WebAssembly (WASM) playground backend
- Tree-sitter grammar & JetBrains/Neovim plugins
