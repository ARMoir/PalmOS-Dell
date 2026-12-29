#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
export JAVA_HOME="${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}" 
cmake -S app/src/main/cpp -B host-build -DCMAKE_BUILD_TYPE=Release
cmake --build host-build --parallel 2
mkdir -p host-build/classes
javac -d host-build/classes app/src/main/java/com/palmosdell/Core.java tools/HostCheck.java tools/PvCheck.java
java -Djava.library.path=host-build -cp host-build/classes com.palmosdell.HostCheck

fixture=$(mktemp -d)
trap 'rm -rf "$fixture"' EXIT
java -Djava.library.path=host-build -cp host-build/classes com.palmosdell.PvCheck "$fixture"
java -Djava.library.path=host-build -cp host-build/classes com.palmosdell.PvCheck "$fixture"
