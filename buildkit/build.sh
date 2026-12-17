#!/usr/bin/env bash
# Hand-build of JER (Fabric, MC 26.4) without Gradle/Loom - used because the Claude workspace
# can't reach maven.fabricmc.net / Mojang. Run on Linux with JDK 25.
# Inputs (from Downloads\jeir-por): libraries/ (Prism libraries folder), the 4 mod jars, JDK 25 tar.gz.
# Usage: build.sh <deps-dir> <jer-repo-dir> <jdk-bin-dir> <version-string>
set -euo pipefail
DEPS=$1; REPO=$2; J=$3; VER=${4:-1.11.0.local-26.4port}
export JAVA_TOOL_OPTIONS= _JAVA_OPTIONS=
KIT=$(cd "$(dirname "$0")" && pwd)
MC=$DEPS/libraries/com/mojang/minecraft/26.4/minecraft-26.4-client.jar
ASM=$(find $DEPS/libraries/org/ow2/asm -name "*.jar" | tr '\n' ':')

# 1. unpack nested jars (Fabric API modules etc.) and their class tweakers
mkdir -p $DEPS/nested $DEPS/tweakers
for j in $DEPS/*.jar; do unzip -o -q -j "$j" 'META-INF/jars/*.jar' -d $DEPS/nested/ 2>/dev/null || true; done
for j in $DEPS/nested/*.jar; do unzip -o -q "$j" '*.classtweaker' '*.accesswidener' -d $DEPS/tweakers/ 2>/dev/null || true; done

# 2. widen the MC jar the way Fabric does at runtime (JER's own AW + transitive entries from deps)
mkdir -p $KIT/out/widen $KIT/out/stub
$J/javac -cp "$ASM" -d $KIT/out/widen $KIT/Widen.java
$J/java -cp "$KIT/out/widen:$ASM" Widen $MC $DEPS/mc-widened.jar own:$REPO/Common/src/main/resources/jeresources.accesswidener $DEPS/tweakers/*
zip -q -d $DEPS/mc-widened.jar 'META-INF/*.SF' 'META-INF/*.RSA' 'META-INF/*.EC' 'META-INF/*.DSA' || true

# 3. JetBrains annotation stubs (compile-only)
$J/javac -d $KIT/out/stub $(find $KIT/jb-annotations-stub-src -name "*.java")

# 4. classpath + compile
CP="$KIT/out/stub:$DEPS/mc-widened.jar:$(find $DEPS/libraries -name '*.jar' ! -name 'minecraft-26.4-client.jar' | tr '\n' ':')$(ls $DEPS/nested/*.jar $DEPS/*.jar | grep -v mc-widened | tr '\n' ':')"
echo "$CP" > $KIT/out/classpath
find $REPO/CommonApi/src/main/java $REPO/Common/src/main/java $REPO/Fabric/src/main/java -name "*.java" > $KIT/out/srcs
rm -rf $KIT/out/classes
$J/javac --release 25 -nowarn -encoding UTF-8 -proc:none -cp "$CP" -d $KIT/out/classes @$KIT/out/srcs

# 5. package (fabric.mod.json placeholders filled by hand, no remap needed: 26.x is unobfuscated)
B=$KIT/out/jar; rm -rf $B; mkdir -p $B
cp -r $KIT/out/classes/. $B/; cp -r $REPO/Common/src/main/resources/. $B/; cp -r $REPO/Fabric/src/main/resources/. $B/
cp $REPO/LICENSE.md $B/LICENSE_jeresources.md
sed -i "s|\${version}|$VER|; s|\${modAuthor}|way2muchnoise|; s|\${curseHomepageLink}|https://www.curseforge.com/minecraft/mc-mods/just-enough-resources-jer|; s|\${githubUrl}|github.com/way2muchnoise/JustEnoughResources|" $B/fabric.mod.json
(cd $B && $J/jar --create --file $KIT/out/JustEnoughResources-Fabric-26.4-$VER.jar .)
echo "Built $KIT/out/JustEnoughResources-Fabric-26.4-$VER.jar"
# Offline scanner test: $J/javac -cp "$KIT/out/classes:$CP" -d $KIT/out/test $KIT/ScanTest.java
#   $J/java -cp "$KIT/out/test:$KIT/out/classes:$CP" ScanTest $MC $DEPS/nested/fabric-convention-tags-v2-*.jar
