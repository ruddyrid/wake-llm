#!/usr/bin/env bash
# Manual APK build for Wake LLM (no Gradle daemon).
#
# Why this exists: Gradle cannot run on this VM. Its daemon communicates over
# raw TCP loopback, which the VM's network sandbox intercepts (the daemon
# starts and listens, but the client always fails with
# "Could not receive a message from the daemon"), and the launcher-JVM reuse
# path never triggers despite byte-identical JVM arguments. On any normal
# machine, `./gradlew assembleDebug` is the supported build; this script
# reproduces what AGP does for a debug build using aapt2 + kotlinc + d8.
#
# Prerequisites (all already on this VM):
#   - Android SDK: ~/android-sdk (platform-34, build-tools 34.0.0)
#   - Kotlin compiler: ~/kotlin-dl/kotlinc (2.0.21)
#   - Dependencies: build-tools/deps/ (see build-tools/resolve_deps.py)
#   - JDK 17 at ~/jdk17
#
# Output: wake-llm-debug.apk in the project root.
set -euo pipefail

PROJECT="$(cd "$(dirname "$0")/.." && pwd)"
ANDROID_HOME="${ANDROID_HOME:-/home/hatch/android-sdk}"
BUILD_TOOLS="$ANDROID_HOME/build-tools/35.0.0"
# 35.0.0 (R8 8.5.x) is required: build-tools 34's R8 8.2.2 cannot parse the
# Kotlin 2.0 metadata that kotlinc 2.0.21 writes ("malformed kotlin.Metadata").
PLATFORM="$ANDROID_HOME/platforms/android-34/android.jar"
KOTLINC="${KOTLINC:-/home/hatch/kotlin-dl/kotlinc/bin/kotlinc}"
export JAVA_HOME="${JAVA_HOME:-/home/hatch/jdk17}"
# d8/zipalign/apksigner are shell scripts that invoke `java` from PATH.
export PATH="$JAVA_HOME/bin:$PATH"

BUILD="$PROJECT/build-manual"
DEPS="$PROJECT/build-tools/deps"
AAPT2="$BUILD_TOOLS/aapt2"
D8="$BUILD_TOOLS/d8"
ZIPALIGN="$BUILD_TOOLS/zipalign"
APKSIGNER="$BUILD_TOOLS/apksigner"
KEYTOOL="$JAVA_HOME/bin/keytool"

rm -rf "$BUILD"
mkdir -p "$BUILD/aar" "$BUILD/res" "$BUILD/gen" "$BUILD/classes" "$BUILD/dex"

# ---------------------------------------------------------------- AARs ----
# Unzip every AAR: classes.jar (+ nested libs/*.jar) for compile/dex,
# res/ for aapt2, AndroidManifest.xml package name for --extra-packages.
EXTRA_PACKAGES=()
RES_ZIPS=()
CLASSPATH_JARS=()

for aar in "$DEPS"/*.aar; do
    name="$(basename "$aar" .aar)"
    dir="$BUILD/aar/$name"
    mkdir -p "$dir"
    unzip -q -o "$aar" -d "$dir"
    if [ -f "$dir/classes.jar" ]; then
        CLASSPATH_JARS+=("$dir/classes.jar")
    fi
    for lib in "$dir"/libs/*.jar; do
        [ -f "$lib" ] && CLASSPATH_JARS+=("$lib")
    done
    if [ -d "$dir/res" ]; then
        "$AAPT2" compile --dir "$dir/res" -o "$BUILD/res/$name.zip" 2>/dev/null
        RES_ZIPS+=("$BUILD/res/$name.zip")
        # NOTE: the package MUST be added here, in the same branch as the
        # -R file. aapt2 pairs each -R archive with the Nth --extra-packages
        # entry positionally; adding packages for res-less AARs shifts every
        # later pairing and breaks cross-AAR attribute resolution.
        pkg="$(python3 -c "
import sys, xml.etree.ElementTree as ET
t = ET.parse('$dir/AndroidManifest.xml')
print(t.getroot().get('package'))
" 2>/dev/null || true)"
        if [ -n "$pkg" ] && [ "$pkg" != "None" ]; then
            EXTRA_PACKAGES+=("$pkg")
        fi
    fi
done

# Plain JAR dependencies (sshj, eddsa, bouncycastle, coroutines, ...).
# Skip the kotlin-stdlib / org.jetbrains annotations jars from deps/: the
# kotlinc distribution provides those (2.0.21), and duplicate classes in the
# d8 input fail the dex step.
for jar in "$DEPS"/*.jar; do
    base="$(basename "$jar")"
    case "$base" in
        kotlin-stdlib*.jar|annotations-*.jar) continue ;;
    esac
    CLASSPATH_JARS+=("$jar")
done
# Kotlin stdlib from the kotlinc distribution (matches Kotlin 2.0.21).
for jar in "$KOTLINC"/../../kotlinc/lib/kotlin-stdlib.jar \
           "$KOTLINC"/../../kotlinc/lib/kotlin-stdlib-jdk7.jar \
           "$KOTLINC"/../../kotlinc/lib/kotlin-stdlib-jdk8.jar \
           "$KOTLINC"/../../kotlinc/lib/annotations-13.0.jar; do
    [ -f "$jar" ] && CLASSPATH_JARS+=("$jar")
done

CP="$(IFS=:; echo "${CLASSPATH_JARS[*]}"):$PLATFORM"

# ------------------------------------------------------------- resources --
"$AAPT2" compile --dir "$PROJECT/app/src/main/res" -o "$BUILD/res/app.zip"

# AGP takes the package from the `namespace` in build.gradle.kts, so the
# source manifest has no package attribute; aapt2 link needs one. Inject it
# into a build-time copy only, leaving the source manifest AGP-clean.
sed 's|<manifest xmlns:android="http://schemas.android.com/apk/res/android">|<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.tealsunltd.wakellm">|' \
    "$PROJECT/app/src/main/AndroidManifest.xml" > "$BUILD/AndroidManifest.xml"

LINK_ARGS=(
    -I "$PLATFORM"
    --manifest "$BUILD/AndroidManifest.xml"
    -o "$BUILD/app-unsigned.apk"
    --java "$BUILD/gen"
    -R "$BUILD/res/app.zip"
    --auto-add-overlay
    --min-sdk-version 26
    --target-sdk-version 34
    --version-code 1
    --version-name 1.0.0
)
for z in "${RES_ZIPS[@]}"; do LINK_ARGS+=(-R "$z"); done
for p in "${EXTRA_PACKAGES[@]}"; do LINK_ARGS+=(--extra-packages "$p"); done

"$AAPT2" link "${LINK_ARGS[@]}"

# -------------------------------------------------------------- compile ---
# Kotlin sources. The R.java files are passed too: kotlinc uses Java sources
# for symbol resolution (R.* constants get inlined) but does not emit their
# .class files, so R.java is also compiled with javac below.
mapfile -t KT_SOURCES < <(find "$PROJECT/app/src/main/java" -name '*.kt' | sort)
mapfile -t R_JAVA < <(find "$BUILD/gen" -name '*.java' | sort)
"$KOTLINC" -cp "$CP" -d "$BUILD/classes" -jvm-target 17 -nowarn \
    "${KT_SOURCES[@]}" "${R_JAVA[@]}"

# Generated R.java files (aapt2 link output) via javac.
mkdir -p "$BUILD/classes-java"
"$JAVA_HOME/bin/javac" -encoding UTF-8 -cp "$CP" -d "$BUILD/classes-java" "${R_JAVA[@]}"

# d8 rejects bare class directories ("Unsupported source file type"), so jar
# the compiled classes first.
"$JAVA_HOME/bin/jar" cf "$BUILD/app-classes.jar" -C "$BUILD/classes" . -C "$BUILD/classes-java" .

# ------------------------------------------------------------------- dex --
"$D8" --lib "$PLATFORM" --min-api 26 --output "$BUILD/dex" \
    "$BUILD/app-classes.jar" "${CLASSPATH_JARS[@]}"

# --------------------------------------------------------------- package --
cd "$BUILD/dex"
zip -q -r "$BUILD/app-unsigned.apk" classes*.dex
cd "$BUILD"

# ------------------------------------------------------------ align/sign --
"$ZIPALIGN" -f -p 4 app-unsigned.apk app-aligned.apk

# The debug keystore lives in the project root (NOT in $BUILD, which this
# script wipes every run): rebuilds must keep the same signing key, or an
# updated APK will not install over the previous one.
KEYSTORE="$PROJECT/debug.keystore"
if [ ! -f "$KEYSTORE" ]; then
    "$KEYTOOL" -genkeypair -keystore "$KEYSTORE" -alias androiddebugkey \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass android -keypass android \
        -dname "CN=Android Debug,O=Android,C=US" -noprompt
fi
"$APKSIGNER" sign --ks "$KEYSTORE" --ks-pass pass:android \
    --key-pass pass:android --out "$PROJECT/wake-llm-debug.apk" app-aligned.apk

echo "Built: $PROJECT/wake-llm-debug.apk"
ls -la "$PROJECT/wake-llm-debug.apk"
