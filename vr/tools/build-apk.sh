#!/bin/bash
# Build do APK sem Gradle: clang do NDK + aapt2 + zipalign + apksigner.
# Requer: ~/workspace/android-sdk (platforms/android-34, build-tools/34.0.0, ndk),
# ~/workspace/jdk17 (keytool/apksigner). Sem custos nem licencas.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_HOME:-$HOME/workspace/android-sdk}"
NDK="$SDK/ndk/23.1.7779620"
BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
SYS="$NDK/toolchains/llvm/prebuilt/linux-x86_64/sysroot"
BT="$SDK/build-tools/34.0.0"
export JAVA_HOME="${JAVA_HOME:-$HOME/workspace/jdk17}"
export PATH="$JAVA_HOME/bin:$PATH"
cd "$ROOT"
mkdir -p build/lib/arm64-v8a build/obj signing

# Loader OpenXR (binario oficial do Khronos, nao versionado): baixa se faltar.
if [ ! -f third_party/openxr/lib/arm64-v8a/libopenxr_loader.so ]; then
  echo "Baixando loader OpenXR 1.1.54 do Maven Central..."
  mkdir -p third_party/openxr/lib/arm64-v8a build/loader
  curl -sL -o build/loader/loader.aar \
    https://repo1.maven.org/maven2/org/khronos/openxr/openxr_loader_for_android/1.1.54/openxr_loader_for_android-1.1.54.aar
  (cd build/loader && unzip -o -q loader.aar 'jni/arm64-v8a/libopenxr_loader.so')
  cp build/loader/jni/arm64-v8a/libopenxr_loader.so third_party/openxr/lib/arm64-v8a/
fi

# 1. Codigo nativo (clang-12 direto: os wrappers clang/clang++ deste NDK
#    vieram quebrados na extracao; o binario real funciona com --target).
"$BIN/clang-12" --target=aarch64-linux-android29 --sysroot="$SYS" \
  -std=c++17 -O2 -fPIC -Wall -Wextra -Wno-unused-parameter \
  -Wno-missing-field-initializers -fno-exceptions -fno-rtti \
  -I third_party/openxr/include -I "$NDK/sources/android/native_app_glue" \
  -c app/src/main/cpp/main.cpp -o build/obj/main.o
"$BIN/clang-12" --target=aarch64-linux-android29 --sysroot="$SYS" \
  -O2 -fPIC -c "$NDK/sources/android/native_app_glue/android_native_app_glue.c" \
  -o build/obj/glue.o
"$BIN/clang-12" --target=aarch64-linux-android29 --sysroot="$SYS" \
  -shared build/obj/main.o build/obj/glue.o \
  -L third_party/openxr/lib/arm64-v8a -lopenxr_loader \
  "$SYS/usr/lib/aarch64-linux-android/libc++_static.a" \
  "$SYS/usr/lib/aarch64-linux-android/libc++abi.a" \
  -landroid -llog -lcamera2ndk -lmediandk -lEGL -lGLESv3 -lm -ldl \
  -o build/lib/arm64-v8a/libmain.so
"$BIN/llvm-objcopy" --strip-all build/lib/arm64-v8a/libmain.so
cp third_party/openxr/lib/arm64-v8a/libopenxr_loader.so build/lib/arm64-v8a/

# 2. Manifesto -> APK base
"$BT/aapt2" link -o build/base.apk \
  -I "$SDK/platforms/android-34/android.jar" \
  --manifest app/src/main/AndroidManifest.xml \
  -A app/src/main/assets \
  --min-sdk-version 29 --target-sdk-version 34

# 3. Bibliotecas nativas (sem compressao, alinhadas para mmap)
cp build/base.apk build/unsigned.apk
(cd build && zip -q -0 -r unsigned.apk lib)
"$BT/zipalign" -f -p 4 build/unsigned.apk build/aligned.apk

# 4. Assinatura de prototipo (chave propria, fora de qualquer publicacao).
#    A senha fica em signing/password.txt (nao versionar/publicar).
if [ ! -f signing/prototype.keystore ]; then
  head -c 18 /dev/urandom | base64 | tr -d '\n' > signing/password.txt
  chmod 600 signing/password.txt
  "$JAVA_HOME/bin/keytool" -genkeypair -keystore signing/prototype.keystore \
    -alias roomscaner -keyalg RSA -keysize 2048 -validity 3650 \
    -storepass "$(cat signing/password.txt)" -keypass "$(cat signing/password.txt)" \
    -dname "CN=RoomScaner VR Prototipo, O=RTZD, C=BR" >/dev/null
fi
"$BT/apksigner" sign --ks signing/prototype.keystore \
  --ks-pass "pass:$(cat signing/password.txt)" \
  --key-pass "pass:$(cat signing/password.txt)" \
  --out roomscaner-vr.apk build/aligned.apk
"$BT/apksigner" verify --verbose roomscaner-vr.apk | head -5
ls -la roomscaner-vr.apk
