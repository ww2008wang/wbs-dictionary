#!/bin/bash
# 在 JVM 上验证词库读取层（mmap 打包文件，无需真机、无需 JNI）
set -e
cd "$(dirname "$0")/.."
source scripts/env.sh

KC="$JAVA -cp $TOOLS/kotlin-compiler.jar:$TOOLS/jars/kotlin-stdlib-1.9.24.jar:$TOOLS/jars/annotations-13.0.jar:$TOOLS/jars/trove4j-1.0.20200330.jar org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17"
CP="$ANDROID_JAR"; for j in $TOOLS/jars/*.jar; do CP="$CP:$j"; done

rm -rf build/kout2 build/testmp
$KC -classpath "$CP" -d build/kout2 $(find app/src/main/java -name '*.kt') build/gen/com/wbs/dic/R.java
$KC -classpath "$ANDROID_JAR:build/kout2:$TOOLS/jars/kotlin-stdlib-1.9.24.jar" -d build/testmp tests/TestMain.kt
"$JAVA" -cp "build/testmp:build/kout2:$TOOLS/jars/kotlin-stdlib-1.9.24.jar:$ANDROID_JAR" TestMainKt
