#!/usr/bin/env sh
set -eu

classes="$(mktemp -d)"
trap 'rm -rf "$classes"' EXIT
javac -d "$classes" src/main/java/*.java src/test/java/*.java
java -cp "$classes" OrderFailureDemo
