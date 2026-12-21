#!/usr/bin/env bash
# Verifies that every `external fun native*` declared in WBoardRust.kt
# has a matching JNI export in each built libwboard_core.so (and vice
# versa). A drift here would only surface as an UnsatisfiedLinkError
# crash on user devices, so CI fails instead.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
KOTLIN="$ROOT/app/src/main/java/com/wboard/ime/bridge/WBoardRust.kt"

NM="${LLVM_NM:-}"
if [ -z "$NM" ] && [ -n "${ANDROID_NDK_HOME:-}" ]; then
  NM="$(find "$ANDROID_NDK_HOME" -name llvm-nm -type f 2>/dev/null | head -1)"
fi
[ -n "$NM" ] || NM=nm

KOTLIN_SYMBOLS="$(mktemp)"
EXPECTED_SYMBOLS="$(mktemp)"
trap 'rm -f "$KOTLIN_SYMBOLS" "$EXPECTED_SYMBOLS"' EXIT

grep -o 'external fun native[A-Za-z]*' "$KOTLIN" \
  | sed 's/external fun native/Java_com_wboard_ime_bridge_WBoardRust_native/' \
  | sort -u > "$KOTLIN_SYMBOLS"

count="$(wc -l < "$KOTLIN_SYMBOLS" | tr -d ' ')"
if [ "$count" -eq 0 ]; then
  echo "ERROR: no external fun declarations found in $KOTLIN" >&2
  exit 1
fi

found=0
status=0
while IFS= read -r so; do
  found=1
  "$NM" -D --defined-only "$so" | awk '{print $NF}' | grep '^Java_' | sort -u > "$EXPECTED_SYMBOLS" || true
  if ! diff -u "$KOTLIN_SYMBOLS" "$EXPECTED_SYMBOLS"; then
    echo "ERROR: JNI symbol mismatch in $so" >&2
    status=1
  fi
done <<EOF
$(find "$ROOT/app/src/main/jniLibs" -name 'libwboard_core.so' | sort)
EOF

if [ "$found" -eq 0 ]; then
  echo "ERROR: no libwboard_core.so found under app/src/main/jniLibs (build the Rust core first)" >&2
  exit 1
fi

if [ "$status" -eq 0 ]; then
  echo "JNI symbols OK: $count Kotlin externals match all libwboard_core.so exports."
fi
exit "$status"
