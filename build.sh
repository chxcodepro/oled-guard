#!/usr/bin/env bash
# 编译 OLED 防烧屏模块（Git Bash 下运行）：不用 Gradle，直接调用 aapt2 / javac / d8 / apksigner。
# 产物：build/OledGuard-<版本>.apk
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
JDK="${JDK_HOME:-/d/project_resource/jdk-21}"
SDK="${ANDROID_SDK:-/d/project_resource/android-sdk}"
BT="$SDK/build-tools/37.0.0"
PLATFORM="$SDK/platforms/android-37/android.jar"
OUT="$ROOT/build"
KS_DIR="$ROOT/keystore"
VERSION_CODE=1
VERSION_NAME="1.0.0"
MIN_SDK=34
TARGET_SDK=34

# 转成 D:/xxx 形式，给 Windows 程序用
w() { cygpath -m "$1"; }

export JAVA_HOME="$(w "$JDK")"
export PATH="$JDK/bin:$PATH"
# 临时文件、JVM 性能数据都留在项目目录里，不写 C 盘
mkdir -p "$OUT/tmp"
export TMP="$(w "$OUT/tmp")"
export TEMP="$TMP"
export JAVA_TOOL_OPTIONS="-XX:-UsePerfData -Djava.io.tmpdir=$TMP -Dfile.encoding=UTF-8 -Duser.language=en -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8"

rm -rf "$OUT/res" "$OUT/gen" "$OUT/classes" "$OUT/stubs" "$OUT/dex" "$OUT"/*.apk "$OUT"/*.jar "$OUT"/*.txt
mkdir -p "$OUT/res" "$OUT/gen" "$OUT/classes" "$OUT/stubs" "$OUT/dex"

echo "[1/6] 编译资源"
"$BT/aapt2.exe" compile --dir "$(w "$ROOT/app/res")" -o "$(w "$OUT/res/res.zip")"
"$BT/aapt2.exe" link -I "$(w "$PLATFORM")" \
    --manifest "$(w "$ROOT/app/AndroidManifest.xml")" \
    -A "$(w "$ROOT/app/assets")" \
    --java "$(w "$OUT/gen")" \
    --min-sdk-version "$MIN_SDK" --target-sdk-version "$TARGET_SDK" \
    --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
    -o "$(w "$OUT/base.apk")" "$(w "$OUT/res/res.zip")"

echo "[2/6] 编译 Xposed API 占位类（只参与编译，不打包）"
find "$ROOT/stubs" -name '*.java' -print0 | while IFS= read -r -d '' f; do w "$f"; done > "$OUT/stubs.txt"
# 用 JDK 自带的 java.* 编译（android.jar 里的 LambdaMetafactory 不完整），android.jar 只放类路径
javac --release 11 -classpath "$(w "$PLATFORM")" -encoding UTF-8 -nowarn \
    -d "$(w "$OUT/stubs")" @"$(w "$OUT/stubs.txt")"
jar cf "$(w "$OUT/stubs.jar")" -C "$(w "$OUT/stubs")" .

echo "[3/6] 编译 Java 源码"
{ find "$ROOT/app/src" -name '*.java' -print0; find "$OUT/gen" -name '*.java' -print0; } \
    | while IFS= read -r -d '' f; do w "$f"; done > "$OUT/sources.txt"
javac --release 11 -classpath "$(w "$PLATFORM");$(w "$OUT/stubs.jar")" \
    -encoding UTF-8 -Xlint:unchecked \
    -d "$(w "$OUT/classes")" @"$(w "$OUT/sources.txt")"
jar cf "$(w "$OUT/classes.jar")" -C "$(w "$OUT/classes")" .

echo "[4/6] 转成 dex"
"$BT/d8.bat" --release --min-api "$MIN_SDK" --lib "$(w "$PLATFORM")" --classpath "$(w "$OUT/stubs.jar")" \
    --output "$(w "$OUT/dex")" "$(w "$OUT/classes.jar")"

echo "[5/6] 打包并对齐"
python -I "$(w "$ROOT/tools/apkadd.py")" "$(w "$OUT/base.apk")" "$(w "$OUT/dex")" "$(w "$OUT/unsigned.apk")"
"$BT/zipalign.exe" -p -f 4 "$(w "$OUT/unsigned.apk")" "$(w "$OUT/aligned.apk")"

echo "[6/6] 签名"
mkdir -p "$KS_DIR"
KS="$KS_DIR/oledguard.jks"
PASS="$KS_DIR/password.txt"
if [ ! -f "$KS" ]; then
    # 首次编译生成签名密钥；密码随机生成并只存在 keystore/password.txt 里。
    # 以后更新模块必须用同一个密钥签名，否则装不上（要先卸载旧版）。
    python -I -c "import secrets;print(secrets.token_urlsafe(24),end='')" > "$PASS"
    keytool -genkeypair -keystore "$(w "$KS")" -storetype PKCS12 -alias oledguard \
        -keyalg RSA -keysize 2048 -validity 36500 -dname "CN=OledGuard" \
        -storepass:file "$(w "$PASS")" -keypass:file "$(w "$PASS")" >/dev/null
fi
APK="$OUT/OledGuard-$VERSION_NAME.apk"
"$BT/apksigner.bat" sign --ks "$(w "$KS")" --ks-key-alias oledguard --ks-pass "file:$(w "$PASS")" \
    --out "$(w "$APK")" "$(w "$OUT/aligned.apk")"
"$BT/apksigner.bat" verify "$(w "$APK")"
rm -f "$OUT/base.apk" "$OUT/unsigned.apk" "$OUT/aligned.apk" "$OUT"/*.idsig
echo "完成：$(w "$APK")"
