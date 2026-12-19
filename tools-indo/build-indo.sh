#!/bin/bash
# Build APK muse-switcher lucaisgrowing versi Indonesia dari source repo/.
# Pakai ulang tiap rilis dia: clone/checkout tag baru -> terapkan-terjemahan.py -> script ini.
set -e
cd "$(dirname "$0")"
# Proxy: relay lokal tanpa-auth (Java/Gradle gagal tunneling langsung ke egress proxy)
curl -s -x http://127.0.0.1:8899 -o /dev/null https://dl.google.com/ 2>/dev/null || \
  (cd ~/workspace/chrome-devtools-cli && nohup node relay.mjs >/tmp/relay.log 2>&1 & sleep 2)
PROXY_HOST=127.0.0.1; PROXY_PORT=8899; PROXY_USER=""; PROXY_PASS=""
export JAVA_HOME=~/workspace/toolchain/jdk21
export ANDROID_HOME=~/workspace/toolchain/android-sdk
export ANDROID_SDK_ROOT=$ANDROID_HOME
unset http_proxy https_proxy HTTP_PROXY HTTPS_PROXY all_proxy ALL_PROXY
PROXY_OPTS="-Djavax.net.ssl.trustStore=$HOME/workspace/muse-switcher-lucaisgrowing-indo/cacerts -Djavax.net.ssl.trustStorePassword=changeit -Dhttps.proxyHost=$PROXY_HOST -Dhttps.proxyPort=$PROXY_PORT -Dhttps.proxyUser=$PROXY_USER -Dhttps.proxyPassword=$PROXY_PASS -Dhttp.proxyHost=$PROXY_HOST -Dhttp.proxyPort=$PROXY_PORT -Dhttp.proxyUser=$PROXY_USER -Dhttp.proxyPassword=$PROXY_PASS"
export GRADLE_OPTS="$PROXY_OPTS"
# Gradle membaca proxy dari systemProp di ~/.gradle/gradle.properties
mkdir -p .gradle-home
cat > .gradle-home/gradle.properties <<EOF2
systemProp.http.proxyHost=$PROXY_HOST
systemProp.http.proxyPort=$PROXY_PORT
systemProp.http.proxyUser=$PROXY_USER
systemProp.http.proxyPassword=$PROXY_PASS
systemProp.https.proxyHost=$PROXY_HOST
systemProp.https.proxyPort=$PROXY_PORT
systemProp.https.proxyUser=$PROXY_USER
systemProp.https.proxyPassword=$PROXY_PASS
systemProp.http.nonProxyHosts=localhost|127.0.0.1
systemProp.https.nonProxyHosts=localhost|127.0.0.1
systemProp.javax.net.ssl.trustStore=$HOME/workspace/muse-switcher-lucaisgrowing-indo/cacerts
systemProp.javax.net.ssl.trustStorePassword=changeit
EOF2

# Platform android-35 (compileSdk repo) bila belum ada
if [ ! -d "$ANDROID_HOME/platforms/android-35" ]; then
  JAVA_OPTS="$PROXY_OPTS" yes | JAVA_OPTS="$PROXY_OPTS" "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" \
    --sdk_root="$ANDROID_HOME" "platforms;android-35"
fi

# Wrapper gradle (repo tidak menyertakan wrapper): pinjam punya proyek kita, gradle 8.9
cd repo/android
mkdir -p gradle/wrapper
cp ~/workspace/muse-switcher-android/gradlew ~/workspace/muse-switcher-android/gradlew.bat . 2>/dev/null || true
sed -i "s|/tmp/mma-cacerts|$HOME/workspace/muse-switcher-lucaisgrowing-indo/cacerts|" gradlew
cp ~/workspace/muse-switcher-android/gradle/wrapper/gradle-wrapper.jar gradle/wrapper/
cat > gradle/wrapper/gradle-wrapper.properties <<'EOF'
distributionBase=GRADLE_USER_HOME
distributionUrl=https\://services.gradle.org/distributions/gradle-8.9-bin.zip
distributionPath=wrapper/dists
zipStorePath=wrapper/dists
zipStoreBase=GRADLE_USER_HOME
EOF
echo "sdk.dir=$ANDROID_HOME" > local.properties

# Signing: key kita (isi tidak ditampilkan)
set -a; . ~/workspace/muse-switcher-android/keystore/keystore.properties; set +a
export ANDROID_KEYSTORE_PATH=~/workspace/muse-switcher-android/keystore/muse-switcher.jks
export ANDROID_KEYSTORE_PASSWORD="${storePassword:-$STORE_PASSWORD}"
export ANDROID_KEY_ALIAS="${keyAlias:-$KEY_ALIAS}"
export ANDROID_KEY_PASSWORD="${keyPassword:-$KEY_PASSWORD}"

VER_NAME="${1:-1.9.1}"
VER_CODE="${2:-10901}"
GRADLE_USER_HOME="$(cd ../.. && pwd)/.gradle-home" JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true -Djavax.net.ssl.trustStore=$HOME/workspace/muse-switcher-lucaisgrowing-indo/cacerts -Djavax.net.ssl.trustStorePassword=changeit" ../../gradle-8.9/bin/gradle assembleRelease --no-daemon -x lintVitalAnalyzeRelease $PROXY_OPTS \
  -PappVersionName="$VER_NAME" -PappVersionCode="$VER_CODE" -PappApplicationId="${APP_ID:-org.museswitcher.android}" -PappLabel="${APP_LABEL:-Muse Switcher}"
echo "APK: $(ls app/build/outputs/apk/release/*.apk)"
