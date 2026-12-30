package org.lyntra.compiler;

/**
 * Structured compiler diagnostic for the Lyntra 1.0 Programming Language.
 * Error codes mirror Rust's crisp static diagnostic taxonomy:
 *  - E0001..E0099: Lexical / Syntax errors
 *  - E0308: Type mismatch
 *  - E0382: Use of moved value (Rust ownership violation)
 *  - E0384: Cannot assign twice to immutable binding (Rust mutability violation)
 *  - E0502: Borrow violation (mutating shared &T[] borrow or aliasing &mut T[])
 */
public final class LyntraCompileException extends RuntimeException {
    public final String errorCode;
    public final String fileName;
    public final int line;
    public final int col;

    public LyntraCompileException(String errorCode, String fileName, int line, int col, String message) {
        super("error[" + errorCode + "] at " + fileName + ":" + line + ":" + col + ": " + message);
        this.errorCode = errorCode;
        this.fileName = fileName;
        this.line = line;
        this.col = col;
    }
}
