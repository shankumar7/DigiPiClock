#!/bin/sh
# Tests of the parts of the app that need no phone.
set -eu
cd "$(dirname "$0")"
[ -d /opt/homebrew/opt/openjdk@17 ] && PATH="/opt/homebrew/opt/openjdk@17/bin:$PATH"
out=$(mktemp -d)
javac -nowarn -d "$out" src/dev/digipiclock/app/Stream.java test/dev/digipiclock/app/StreamTest.java
java -cp "$out" dev.digipiclock.app.StreamTest
rm -rf "$out"
