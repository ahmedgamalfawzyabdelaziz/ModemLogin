#!/bin/bash
# The test suites run a local mock modem over TLS. It needs a throwaway self-signed cert in
# srv.p12 (password "changeit"); the key material is deliberately not in the repo.
set -e
cd "$(dirname "$0")"
[ -f srv.p12 ] && { echo "srv.p12 already there"; exit 0; }
keytool -genkeypair -keystore srv.p12 -storetype PKCS12 -storepass changeit -keypass changeit \
  -alias mock -keyalg RSA -keysize 2048 -validity 3650 -dname "CN=127.0.0.1"
echo "wrote srv.p12 (self-signed, for the local mock only)"
