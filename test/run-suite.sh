#!/bin/bash
# run-suite.sh <Class> <port> [mock -D flags...]
set -u
cd /downloads/ModemLogin/test || exit 1
export JAVA_HOME=$HOME/sdk/jdk-17.0.21.1+2
export PATH=$JAVA_HOME/bin:$PATH
LIB=$HOME/sdk/lib
CP="$LIB/bcprov.jar:$LIB/bctls.jar:$LIB/bcutil.jar"
CLS=$1
PORT=$2
shift 2
rm -rf cacheguard1 cacheguard2 prime1 prime2 stale1 pack1 cold1 clickfirst1 clickfirst2 coldlogin1 coldlogin2
java -Djava.security.properties=sec.props -Dfile.encoding=UTF-8 "$@" -cp "/tmp/tout:$CP" LegacyServer "$PORT" TLSv1 TLS_RSA_WITH_AES_256_CBC_SHA > /tmp/mock-$CLS.log 2>&1 &
MOCK=$!
sleep 3
java -Dfile.encoding=UTF-8 -cp "/tmp/tout:$CP" "com.ahmed.modemlogin.$CLS" "$PORT"
RC=$?
kill $MOCK 2>/dev/null
wait $MOCK 2>/dev/null
echo "=== $CLS exit=$RC ==="
exit $RC
