#!/bin/bash
# wbs dic APK 构建：aapt2 -> kotlinc -> d8 -> 组装 -> zipalign -> apksigner
# 词库 dict.bin 以 STORED（不压缩）方式打包，应用可直接 mmap，不需要复制到私有目录。
set -e
cd "$(dirname "$0")/.."
ROOT_ABS=$(pwd)
source scripts/env.sh

B=build
KS=keys/ecdict.keystore
AAPT2="LD_LIBRARY_PATH=$TOOLS/native/lib $TOOLS/native/bin/aapt2"
mkdir -p keys dist
rm -rf $B
mkdir -p $B/kout $B/dex $B/gen $B/rout $B/assets_stage/assets

echo "== [1/5] aapt2 compile + link"
eval "$AAPT2 compile --dir app/src/main/res -o $B/res.zip"
eval "$AAPT2 link -o $B/base.apk -I '$ANDROID_JAR' \
  --manifest app/src/main/AndroidManifest.xml --java $B/gen $B/res.zip"
test -f $B/gen/com/wbs/dic/R.java

echo "== [2/5] R.java + Kotlin"
"$JAVAC" -nowarn -source 17 -target 17 -d $B/rout $B/gen/com/wbs/dic/R.java 2>&1 | head -5
CP="$ANDROID_JAR:$B/rout:$TOOLS/jars/kotlin-stdlib-1.9.24.jar:$TOOLS/jars/annotations-13.0.jar"
"$JAVA" -cp "$TOOLS/kotlin-compiler.jar:$TOOLS/jars/kotlin-stdlib-1.9.24.jar:$TOOLS/jars/annotations-13.0.jar:$TOOLS/jars/trove4j-1.0.20200330.jar" \
  org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -jvm-target 17 \
  -classpath "$CP" -d $B/kout \
  $(find app/src/main/java -name '*.kt') 2>&1 | grep -vE '^warning:' || true
test -d $B/kout/com || { echo "KOTLIN FAILED"; exit 1; }
echo "kotlin classes: $(find $B/kout -name '*.class' | wc -l)"

echo "== [3/5] dex (d8)"
"$JAVA" -cp "$D8_JAR" com.android.tools.r8.D8 --release --min-api 21 \
  --lib "$ANDROID_JAR" --output $B/dex \
  $(find $B/kout -name '*.class') $(find $B/rout -name '*.class') \
  $TOOLS/jars/kotlin-stdlib-1.9.24.jar 2>&1 | tail -3
ls $B/dex

echo "== [4/5] 组装 APK（词库 STORED，可直接 mmap）"
cp $B/base.apk $B/stage.apk
( cd $B/dex && zip -q -X ../stage.apk *.dex )
cp app/src/main/assets/dict.bin $B/assets_stage/assets/dict.bin
( cd $B/assets_stage && zip -q -X -0 "$ROOT_ABS/$B/stage.apk" assets/dict.bin )
unzip -lv $B/stage.apk | grep -E 'assets/|classes.dex'

echo "== [5/5] align + sign（固定 keystore，保证可覆盖升级）"
if [ ! -f $KS ]; then
  "$KEYTOOL" -genkeypair -keystore $KS -alias ecdict -keyalg RSA -keysize 2048 \
    -validity 10000 -storepass ecdict123 -keypass ecdict123 \
    -dname "CN=ECDICT Dev, OU=App, O=OpenSource, C=CN" >/dev/null 2>&1
fi
$ENGINE/extensions/android-buildtools/bin/zipalign -f -p 4 $B/stage.apk $B/aligned.apk
$APKSIGNER sign --ks $KS --ks-pass pass:ecdict123 --key-pass pass:ecdict123 \
  --out dist/wbs-dic.apk $B/aligned.apk
$APKSIGNER verify dist/wbs-dic.apk
cp dist/wbs-dic.apk dist/wbs-dic-$(date +%Y%m%d).apk 2>/dev/null || true
cp dist/wbs-dic.apk "$HOME/wbs-dic.apk" 2>/dev/null || true
cp dist/wbs-dic.apk /sdcard/Download/wbs-dic.apk 2>/dev/null && \
  echo "已同步到 /sdcard/Download/wbs-dic.apk" || echo "（下载目录不可写）"
ls -la dist/
echo "BUILD OK"
