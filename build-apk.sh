#!/data/data/com.dsharnessmobile.shell/files/usr/bin/bash
# 时控红外遥控 TimeIR Remote 手动编译链（JDK17 + aapt + d8 + apksigner）
set -e
ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"
H="${HOME:-/data/data/com.dsharnessmobile.shell/files/home}"
P="${PREFIX:-/data/data/com.dsharnessmobile.shell/files/usr}"
export JAVA_HOME="${JAVA_HOME:-$H/jdk/data/data/com.termux/files/usr/lib/jvm/java-17-openjdk}"
AJ="${AJ:-$H/build/android.jar}"
D8="${D8:-$H/build/d8.jar}"
AS="${AS:-$H/build/apksigner.jar}"
AAPT_DIR="${AAPT_DIR:-$H/tmp/aaptx/data/data/com.termux/files/usr}"
AAPT="${AAPT:-$AAPT_DIR/bin/aapt}"
GSON="${GSON:-$ROOT/libs/gson-2.11.0.jar}"
LUAJ="${LUAJ:-$ROOT/libs/luaj-jme-3.0.1.jar}"
export LD_LIBRARY_PATH="$AAPT_DIR/lib:$P/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
VER="${VER:-1.7.2}"
VC="${VC:-28}"
OUT="${OUT:-时控红外遥控-v$VER.apk}"
KS="${KS:-$ROOT/.keystore/standalone.jks}"
KS_PASS="${KS_PASS:?请设置环境变量 KS_PASS 为签名密码（勿写进脚本）}"
mkdir -p build .keystore
TS="$(date +%s)"
for d in classes dex; do [ -d "build/$d" ] && mv "build/$d" "build/${d}_old_$TS"; done
for f in base.apk unsigned.apk srcs.txt cls.txt; do [ -f "build/$f" ] && rm -f "build/$f"; done
mkdir -p build/classes build/dex

echo "[1/5] aapt 打包资源 + 码库 assets (56MB)"
"$AAPT" package -f \
  -M app/src/main/AndroidManifest.xml \
  -S app/src/main/res \
  -A app/src/main/assets \
  -I "$AJ" \
  -F build/base.apk \
  --min-sdk-version 26 --target-sdk-version 36 \
  --version-code "$VC" --version-name "$VER" >/dev/null

echo "[2/5] javac 编译"
find app/src/main/java -name '*.java' > build/srcs.txt
"$JAVA_HOME/bin/javac" -encoding UTF-8 -source 8 -target 8 -nowarn \
  -bootclasspath "$AJ:$H/build/lamstub.jar" \
  -classpath "$GSON:$LUAJ" \
  -d build/classes @build/srcs.txt

echo "[3/5] d8 生成 classes.dex (含 Gson/LuaJ)"
find build/classes -name '*.class' > build/cls.txt
echo "$GSON" >> build/cls.txt
echo "$LUAJ" >> build/cls.txt
"$JAVA_HOME/bin/java" -Xmx1024m -cp "$D8" com.android.tools.r8.D8 --release \
  --min-api 26 --lib "$AJ" --output build/dex @build/cls.txt

echo "[4/5] 重打包 + 对齐"
cp ../MiRemoteEnhance/tools/repack.py tools_repack.py 2>/dev/null || true
python3 tools_repack.py build/base.apk build/unsigned.apk build/dex/classes.dex

echo "[5/5] apksigner 签名"
if [ ! -f "$KS" ]; then
  "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$KS" -alias standalone \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$KS_PASS" -keypass "$KS_PASS" \
    -dname "CN=CHERWIN, OU=MiRemoteStandalone, O=CHERWIN, L=Beijing, ST=Beijing, C=CN" >/dev/null 2>&1
fi
"$JAVA_HOME/bin/java" -jar "$AS" sign --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --min-sdk-version 26 --out "$OUT" build/unsigned.apk
echo "OK: $OUT ($(stat -c%s "$OUT") bytes)"
