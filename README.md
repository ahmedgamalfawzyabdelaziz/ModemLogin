# Modem Login (ZTE ZXHN H168N V3.1)

An Android app that opens the modem's own admin page, `https://192.168.1.1`, inside the app and
keeps it usable. The router is an old ZTE ZXHN H168N V3.1: it only speaks TLS 1.0 with RSA key
exchange and no modern cipher suites, which Android 10+ (and Android 16 in particular) refuses to
negotiate. A WebView on its own cannot load the page, so the app does the TLS itself.

- One screen, Arabic, right to left, built for a 400-440 dp wide phone.
- One permission: `android.permission.INTERNET`. No storage, no location, no accounts.
- No hardcoded credentials. A username and password typed on the modem's own login page can be
  remembered, encrypted with AES/GCM under a key in the Android Keystore.
- The app never writes to the modem. It reads pages and posts the login form the page itself posts.

## How it works

1. `LegacyTlsProxy` starts a reverse proxy on `127.0.0.1` (loopback only) and picks the port.
2. The WebView loads `http://127.0.0.1:<port>/`. Cleartext HTTP is allowed for loopback only
   (`network_security_config.xml`), everything else stays blocked.
3. The proxy talks to the modem over a TLS stack of its own:
   - `RawTlsConnector`: a hand-written TLS 1.0 client (RSA key exchange, AES-CBC + HMAC-SHA1).
     This is the path that works on the modem, because nothing in the platform stack will.
   - `BcTlsConnector`: BouncyCastle, tried first when it can.
   - `PlatformTlsConnector`: the stock stack, kept for diagnostics only; it cannot work on this
     firmware on modern Android.
   `TlsProbe` tries them in order and remembers which one the modem accepted.
4. The modem answers HTTP/1.0, closes after every response and holds one conversation at a time.
   So the proxy uses a single serial upstream connection, no warm-up, and a disk cache
   (`DiskCache`) that serves repeat pages without touching the modem.
5. HTML responses are rewritten: absolute URLs are pointed back at the proxy, and a small viewport
   meta plus `max-width` rules are injected so the modem's fixed 980 px layout fits the phone
   width instead of shrinking to 4 dp text. The page keeps the modem's own colours; nothing is
   recoloured.
6. `SettingsAudit` walks the modem's own pages once per session to collect the live values, and
   `StatusStrip` shows connection state. `AppLog` keeps a redacted log that the user can share.

## Layout

```
AndroidManifest.xml     one activity + a FileProvider for the log; INTERNET only
src/com/ahmed/modemlogin/
  MainActivity.java     the single activity: WebView, splash, settings sheet, RTL chrome
  LegacyTlsProxy.java   loopback reverse proxy, serial upstream, rewrite + fit injection
  RawTlsConnector.java  hand-written TLS 1.0 client (the one that works on the modem)
  BcTlsConnector.java   BouncyCastle path
  PlatformTlsConnector.java, TlsProbe.java, TlsSession.java, TlsConnector.java
  DiskCache.java        page cache on disk
  SettingsAudit.java    reads the modem's status pages
  CredentialStore.java  AES/GCM over the Android Keystore
  AppLog.java           redacted log + share
  Prefs.java, Bidi.java, GearView.java, StatusStrip.java, LogFileProvider.java
res/                    layouts, strings (Arabic), icons, network security config
build.sh                the whole build: aapt2, javac, d8, zipalign, apksigner
api_check.py            verifies every platform API the dex uses exists at minSdk
test/                   JVM harness: mock modem + the suites listed below
```

There is no Gradle project on purpose. The build is a shell script and five SDK tools, which keeps
the APK small and the build reproducible without AndroidX or Kotlin.

## Build

Requirements:

- JDK 17
- Android SDK: build-tools 34.0.0 and platform 34 (`$SDK`, default `$HOME/sdk/android`)
- BouncyCastle `bcprov-jdk18on`, `bctls-jdk18on`, `bcutil-jdk18on` 1.78.1 in `$LIB`
  (default `$HOME/sdk/lib`). They are dexed into the app.
- python3 (for `api_check.py`)

Signing credentials come from the environment, never from the tree:

```
export MODEM_STOREPASS='...'      # keystore password
export MODEM_KEYPASS="$MODEM_STOREPASS"
./build.sh                        # writes ModemLogin.apk
```

`build.sh` creates `keystore.jks` on first run if it is missing, then signs with it. Keep the same
keystore between releases or Android will refuse the update. The keystore and `signing.env` are
git-ignored and are not part of this repository.

## Tests

The suites are plain `main()` classes against a local mock modem; there is no JUnit.

```
cd test
export JAVA_HOME=...; LIB=$HOME/sdk/lib
CP="$LIB/bcprov.jar:$LIB/bctls.jar:$LIB/bcutil.jar"
./make-cert.sh                                     # throwaway cert for the mock, if srv.p12 is missing
mkdir -p out && javac -encoding UTF-8 -cp "$CP" -d out \
  ../src/com/ahmed/modemlogin/*.java ../build/gen/BcVersion.java *.java
java -Djava.security.properties=sec.props -cp "out:$CP" LegacyServer 8443 TLSv1 TLS_RSA_WITH_AES_256_CBC_SHA &
java -cp "out:$CP" com.ahmed.modemlogin.SerialTest 8443        # serial connection, no warm-up
java -cp "out:$CP" com.ahmed.modemlogin.SerialAuditTest 8443   # audit on the serial connection
java -cp "out:$CP" ProxyTest 8443 app                          # proxy behaviour end to end
java -cp "out:$CP" com.ahmed.modemlogin.LogTest                # log redaction
java -cp "out:$CP" com.ahmed.modemlogin.AuditReasonTest        # status classification
java -cp "out:$CP" com.ahmed.modemlogin.ResumeProbe 127.0.0.1 8443   # session resumption probe
```

`test/ResumeServer.java` is a small TLS server that does keep sessions; point `ResumeProbe` at it
to see the other outcome. `sec.props` re-enables the legacy algorithms the JDK disables, for the
mock only.

## Not in this repository

- build outputs (`build/`, `*.apk`)
- the signing keystore (`keystore.jks`), `signing.env`, and any password
- the mock server's self-signed key material (`test/srv.p12`, regenerate with `test/make-cert.sh`)
- git history of the original working copy
