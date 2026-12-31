#!/usr/bin/env sh
set -e
REPO_ROOT="$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)"
INSTALL_DIR="$HOME/.lyntra"
mkdir -p "$INSTALL_DIR"
cp "$REPO_ROOT/build/libs/lyntra-cli-1.1.0.jar" "$INSTALL_DIR/lyntra-cli-1.1.0.jar"
cp "$REPO_ROOT/bin/lyntra" "$INSTALL_DIR/lyntra"
chmod +x "$INSTALL_DIR/lyntra"
echo "[Lyntra 1.1.0] Installed to $INSTALL_DIR"
echo "Add to your shell profile: export PATH=\"\$HOME/.lyntra:\$PATH\""
