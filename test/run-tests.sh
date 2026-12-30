#!/bin/bash
# Portable test runner for ModemLogin. No Gradle, no JUnit: the suites are
# plain main() classes that print PASS/FAIL and exit non-zero on failure.
#
#   test/run-tests.sh              unit suites only (no network at all)
#   test/run-tests.sh unit         same
#   test/run-tests.sh mock         mock-modem suites (loopback TLS only)
#   test/run-tests.sh all          unit + mock
#   test/run-tests.sh PackTest ... named suites (mock flags are added for you)
#
# Environment:
#   LIB        BouncyCastle 1.78.1 jars dir (default $HOME/sdk/lib); accepts
#              bcprov.jar/bctls.jar/bcutil.jar or the versioned
#              bcprov-jdk18on-1.78.1.jar style names, same as build.sh.
#   JAVA_HOME  JDK 17 home (java/javac/keytool are taken from it if set)
#   TEST_WORK  work dir for classes + mock cert (default: a temp dir, removed
#              on exit; set it to keep the classes for debugging)
#   MOCK_PORT  first loopback port for the mock modem (default 18443; each
#              mock suite gets its own port from there)
#   SUITE_TIMEOUT  per-suite hard limit in seconds (default 120; a hung suite
#              is killed and counted as failed, never waited on forever)
#
# Everything runs in a throwaway work dir: compiled classes, the mock's
# self-signed srv.p12 (generated there, never in the repo), and each suite's
# cache directories. Nothing is written into the repository.
# Exit status is non-zero if compilation fails or ANY suite fails; a suite
# that prints FAIL but exits 0 is also counted as failed, so an exit-code
# regression in a suite cannot silently turn this runner green.
set -uo pipefail
cd "$(dirname "$0")/.." || exit 1
ROOT=$PWD

LIB=${LIB:-$HOME/sdk/lib}
EXPECTED_BC_VERSION=${EXPECTED_BC_VERSION:-1.78.1}
JAVA=java; JAVAC=javac; KEYTOOL=keytool
if [ -n "${JAVA_HOME:-}" ]; then
  JAVA=$JAVA_HOME/bin/java; JAVAC=$JAVA_HOME/bin/javac; KEYTOOL=$JAVA_HOME/bin/keytool
fi

fail() { echo "run-tests: $*" >&2; exit 1; }
command -v "$JAVA"    >/dev/null 2>&1 || fail "java not found (set JAVA_HOME to a JDK 17)"
command -v "$JAVAC"   >/dev/null 2>&1 || fail "javac not found (set JAVA_HOME to a JDK 17)"
command -v "$KEYTOOL" >/dev/null 2>&1 || fail "keytool not found (set JAVA_HOME to a JDK 17)"

resolve_jar() {
  if   [ -f "$LIB/$1.jar" ]; then echo "$LIB/$1.jar"
  elif [ -f "$LIB/$2-$EXPECTED_BC_VERSION.jar" ]; then echo "$LIB/$2-$EXPECTED_BC_VERSION.jar"
  else return 1; fi
}
BCPROV=$(resolve_jar bcprov bcprov-jdk18on) || fail "bcprov jar not in LIB=$LIB (want bcprov.jar or bcprov-jdk18on-$EXPECTED_BC_VERSION.jar)"
BCTLS=$(resolve_jar bctls bctls-jdk18on)    || fail "bctls jar not in LIB=$LIB (want bctls.jar or bctls-jdk18on-$EXPECTED_BC_VERSION.jar)"
BCUTIL=$(resolve_jar bcutil bcutil-jdk18on) || fail "bcutil jar not in LIB=$LIB (want bcutil.jar or bcutil-jdk18on-$EXPECTED_BC_VERSION.jar)"
CP="$BCPROV:$BCTLS:$BCUTIL"

# Loopback mock only: prefer IPv4 so 127.0.0.1 never resolves oddly on dual-stack hosts.
export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:-} -Djava.net.preferIPv4Stack=true"

# Suites with real assertions and no network. SecurityTest is included when
# present so this runner also works on a tree that predates it.
UNIT_SUITES=(SkipTest LogTest AuditTest AuditReasonTest)
[ -f test/SecurityTest.java ] && UNIT_SUITES+=(SecurityTest)
[ -f test/RealDataTest.java ] && UNIT_SUITES+=(RealDataTest)
[ -f test/UpdateTest.java ] && UNIT_SUITES+=(UpdateTest)
[ -f test/DiagnosticsExportTest.java ] && UNIT_SUITES+=(DiagnosticsExportTest)
[ -f test/WePortalTest.java ] && UNIT_SUITES+=(WePortalTest)

# Mock-modem suites: "ClassName:mock -D flags". The flags are the ones each
# suite's header comment documents; LegacyServer reads them as booleans.
MOCK_SUITES=(
  "LoginTest:"
  "ColdTest:"
  "ColdLoginTest:"
  "SerialTest:"
  "DownloadTest:"
  "SkipSignalTest:"
  "PackTest:-Dpack.server=true"
  "StalePageTest:-Dsession.pages=true"
  "CacheGuardTest:-Dhostile.dashboard=true"
  "ClickFirstTest:-Dhostile.dashboard=true -Dtoken.session=true"
)

mock_flags_for() {
  local entry
  for entry in "${MOCK_SUITES[@]}"; do
    if [ "${entry%%:*}" = "$1" ]; then echo "${entry#*:}"; return 0; fi
  done
  return 1
}

# ------------------------------------------------------------ selection -----
MODE=${1:-unit}
SELECTED_UNIT=(); SELECTED_MOCK=()
case "$MODE" in
  unit) SELECTED_UNIT=("${UNIT_SUITES[@]}") ;;
  mock) SELECTED_MOCK=("${MOCK_SUITES[@]}") ;;
  all)  SELECTED_UNIT=("${UNIT_SUITES[@]}"); SELECTED_MOCK=("${MOCK_SUITES[@]}") ;;
  -h|--help)
    sed -n '2,30p' "$0" | sed 's/^# \{0,1\}//'
    exit 0 ;;
  *)
    for name in "$@"; do
      name=${name%.java}
      if flags=$(mock_flags_for "$name"); then
        SELECTED_MOCK+=("$name:$flags")
      elif [ -f "test/$name.java" ]; then
        SELECTED_UNIT+=("$name")
      else
        fail "unknown suite: $name (no test/$name.java)"
      fi
    done ;;
esac

# ------------------------------------------------------------- work dir -----
if [ -n "${TEST_WORK:-}" ]; then
  WORK=$TEST_WORK; mkdir -p "$WORK" || fail "cannot create TEST_WORK=$WORK"
  KEEP_WORK=1
else
  WORK=$(mktemp -d "${TMPDIR:-/tmp}/modemlogin-tests.XXXXXX") || fail "mktemp failed"
  KEEP_WORK=0
fi
MOCK_PID=""
cleanup() {
  [ -n "$MOCK_PID" ] && kill "$MOCK_PID" 2>/dev/null
  [ "$KEEP_WORK" = 0 ] && rm -rf "$WORK"
}
trap cleanup EXIT
mkdir -p "$WORK/classes" "$WORK/gen" "$WORK/run"
echo "run-tests: work dir $WORK (LIB=$LIB)"

# -------------------------------------------------------------- compile -----
# Only the Android-free sources: the UI/activity files need android.jar and
# the generated R class, and no suite touches them. Discovery is by content,
# so a new Android-free source file is picked up without editing this script;
# a file that so much as mentions android. is left to build.sh.
SOURCES=()
for f in src/com/ahmed/modemlogin/*.java; do
  grep -q 'android\.' "$f" || SOURCES+=("$f")
done
[ "${#SOURCES[@]}" -gt 0 ] || fail "no Android-free sources found under src/"

cat > "$WORK/gen/BcVersion.java" <<JAVA
package com.ahmed.modemlogin;

/** Generated by test/run-tests.sh, mirroring build.sh. Do not edit. */
final class BcVersion { static final String V = "$EXPECTED_BC_VERSION"; }
JAVA

TEST_SOURCES=(test/LegacyServer.java)
for name in "${SELECTED_UNIT[@]}"; do TEST_SOURCES+=("test/$name.java"); done
for entry in "${SELECTED_MOCK[@]}"; do TEST_SOURCES+=("test/${entry%%:*}.java"); done

echo "run-tests: compiling ${#SOURCES[@]} app sources + ${#TEST_SOURCES[@]} test sources"
if ! "$JAVAC" -encoding UTF-8 -cp "$CP" -d "$WORK/classes" \
      "${SOURCES[@]}" "$WORK/gen/BcVersion.java" "${TEST_SOURCES[@]}"; then
  fail "compilation failed"
fi
RUN_CP="$WORK/classes:$CP"

# ------------------------------------------------------------------ run -----
FAILED=(); PASSED=()
run_suite() { # $1 = label, rest = command; run in a clean per-suite dir
  local label=$1; shift
  local dir="$WORK/run/$label" log="$WORK/run/$label.log"
  mkdir -p "$dir"
  echo "=== $label ==="
  if command -v timeout >/dev/null 2>&1; then
    ( cd "$dir" && timeout -k 10 "${SUITE_TIMEOUT:-120}" "$@" ) > "$log" 2>&1
  else
    ( cd "$dir" && "$@" ) > "$log" 2>&1
  fi
  local rc=$?
  cat "$log"
  if [ $rc -ne 0 ]; then
    echo "=== $label FAILED (exit $rc) ==="; FAILED+=("$label")
  elif grep -qE '^FAIL( |ED)|^[0-9]+ FAILED|FAILURE\(S\)' "$log"; then
    echo "=== $label FAILED (printed FAIL but exited 0) ==="; FAILED+=("$label")
  else
    echo "=== $label PASSED ==="; PASSED+=("$label")
  fi
}

for name in "${SELECTED_UNIT[@]}"; do
  run_suite "$name" "$JAVA" -Dfile.encoding=UTF-8 -Dmodemlogin.root="$ROOT" -cp "$RUN_CP" "com.ahmed.modemlogin.$name"
done

if [ "${#SELECTED_MOCK[@]}" -gt 0 ]; then
  # The mock's throwaway self-signed cert, generated in the work dir only.
  # "changeit" is the documented fixture password from test/make-cert.sh; it
  # protects nothing and the key never leaves this temp dir.
  ( cd "$WORK/run" && "$KEYTOOL" -genkeypair -keystore srv.p12 -storetype PKCS12 \
      -storepass changeit -keypass changeit -alias mock -keyalg RSA -keysize 2048 \
      -validity 3650 -dname "CN=127.0.0.1" >/dev/null 2>&1 ) \
    || fail "could not generate the mock modem cert in $WORK/run"
  cp test/sec.props "$WORK/run/sec.props"

  PORT=${MOCK_PORT:-18443}
  for entry in "${SELECTED_MOCK[@]}"; do
    name=${entry%%:*}; flags=${entry#*:}
    # LegacyServer loads srv.p12 from its working directory.
    # shellcheck disable=SC2086
    ( cd "$WORK/run" && exec "$JAVA" -Djava.security.properties=sec.props \
        -Dfile.encoding=UTF-8 $flags -cp "$RUN_CP" LegacyServer "$PORT" \
        TLSv1 TLS_RSA_WITH_AES_256_CBC_SHA ) > "$WORK/run/mock-$name.log" 2>&1 &
    MOCK_PID=$!
    # Wait until the mock says it is up (or dies), instead of a fixed sleep.
    up=0
    for _ in $(seq 1 50); do
      grep -q 'legacy server up' "$WORK/run/mock-$name.log" 2>/dev/null && { up=1; break; }
      kill -0 "$MOCK_PID" 2>/dev/null || break
      sleep 0.2
    done
    if [ $up -ne 1 ]; then
      echo "=== $name FAILED (mock modem did not start on port $PORT) ==="
      cat "$WORK/run/mock-$name.log"
      FAILED+=("$name")
    else
      run_suite "$name" "$JAVA" -Dfile.encoding=UTF-8 -cp "$RUN_CP" \
        "com.ahmed.modemlogin.$name" "$PORT"
    fi
    kill "$MOCK_PID" 2>/dev/null; wait "$MOCK_PID" 2>/dev/null; MOCK_PID=""
    PORT=$((PORT + 1))
  done
fi

echo
echo "run-tests: ${#PASSED[@]} passed, ${#FAILED[@]} failed"
if [ "${#FAILED[@]}" -ne 0 ]; then
  printf '  FAILED: %s\n' "${FAILED[@]}"
  exit 1
fi
echo "run-tests: ALL SELECTED SUITES PASSED"
