#!/bin/bash
# ModemLogin release build, without Gradle.
#
# Frozen build contract (Phase 1):
#   * Signing material is NEVER generated here. A release build fails up front,
#     before touching build/, unless KEYSTORE_FILE exists and KEY_ALIAS,
#     MODEM_STOREPASS and MODEM_KEYPASS are all set (and the alias opens).
#   * BouncyCastle is exactly the pinned version below, taken from $LIB.
#   * A build without pagepack.mpk is labelled as such everywhere it can be
#     seen: the APK file name, versionName, build/build-info.txt and stdout.
#     A build with one is labelled with-pagepack the same way. versionCode is
#     untouched by the label, so upgrades keep working either way.
#
# Environment (all optional except the four signing inputs):
#   KEYSTORE_FILE       keystore path            (default: ./keystore.jks)
#   KEY_ALIAS           signing key alias        (required, no default)
#   MODEM_STOREPASS     keystore password        (required)
#   MODEM_KEYPASS       key password             (required; no fallback)
#   SDK                 Android SDK root         (default: $ANDROID_SDK_ROOT,
#                        else $ANDROID_HOME, else $HOME/sdk/android)
#   LIB                 BouncyCastle jars dir    (default: $HOME/sdk/lib)
#                        Accepts bcprov.jar/bctls.jar/bcutil.jar or the
#                        versioned bcprov-jdk18on-1.78.1.jar style names.
#   BUILD_TOOLS_VERSION build-tools version      (default: 34.0.0)
#   BT                  build-tools dir override (default: $SDK/build-tools/$BUILD_TOOLS_VERSION)
#   PLATFORM            platform dir name        (default: android-34)
#   ANDROID_JAR         android.jar override     (default: $SDK/platforms/$PLATFORM/android.jar)
#   API_VERSIONS_XML    api-versions.xml override
#                        (default: $SDK/platforms/$PLATFORM/data/api-versions.xml)
#   VERSION_CODE        versionCode              (default: 58)
#   VERSION_NAME        base versionName         (default: 4.5.8; the pagepack
#                        label is appended unless it is already there)
#   PACK                page pack path           (default: ./pagepack.mpk;
#                        if PACK is set explicitly the file MUST exist)
#   OUTPUT_APK          final APK path           (default:
#                        ./ModemLogin-<versionName>.apk)
#   JAVA_HOME           JDK 17 home (javac/keytool are taken from it if set)
set -euo pipefail
cd "$(dirname "$0")"

EXPECTED_BC_VERSION=${EXPECTED_BC_VERSION:-1.78.1}
VERSION_CODE=${VERSION_CODE:-60}
VERSION_NAME=${VERSION_NAME:-4.5.10}
SDK=${SDK:-${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/sdk/android}}}
LIB=${LIB:-$HOME/sdk/lib}
BUILD_TOOLS_VERSION=${BUILD_TOOLS_VERSION:-34.0.0}
BT=${BT:-$SDK/build-tools/$BUILD_TOOLS_VERSION}
PLATFORM=${PLATFORM:-android-34}
AJ=${ANDROID_JAR:-$SDK/platforms/$PLATFORM/android.jar}
API_XML=${API_VERSIONS_XML:-$SDK/platforms/$PLATFORM/data/api-versions.xml}
KEYSTORE_FILE=${KEYSTORE_FILE:-keystore.jks}
PACK_WAS_SET=${PACK+set}
PACK=${PACK:-pagepack.mpk}

fail() { echo "BUILD FAILED: $*" >&2; exit 1; }

# ---------------------------------------------------------------- signing ---
# Checked first, all at once, so a missing secret is one clear message and no
# half-built tree. Nothing here ever creates a keystore or a key.
missing=()
[ -f "$KEYSTORE_FILE" ] || missing+=("KEYSTORE_FILE=$KEYSTORE_FILE (file not found)")
[ -n "${KEY_ALIAS:-}" ]        || missing+=("KEY_ALIAS (not set)")
[ -n "${MODEM_STOREPASS:-}" ]  || missing+=("MODEM_STOREPASS (not set)")
[ -n "${MODEM_KEYPASS:-}" ]    || missing+=("MODEM_KEYPASS (not set; it no longer falls back to MODEM_STOREPASS)")
if [ "${#missing[@]}" -ne 0 ]; then
  echo "BUILD FAILED: release signing inputs are missing; this script never generates a key:" >&2
  printf '  - %s\n' "${missing[@]}" >&2
  echo "Set KEYSTORE_FILE, KEY_ALIAS, MODEM_STOREPASS and MODEM_KEYPASS (see README, Signing)." >&2
  exit 1
fi

JAVAC=javac; KEYTOOL=keytool
if [ -n "${JAVA_HOME:-}" ]; then
  JAVAC=$JAVA_HOME/bin/javac; KEYTOOL=$JAVA_HOME/bin/keytool
  PATH=$JAVA_HOME/bin:$PATH; export PATH # d8/apksigner launchers look java up on PATH
fi
command -v "$JAVAC"   >/dev/null 2>&1 || fail "javac not found (set JAVA_HOME to a JDK 17)"
command -v "$KEYTOOL" >/dev/null 2>&1 || fail "keytool not found (set JAVA_HOME to a JDK 17)"

# Prove the alias opens with the given store password before building anything.
# Output is discarded: it can name the keystore, and the passwords never print.
if ! "$KEYTOOL" -list -keystore "$KEYSTORE_FILE" -storepass:env MODEM_STOREPASS \
       -alias "$KEY_ALIAS" >/dev/null 2>&1; then
  fail "keystore $KEYSTORE_FILE does not open, or alias '$KEY_ALIAS' is not in it (check KEY_ALIAS/MODEM_STOREPASS)"
fi
echo "signing: keystore=$KEYSTORE_FILE alias=$KEY_ALIAS (passwords from environment, not shown)"

# -------------------------------------------------------------- page pack ---
if [ -f "$PACK" ]; then
  PACK_TAG=with-pagepack
elif [ -n "$PACK_WAS_SET" ]; then
  fail "PACK=$PACK was set explicitly but the file does not exist; refusing to silently build no-pagepack"
else
  PACK_TAG=no-pagepack
fi
case "$VERSION_NAME" in
  *-"$PACK_TAG") FULL_VERSION_NAME=$VERSION_NAME ;;
  *-no-pagepack|*-with-pagepack)
    fail "VERSION_NAME=$VERSION_NAME already carries a pagepack label that disagrees with this build ($PACK_TAG)" ;;
  *) FULL_VERSION_NAME=$VERSION_NAME-$PACK_TAG ;;
esac
OUTPUT_APK=${OUTPUT_APK:-ModemLogin-$FULL_VERSION_NAME.apk}
echo "build: versionCode=$VERSION_CODE versionName=$FULL_VERSION_NAME pagepack=$PACK_TAG output=$OUTPUT_APK"
if [ "$PACK_TAG" = no-pagepack ]; then
  echo "NOTE: NO PAGE PACK in this build ($PACK not found). The APK is labelled no-pagepack;"
  echo "      the app starts with an empty static-file cache, exactly as a fresh install does."
fi

# ------------------------------------------------------------- toolchain ----
for tool in aapt2 d8 zipalign apksigner; do
  [ -x "$BT/$tool" ] || fail "$BT/$tool not found (set SDK, BUILD_TOOLS_VERSION or BT)"
done
[ -f "$AJ" ]      || fail "android.jar not found: $AJ (set SDK, PLATFORM or ANDROID_JAR)"
[ -f "$API_XML" ] || fail "api-versions.xml not found: $API_XML (set SDK, PLATFORM or API_VERSIONS_XML)"
for tool in python3 zip unzip sha256sum; do
  command -v "$tool" >/dev/null 2>&1 || fail "$tool not found on PATH"
done

# ---------------------------------------------------------- BouncyCastle ----
resolve_jar() { # $1 = short name (bcprov), $2 = artifact (bcprov-jdk18on)
  if   [ -f "$LIB/$1.jar" ]; then echo "$LIB/$1.jar"
  elif [ -f "$LIB/$2-$EXPECTED_BC_VERSION.jar" ]; then echo "$LIB/$2-$EXPECTED_BC_VERSION.jar"
  else return 1; fi
}
BCPROV=$(resolve_jar bcprov bcprov-jdk18on) || fail "bcprov jar not in LIB=$LIB (want bcprov.jar or bcprov-jdk18on-$EXPECTED_BC_VERSION.jar)"
BCTLS=$(resolve_jar bctls bctls-jdk18on)    || fail "bctls jar not in LIB=$LIB (want bctls.jar or bctls-jdk18on-$EXPECTED_BC_VERSION.jar)"
BCUTIL=$(resolve_jar bcutil bcutil-jdk18on) || fail "bcutil jar not in LIB=$LIB (want bcutil.jar or bcutil-jdk18on-$EXPECTED_BC_VERSION.jar)"

jar_version() {
  unzip -p "$1" META-INF/MANIFEST.MF 2>/dev/null | tr -d '\r' \
    | sed -n -e 's/^Bundle-Version: //p' -e 's/^Implementation-Version: //p' | head -1
}
for jar in "$BCPROV" "$BCTLS" "$BCUTIL"; do
  v=$(jar_version "$jar")
  [ -n "$v" ] || fail "cannot read a version from $jar"
  [ "$v" = "$EXPECTED_BC_VERSION" ] \
    || fail "$jar is BouncyCastle $v, this build is pinned to $EXPECTED_BC_VERSION"
  echo "BouncyCastle $v: $jar"
done

# ------------------------------------------------------------------ build ---
rm -rf build && mkdir -p build/res build/gen build/classes build/dex

# The BouncyCastle version shown in the diagnostics screen comes from the jar we actually ship.
cat > build/gen/BcVersion.java <<JAVA
package com.ahmed.modemlogin;

/** Generated by build.sh from the BouncyCastle jar manifest. Do not edit. */
final class BcVersion { static final String V = "$EXPECTED_BC_VERSION"; }
JAVA

"$BT/aapt2" compile --dir res -o build/res
"$BT/aapt2" link -I "$AJ" --manifest AndroidManifest.xml --min-sdk-version 24 --target-sdk-version 34 \
  --version-code "$VERSION_CODE" --version-name "$FULL_VERSION_NAME" \
  --java build/gen -o build/unsigned.apk build/res/*.flat

if [ "$PACK_TAG" = with-pagepack ]; then
  mkdir -p build/assets
  cp "$PACK" build/assets/pagepack.mpk
  (cd build && zip -q unsigned.apk assets/pagepack.mpk)
  echo "page pack inside the APK: $PACK ($(wc -c < "$PACK" | tr -d ' ') bytes, sha256 $(sha256sum "$PACK" | cut -c1-16)...)"
fi

mapfile -t SOURCES < <(find src build/gen -name '*.java' | sort)
[ "${#SOURCES[@]}" -gt 0 ] || fail "no Java sources found under src/"
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -Xlint:-options \
  -cp "$AJ:$BCPROV:$BCTLS:$BCUTIL" -d build/classes "${SOURCES[@]}"

# Dex against the real platform library at min API 24. ANY warning or error output fails the build.
mapfile -t CLASSES < <(find build/classes -name '*.class' | sort)
set +e
"$BT/d8" --release --min-api 24 --lib "$AJ" --output build/dex "${CLASSES[@]}" \
  "$BCPROV" "$BCTLS" "$BCUTIL" > build/d8.log 2>&1
D8=$?
set -e
echo "---- d8 output (min-api 24, --lib $PLATFORM) ----"; cat build/d8.log; echo "---- d8 exit $D8 ----"
if [ $D8 -ne 0 ] || grep -qiE "warning|error|missing" build/d8.log; then
  fail "d8 reported problems (see build/d8.log)"
fi

# Second check: every platform class/method the dex references must exist in android.jar.
MIN_API=24 APP_CLASS_DIR=build/classes \
EXTRA_JARS="$BCPROV:$BCTLS:$BCUTIL" \
python3 api_check.py "$AJ" "$API_XML" build/dex/*.dex

(cd build/dex && zip -q -j ../unsigned.apk *.dex)
"$BT/zipalign" -f -p 4 build/unsigned.apk build/aligned.apk

# ---------------------------------------------------------------- signing ---
"$BT/apksigner" sign --ks "$KEYSTORE_FILE" --ks-key-alias "$KEY_ALIAS" \
  --ks-pass env:MODEM_STOREPASS --key-pass env:MODEM_KEYPASS \
  --out "$OUTPUT_APK" build/aligned.apk
"$BT/apksigner" verify --verbose --print-certs "$OUTPUT_APK" > build/apksigner-verify.txt
CERT_SHA256=$(sed -n 's/.*certificate SHA-256 digest: //p' build/apksigner-verify.txt | head -1)
APK_SHA256=$(sha256sum "$OUTPUT_APK" | cut -d' ' -f1)
printf '%s  %s\n' "$APK_SHA256" "$(basename "$OUTPUT_APK")" > "$OUTPUT_APK.sha256"
{
  echo "apk=$(basename "$OUTPUT_APK")"
  echo "versionCode=$VERSION_CODE"
  echo "versionName=$FULL_VERSION_NAME"
  echo "pagepack=$PACK_TAG"
  echo "bouncycastle=$EXPECTED_BC_VERSION"
  echo "signingAlias=$KEY_ALIAS"
  echo "certificateSha256=$CERT_SHA256"
  echo "apkSha256=$APK_SHA256"
} > build/build-info.txt
cat build/build-info.txt
echo "built $OUTPUT_APK ($PACK_TAG, sha256 $APK_SHA256)"
