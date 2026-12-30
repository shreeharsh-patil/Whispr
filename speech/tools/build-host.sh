#!/usr/bin/env bash
# Builds the engine for this PC (gcc + a JDK), so the JVM unit tests can run real models without a device.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${JAVA_HOME:?set JAVA_HOME to a JDK}"
JDK="$JAVA_HOME"; command -v cygpath >/dev/null && JDK="$(cygpath -u "$JAVA_HOME")"
OUT=build/host; mkdir -p "$OUT/obj"
case "$(uname -s)" in MINGW*|MSYS*) MD=win32; LIB=whispr_engine.dll; PIC=;; Darwin) MD=darwin; LIB=libwhispr_engine.dylib; PIC=-fPIC;; *) MD=linux; LIB=libwhispr_engine.so; PIC=-fPIC;; esac
FLAGS="-std=gnu11 -O3 -Wall -Wextra -Wno-psabi -Wno-format-truncation -fno-math-errno -fno-trapping-math -ffp-contract=fast $PIC"
X86=; [ "$(uname -m)" = x86_64 ] && X86=-DBL_HAVE_AVX2
for f in jni asr encoder decoder gemm memory pool tzf fbank vad lid mt; do
  gcc $FLAGS $X86 -I"$JDK/include" -I"$JDK/include/$MD" -c src/main/cpp/$f.c -o "$OUT/obj/$f.o"
done
[ -n "$X86" ] && gcc $FLAGS -mavx2 -mfma -c src/main/cpp/kernel_avx2.c -o "$OUT/obj/kernel_avx2.o"
gcc -shared -static-libgcc "$OUT"/obj/*.o -o "$OUT/$LIB" -Wl,-Bstatic -lpthread -Wl,-Bdynamic -lm
echo "built $OUT/$LIB"
