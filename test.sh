#!/bin/sh
# Builds the app and runs the unit tests.
set -e

cd "$(dirname "$0")"
DEPS=build/deps
OUT=build/test-classes
MAVEN=https://repo1.maven.org/maven2
CLASSPATH=build/classes:$DEPS/android-all-14-robolectric-10818077.jar:$DEPS/junit-4.13.2.jar:$DEPS/hamcrest-core-1.3.jar

fetch() {
    [ -f "$DEPS/${1##*/}" ] || curl -sSf -o "$DEPS/${1##*/}" "$MAVEN/$1"
}

./build.sh
fetch junit/junit/4.13.2/junit-4.13.2.jar
fetch org/hamcrest/hamcrest-core/1.3/hamcrest-core-1.3.jar

rm -rf $OUT
mkdir -p $OUT
javac -nowarn -encoding UTF-8 -cp "$CLASSPATH" -d $OUT app/src/test/java/com/derech/app/*.java
TESTS=$(cd $OUT && ls com/derech/app/*Test.class | sed 's/\.class$//; s/\//./g')
java -cp "$OUT:$CLASSPATH" org.junit.runner.JUnitCore $TESTS
