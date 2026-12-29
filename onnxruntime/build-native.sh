#!/usr/bin/env bash
# Builds ONNX Runtime's Android libraries from the third_party/onnxruntime submodule, WITHOUT the
# telemetry Microsoft's own builds have had since 1.29.0, and with only what the app's OCR models
# need. Gradle runs this by itself (see build.gradle.kts); there's no need to call it by hand.
#
# usage: build-native.sh <sdk dir> <ndk dir> <cmake bin dir> <work dir> <output dir> <abi>...
set -euo pipefail

sdk=$1 ndk=$2 cmake_bin=$3 work=$4 out=$5
shift 5

here=$(cd "$(dirname "$0")" && pwd)
root=$(dirname "$here")
src=$root/third_party/onnxruntime

if [ ! -f "$src/tools/ci_build/build.py" ]; then
    echo "third_party/onnxruntime is empty. Fetch it with: git submodule update --init --depth 1" >&2
    exit 1
fi

export ANDROID_HOME=$sdk ANDROID_NDK_HOME=$ndk
export PATH=$cmake_bin:$PATH PYTHONDONTWRITEBYTECODE=1

# Error messages in the library name their source files. Without this they'd have the full path on the
# machine that built it, which gives away the user name and makes every machine's build different.
mkdir -p "$work"
work=$(cd "$work" && pwd -P)
paths="-ffile-prefix-map=$root/= -ffile-prefix-map=$work/="
export CFLAGS=$paths CXXFLAGS=$paths

# One compiler per core, but no more than there's memory for at 1 GB each: a desktop with a browser
# and Android Studio open otherwise runs out part way. 3 GB is left for Gradle, which works alongside.
jobs=$(getconf _NPROCESSORS_ONLN)
if [ -r /proc/meminfo ]; then
    room=$(awk '/^MemAvailable:/ { print int($2 / 1048576) - 3 }' /proc/meminfo)
    [ "$room" -ge 1 ] || room=1
    [ "$jobs" -le "$room" ] || jobs=$room
fi

# Reading the operator list needs this one Python package; kept in the work folder, not installed.
if ! python3 -c 'import flatbuffers' 2>/dev/null; then
    python3 -m pip install --quiet --disable-pip-version-check --no-deps --target "$work/python" flatbuffers==26.12.11
    export PYTHONPATH=$work/python${PYTHONPATH:+:$PYTHONPATH}
fi

# The Java side is compiled by Gradle, but the C half of it needs headers made from it. Upstream's
# --build_java would do both, through two more Gradle builds that need an older JDK.
java=$src/java/src/main
rm -rf "$work/headers" "$work/classes"
mkdir -p "$work/headers" "$work/classes"
find "$java/java" "$java/android" -name '*.java' ! -name module-info.java -print0 |
    xargs -0 "${JAVA_HOME:+$JAVA_HOME/bin/}javac" -nowarn -d "$work/classes" -h "$work/headers"
toolchain=$(echo "$ndk"/toolchains/llvm/prebuilt/*/bin)

for abi in "$@"; do
    echo "Building ONNX Runtime for $abi"
    python3 "$src/tools/ci_build/build.py" \
        --build_dir "$work/$abi" \
        --config MinSizeRel \
        --update --build --skip_tests --skip_submodule_sync --parallel "$jobs" \
        --cmake_path "$cmake_bin/cmake" \
        --cmake_generator Ninja \
        --android --android_abi "$abi" --android_api 26 \
        --android_sdk_path "$sdk" --android_ndk_path "$ndk" \
        --build_shared_lib --targets onnxruntime \
        --no_telemetry \
        --minimal_build --disable_ml_ops \
        --include_ops_by_config "$here/required_operators.config" \
        --enable_reduced_operator_type_support

    libs=$work/$abi/MinSizeRel
    # The switch above is the whole reason for building this ourselves, so make sure it took.
    if grep -qaE 'events\.data\.microsoft\.com|OneCollector' "$libs/libonnxruntime.so"; then
        echo "The $abi library still has telemetry in it, stopping." >&2
        exit 1
    fi

    case $abi in
        arm64-v8a) target=aarch64-linux-android26 ;;
        armeabi-v7a) target=armv7a-linux-androideabi26 ;;
        x86) target=i686-linux-android26 ;;
        x86_64) target=x86_64-linux-android26 ;;
        *) echo "Unknown phone type $abi" >&2; exit 1 ;;
    esac
    if grep -qaF -e "$root/" -e "$work/" "$libs/libonnxruntime.so"; then
        echo "The $abi library has this machine's paths in it, stopping." >&2
        exit 1
    fi
    mkdir -p "$out/$abi"
    "$toolchain/llvm-strip" --strip-unneeded -o "$out/$abi/libonnxruntime.so" "$libs/libonnxruntime.so"
    # 16 KB pages, which Android 15 phones can have and Play asks for.
    "$toolchain/clang" --target=$target -std=c11 $paths -Os -fPIC -shared -s \
        -ffunction-sections -fdata-sections -Wl,--gc-sections -Wl,-z,max-page-size=16384 -Wl,--no-undefined \
        -Wl,-soname,libonnxruntime4j_jni.so \
        -I"$src/include" -I"$src/include/onnxruntime/core/session" -I"$src/orttraining/orttraining/training_api/include" -I"$work/headers" -I"$libs" \
        "$java"/native/*.c -L"$out/$abi" -lonnxruntime -llog \
        -o "$out/$abi/libonnxruntime4j_jni.so"
done
