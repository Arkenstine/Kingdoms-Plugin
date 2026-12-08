#!/usr/bin/env bash
# Compiles EPKingdoms. lib/ holds compile-only jars (Paper API + Adventure); stubs/ holds compile-only
# stand-ins for library types Paper references. Neither is packaged into the plugin jar.
set -euo pipefail
cd "$(dirname "$0")"
rm -rf build && mkdir -p build/stubs build/classes
CP=$(find lib -name '*.jar' | tr '\n' ':')
javac --release 21 -nowarn -d build/stubs -cp "$CP" $(find stubs -name '*.java')
javac --release 21 -Xlint:deprecation,removal -d build/classes -cp "$CP:build/stubs" $(find src/main/java -name '*.java')
cp src/main/resources/*.yml build/classes/
(cd build/classes && jar cf ../EPKingdoms-1.0.2.jar .)
echo "Built build/EPKingdoms-1.0.2.jar"
