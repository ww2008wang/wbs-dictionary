# 构建环境路径（本机 Termux/bionic 工具链）
export ENGINE=/data/user/0/app.dsh.mobile/files/engine
export TOOLS=/data/user/0/app.dsh.mobile/files/dsh-home/workspaces/EcdictDict/tools
export SDK=/data/user/0/app.dsh.mobile/files/dsh-home/sdk
export JAVA=$(ls -d $ENGINE/extensions/*/lib/jvm/*/bin/java | head -1)
export KEYTOOL=$(ls -d $ENGINE/extensions/*/lib/jvm/*/bin/keytool | head -1)
export CLANG=$ENGINE/extensions/clang/bin/clang
export HEADERS=$ENGINE/extensions/clang/include
export AAPT2_BIN=$TOOLS/native/bin/aapt2

export APKSIGNER=$ENGINE/extensions/android-buildtools/bin/apksigner
export D8_JAR=$ENGINE/extensions/android-buildtools/share/java/d8.jar
export ANDROID_JAR=$SDK/platforms/android-34/android.jar
export JAVAC=$(dirname "$JAVA")/javac
