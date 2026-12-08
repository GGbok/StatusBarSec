#!/usr/bin/env bash
set -euo pipefail

SDK="${ANDROID_SDK:-/d/androidsdk}"
BT="$SDK/build-tools/29.0.3"
PLATFORM="$SDK/platforms/android-29/android.jar"
OUT="build"
APK_NAME="ClockSec"

cd "$(dirname "$0")"

echo "[1/7] clean"
rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex"

echo "[2/7] javac"
find stub app/src/main/java -name '*.java' > "$OUT/sources.txt"
javac -encoding UTF-8 -source 8 -target 8 -nowarn \
    -classpath "$PLATFORM" \
    -d "$OUT/classes" @"$OUT/sources.txt"

echo "[3/7] d8 (只打包 com/ ，API stub 不进 dex)"
find "$OUT/classes/com" -name '*.class' > "$OUT/classes.txt"
java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 \
    --min-api 29 --release \
    --output "$OUT/dex" @"$OUT/classes.txt"

echo "[4/7] aapt2"
"$BT/aapt2.exe" compile --dir app/src/main/res -o "$OUT/res.zip"
"$BT/aapt2.exe" link \
    -o "$OUT/base.apk" \
    -I "$PLATFORM" \
    -R "$OUT/res.zip" \
    --auto-add-overlay \
    --manifest app/src/main/AndroidManifest.xml \
    --min-sdk-version 29 --target-sdk-version 29 \
    --version-code 1 --version-name 1.0

echo "[5/7] 注入 dex 与 META-INF/xposed"
python - "$OUT" "$APK_NAME" <<'PY'
import sys, zipfile, os
out, name = sys.argv[1], sys.argv[2]
src = os.path.join(out, 'base.apk')
dst = os.path.join(out, name + '.unsigned.apk')
extra = [(os.path.join(out, 'dex', 'classes.dex'), 'classes.dex')]
root = 'app/src/main/resources'
for dp, _, fs in os.walk(root):
    for f in fs:
        p = os.path.join(dp, f)
        extra.append((p, os.path.relpath(p, root)))
with zipfile.ZipFile(src) as zin, zipfile.ZipFile(dst, 'w', zipfile.ZIP_DEFLATED) as zout:
    for it in zin.infolist():
        zout.writestr(it, zin.read(it.filename))
    for p, arc in extra:
        zout.write(p, arc)
print('wrote', dst)
PY

echo "[6/7] zipalign"
"$BT/zipalign.exe" -f -p 4 "$OUT/$APK_NAME.unsigned.apk" "$OUT/$APK_NAME.aligned.apk"

echo "[7/7] sign"
KS="$OUT/debug.keystore"
if [ ! -f "$KS" ]; then
    keytool -genkeypair -v -keystore "$KS" -storepass android -keypass android \
        -alias clocksec -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=ClockSec, OU=mod, O=seagull, L=CN, S=CN, C=CN" >/dev/null 2>&1
fi
"$BT/apksigner.bat" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
    --out "$OUT/$APK_NAME.apk" "$OUT/$APK_NAME.aligned.apk" || \
java -jar "$BT/lib/apksigner.jar" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
    --out "$OUT/$APK_NAME.apk" "$OUT/$APK_NAME.aligned.apk"

echo "OK -> $OUT/$APK_NAME.apk"
ls -lh "$OUT/$APK_NAME.apk"
