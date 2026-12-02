#!/usr/bin/env sh
set -eu
cd "$(dirname "$0")"
mkdir -p build
# Module entry works on Java 17 installations whose javac launcher is absent.
java -m jdk.compiler/com.sun.tools.javac.Main --release 17 -d build src/party/PartyCore.java test/party/WhiteBoxTests.java
java -cp build party.WhiteBoxTests
