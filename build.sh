#!/usr/bin/env bash
# Build the G70 Background Changer NEMESIS package: the LivePatch (default picture from
# source/background.jpg) and the Background Changer app.
# Output: dist/home-background-<version>.zip
#   BRIGHTNESS=0.38 FOCUS=0.45 ./build.sh   (optional image tuning, see tools/make_backgrounds.py)
set -euo pipefail

ROOT=$(cd "$(dirname "$0")" && pwd)
VERSION=2.4.2
VERSION_CODE=12
CHANGELOG="Separate USB and included pictures; buttons no longer cut off"
IMAGE=${IMAGE:-$ROOT/source/background.jpg}
if [ ! -f "$IMAGE" ]; then
    [ "$IMAGE" = "$ROOT/source/background.jpg" ] || { echo "No such picture: $IMAGE" >&2; exit 1; }
    echo "== no source/background.jpg: drawing the default picture"
    mkdir -p "$ROOT/build"
    IMAGE=$ROOT/build/default-background.jpg
    python3 "$ROOT/tools/make_default_picture.py" "$IMAGE"
fi

NDK=${ANDROID_NDK:-$(ls -d "$HOME"/Android/Sdk/ndk/* | sort -V | tail -1)}
CC=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/armv7a-linux-androideabi21-clang

SDK=${ANDROID_SDK:-$HOME/Android/Sdk}
BT=${BUILD_TOOLS:-$SDK/build-tools/35.0.1}
JAR=$SDK/platforms/android-35/android.jar
JAVAC=(java -m jdk.compiler/com.sun.tools.javac.Main)
KEYSTORE=${HOMEBG_KEYSTORE:-$ROOT/keystore/homebg.jks}
KS_PASS=${HOMEBG_KS_PASS:-homebg}

OUT=$ROOT/build
rm -rf "$OUT/pkg" "$OUT/app"
mkdir -p "$OUT/pkg/bin" "$OUT/pkg/files" "$OUT/pkg/app" "$OUT/pkg/scripts" \
    "$OUT/app/gen" "$OUT/app/classes" "$OUT/app/dex" "$ROOT/dist"

echo "== images"
python3 "$ROOT/tools/make_backgrounds.py" "$IMAGE" "$OUT/images" \
    --brightness "${BRIGHTNESS:-0.38}" --focus "${FOCUS:-0.45}"
cp "$OUT/images/"home_bg*.png "$OUT/images/"home_bg*.webp "$OUT/pkg/files/"
# Pictures that ship with the package, listed first in the app so there is always
# something to choose without a USB drive. files/ is world-readable once installed,
# so the app reads them straight from here - no root, no copy into its cache.
mkdir -p "$OUT/pkg/files/wallpapers"
# Optional: the repository holds no pictures, so a fresh clone builds without any.
shopt -s nullglob
WALLPAPERS=("$ROOT/source/wallpapers/"*.jpg)
shopt -u nullglob
if [ ${#WALLPAPERS[@]} -gt 0 ]; then
    cp "${WALLPAPERS[@]}" "$OUT/pkg/files/wallpapers/"
else
    echo "   no built-in pictures in source/wallpapers (optional)"
fi

echo "== patcher (static ARMv7; real TLS so static Bionic accepts it)"
"$CC" -O2 -Wall -Wextra -Werror -static -s -fno-emulated-tls \
    -o "$OUT/pkg/bin/bgswap" "$ROOT/patcher/bgswap.c"
cp "$ROOT/package/bin/"lp-homebg "$ROOT/package/bin/"hb-apply "$ROOT/package/bin/"hb-usbcopy \
   "$ROOT/package/bin/"hb-restart "$ROOT/package/bin/"hb-ccnc "$OUT/pkg/bin/"
cp "$ROOT/package/scripts/"*.sh "$OUT/pkg/scripts/"

echo "== Background Changer app"
python3 "$ROOT/tools/make_app_icon.py" "$ROOT/app/res"
"$BT/aapt2" compile --dir "$ROOT/app/res" -o "$OUT/app/res.zip"
"$BT/aapt2" link -o "$OUT/app/base.apk" -I "$JAR" \
    --manifest "$ROOT/app/AndroidManifest.xml" \
    --min-sdk-version 19 --target-sdk-version 22 \
    --version-code "$VERSION_CODE" --version-name "$VERSION" \
    --java "$OUT/app/gen" "$OUT/app/res.zip"
mapfile -t SOURCES < <(find "$ROOT/app/src" "$OUT/app/gen" -name '*.java')
"${JAVAC[@]}" -source 8 -target 8 -bootclasspath "$JAR" -Xlint:-options \
    -encoding UTF-8 -d "$OUT/app/classes" "${SOURCES[@]}"
mapfile -t CLASSES < <(find "$OUT/app/classes" -name '*.class')
"$BT/d8" --release --min-api 19 --lib "$JAR" --output "$OUT/app/dex" "${CLASSES[@]}"
python3 - "$OUT/app/base.apk" "$OUT/app/dex/classes.dex" "$OUT/app/unsigned.apk" <<'PY'
import shutil, sys, zipfile
base, dex, out = sys.argv[1:]
shutil.copy(base, out)
with zipfile.ZipFile(out, "a", zipfile.ZIP_DEFLATED) as z:
    z.write(dex, "classes.dex")
PY
"$BT/zipalign" -f -p 4 "$OUT/app/unsigned.apk" "$OUT/app/aligned.apk"
if [ ! -f "$KEYSTORE" ]; then
    echo "== new signing key: $KEYSTORE (keep it: updates must use the same key)"
    mkdir -p "$(dirname "$KEYSTORE")"
    keytool -genkeypair -keystore "$KEYSTORE" -storepass "$KS_PASS" -keypass "$KS_PASS" \
        -alias homebg -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=Background Changer, O=Home Background" >/dev/null
fi
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass "pass:$KS_PASS" --ks-key-alias homebg \
    --min-sdk-version 19 --v4-signing-enabled false \
    --out "$OUT/pkg/app/BackgroundChanger.apk" "$OUT/app/aligned.apk"
"$BT/apksigner" verify --min-sdk-version 19 "$OUT/pkg/app/BackgroundChanger.apk"

echo "== NEMESIS package"
sed -e "s/@VERSION@/$VERSION/" -e "s/@CHANGELOG@/$CHANGELOG/" \
    "$ROOT/package/NEMESIS.data.in" > "$OUT/pkg/NEMESIS.data"
python3 - "$OUT/pkg" "$ROOT/dist/home-background-$VERSION.zip" <<'PY'
import os, re, sys, zipfile
src, out = sys.argv[1:]
data = open(os.path.join(src, "NEMESIS.data"), encoding="utf-8").read()
for key, limit in {"short-desc": 64, "detailed-desc": 256, "changelog": 64}.items():
    m = re.search(r'^%s="?(.*?)"?$' % re.escape(key), data, re.M)
    assert m and len(m.group(1)) <= limit, "%s too long or missing" % key
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
    for base, _, files in os.walk(src):
        for name in sorted(files):
            path = os.path.join(base, name)
            arc = os.path.relpath(path, src)
            info = zipfile.ZipInfo.from_file(path, arc)
            if arc.startswith(("bin/", "scripts/")):
                info.external_attr = 0o100755 << 16
            with open(path, "rb") as f:
                z.writestr(info, f.read(), zipfile.ZIP_DEFLATED)
print(out)
PY
