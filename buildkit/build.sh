#!/usr/bin/env bash
# Hand-build of JER (Fabric, MC 26.4) without Gradle/Loom - used because the Claude workspace
# can't reach maven.fabricmc.net / Mojang. Runs on Linux, or on Windows in Git Bash, with JDK 25.
# Inputs (from Downloads\jeir-por): libraries/ (Prism libraries folder), the 4 mod jars, JDK 25.
# Usage: build.sh <deps-dir> <jer-repo-dir> <jdk-bin-dir> <version-string>
set -euo pipefail
DEPS=$1; REPO=$2; J=$3; VER=${4:-1.11.0.local-26.4port}
export JAVA_TOOL_OPTIONS= _JAVA_OPTIONS=
KIT=$(cd "$(dirname "$0")" && pwd)
MC=$DEPS/libraries/com/mojang/minecraft/26.4/minecraft-26.4-client.jar

# Windows Java wants C:\ paths and ';' between classpath entries
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) SEP=';'; P() { cygpath -w "$1"; } ;;
  *) SEP=':'; P() { printf '%s\n' "$1"; } ;;
esac
cplist() { while IFS= read -r f; do [ -n "$f" ] && P "$f"; done | paste -sd"$SEP" -; }

ASM=$(find "$DEPS/libraries/org/ow2/asm" -name "*.jar" | cplist)

# 1. unpack nested jars (Fabric API modules etc.) and their class tweakers
mkdir -p "$DEPS/nested" "$DEPS/tweakers"
for j in "$DEPS"/*.jar; do unzip -o -q -j "$j" 'META-INF/jars/*.jar' -d "$DEPS/nested/" 2>/dev/null || true; done
for j in "$DEPS"/nested/*.jar; do unzip -o -q "$j" '*.classtweaker' '*.accesswidener' -d "$DEPS/tweakers/" 2>/dev/null || true; done

# 2. widen the MC jar the way Fabric does at runtime (JER's own AW + transitive entries from deps)
mkdir -p "$KIT/out/widen" "$KIT/out/stub"
"$J/javac" -cp "$ASM" -d "$(P "$KIT/out/widen")" "$(P "$KIT/Widen.java")"
TWEAKERS=(); while IFS= read -r f; do TWEAKERS+=("$(P "$f")"); done < <(find "$DEPS/tweakers" -type f)
"$J/java" -cp "$(P "$KIT/out/widen")$SEP$ASM" Widen "$(P "$MC")" "$(P "$DEPS/mc-widened.jar")" "own:$(P "$REPO/Common/src/main/resources/jeresources.accesswidener")" "${TWEAKERS[@]}"
if command -v zip >/dev/null; then zip -q -d "$DEPS/mc-widened.jar" 'META-INF/*.SF' 'META-INF/*.RSA' 'META-INF/*.EC' 'META-INF/*.DSA' || true; fi

# 3. JetBrains annotation stubs (compile-only)
"$J/javac" -d "$(P "$KIT/out/stub")" $(find "$KIT/jb-annotations-stub-src" -name "*.java" | while read -r f; do P "$f"; done)

# 4. classpath + compile
CP=$( { echo "$KIT/out/stub"; echo "$DEPS/mc-widened.jar"; find "$DEPS/libraries" -name '*.jar' ! -name 'minecraft-26.4-client.jar'; ls "$DEPS"/nested/*.jar "$DEPS"/*.jar | grep -v mc-widened; } | cplist)
echo "$CP" > "$KIT/out/classpath"
find "$REPO/CommonApi/src/main/java" "$REPO/Common/src/main/java" "$REPO/Fabric/src/main/java" -name "*.java" | while read -r f; do P "$f"; done | sed 's|\\|/|g' > "$KIT/out/srcs"
rm -rf "$KIT/out/classes"
"$J/javac" --release 25 -nowarn -encoding UTF-8 -proc:none -cp "$CP" -d "$(P "$KIT/out/classes")" "@$(P "$KIT/out/srcs")"

# 5. package (fabric.mod.json placeholders filled by hand, no remap needed: 26.x is unobfuscated)
B=$KIT/out/jar; rm -rf "$B"; mkdir -p "$B"
cp -r "$KIT/out/classes/." "$B/"; cp -r "$REPO/Common/src/main/resources/." "$B/"; cp -r "$REPO/Fabric/src/main/resources/." "$B/"
cp "$REPO/LICENSE.md" "$B/LICENSE_jeresources.md"
sed -i "s|\${version}|$VER|; s|\${modAuthor}|way2muchnoise|; s|\${curseHomepageLink}|https://www.curseforge.com/minecraft/mc-mods/just-enough-resources-jer|; s|\${githubUrl}|github.com/way2muchnoise/JustEnoughResources|" "$B/fabric.mod.json"
OUT=$KIT/out/JustEnoughResources-Fabric-26.4-$VER.jar; rm -f "$OUT"
(cd "$B" && "$J/jar" --create --file "$(P "$OUT")" .)
echo "Built $OUT"
# Offline tests (Linux; on Windows use ';' and C:\ paths): classpath is in $KIT/out/classpath
#   $J/javac -cp "$KIT/out/classes:$CP" -d $KIT/out/test $KIT/ScanTest.java
#   $J/java -cp "$KIT/out/test:$KIT/out/classes:$CP" ScanTest $MC $DEPS/nested/fabric-convention-tags-v2-*.jar
#   TradeTest.java takes the same jars and prints the villager trades read from the data files.
#   SyncTest.java takes the MC jar and checks the server sync bundle, failure cases included.
