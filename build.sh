#!/bin/sh
# Builds a signed APK in build/Derech.apk without Gradle or the Android SDK.
#
# Ubuntu packages: aapt dalvik-exchange zipalign apksigner android-framework-res
#                  openjdk-17-jdk openjdk-8-jdk-headless curl
#
# The remaining build dependencies are downloaded from Maven Central into build/deps.
# KEYSTORE and KEYSTORE_PASSWORD choose the signing key; without them a debug key is created.
set -e

cd "$(dirname "$0")"
SRC=app/src/main
OUT=build
DEPS=$OUT/deps
MAVEN=https://repo1.maven.org/maven2
FRAMEWORK_RES=${FRAMEWORK_RES:-/usr/share/android-framework-res/framework-res.apk}
JAVA8=${JAVA8:-/usr/lib/jvm/java-8-openjdk-amd64/bin/java}

ANDROID_JAR=$DEPS/android-all-14-robolectric-10818077.jar
ANDROID_8_JAR=$DEPS/android-all-8.0.0_r4-robolectric-r1.jar
BROTLI_JAR=$DEPS/dec-0.1.2.jar
RETROLAMBDA_JAR=$DEPS/retrolambda-2.5.7.jar

fetch() {
    [ -f "$DEPS/${1##*/}" ] && return
    curl -sSf -o "$DEPS/${1##*/}.part" "$MAVEN/$1"
    mv "$DEPS/${1##*/}.part" "$DEPS/${1##*/}"
}

mkdir -p "$DEPS"
fetch org/robolectric/android-all/14-robolectric-10818077/${ANDROID_JAR##*/}
fetch org/robolectric/android-all/8.0.0_r4-robolectric-r1/${ANDROID_8_JAR##*/}
fetch org/brotli/dec/0.1.2/${BROTLI_JAR##*/}
fetch net/orfjackal/retrolambda/retrolambda/2.5.7/${RETROLAMBDA_JAR##*/}

for dir in gen classes classes8 dex; do
    rm -rf "$OUT/$dir"
    mkdir -p "$OUT/$dir"
done

aapt package -f -m -J $OUT/gen -M $SRC/AndroidManifest.xml -S $SRC/res \
    -I "$FRAMEWORK_RES" -F $OUT/unaligned.apk
SOURCES=$(find $SRC/java $OUT/gen -name '*.java')

# minSdk is 26: compiling against Android 8 finds newer APIs. These files guard them at run time.
GUARDED='Alarms|GuideService|LeaveService|Renew|SettingsActivity|TripActivity|UpdateService|Wake'
if javac --release 8 -nowarn -encoding UTF-8 -cp $ANDROID_8_JAR:$BROTLI_JAR -d $OUT/classes8 \
    $SOURCES 2>&1 | grep 'error:' | grep -vE "/($GUARDED)\.java"; then
    echo "These need a newer Android version than minSdk" >&2
    exit 1
fi

javac --release 8 -nowarn -Xlint:-options -encoding UTF-8 -cp $ANDROID_JAR:$BROTLI_JAR \
    -d $OUT/classes $SOURCES

# dx can't compile lambdas, so Retrolambda turns them into classes first. It needs Java 8 and
# an Android version whose classes Java 8 can load.
env -u JAVA_TOOL_OPTIONS "$JAVA8" -Dretrolambda.quiet=true -Dretrolambda.bytecodeVersion=51 \
    -Dretrolambda.inputDir=$OUT/classes -Dretrolambda.classpath=$OUT/classes:$ANDROID_8_JAR:$BROTLI_JAR \
    -javaagent:$RETROLAMBDA_JAR -jar $RETROLAMBDA_JAR
dalvik-exchange --dex --min-sdk-version=26 --output=$OUT/dex/classes.dex $OUT/classes $BROTLI_JAR
if grep -q LambdaMetafactory $OUT/dex/classes.dex; then
    echo "Some lambdas were not converted" >&2
    exit 1
fi

(cd $OUT/dex && aapt add ../unaligned.apk classes.dex >/dev/null)
zipalign -f -p 4 $OUT/unaligned.apk $OUT/aligned.apk

KEYSTORE=${KEYSTORE:-$OUT/debug.keystore}
export KEYSTORE_PASSWORD="${KEYSTORE_PASSWORD:-android}"
if [ ! -f "$KEYSTORE" ]; then
    keytool -genkeypair -keystore "$KEYSTORE" -storepass:env KEYSTORE_PASSWORD \
        -keypass:env KEYSTORE_PASSWORD -alias androiddebugkey -keyalg RSA -keysize 2048 \
        -validity 10000 -dname "CN=Derech Debug"
fi
apksigner sign --ks "$KEYSTORE" --ks-pass env:KEYSTORE_PASSWORD --out $OUT/Derech.apk \
    $OUT/aligned.apk
apksigner verify $OUT/Derech.apk
echo "Built $OUT/Derech.apk"
