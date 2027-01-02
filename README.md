# Modem Login (ZTE ZXHN H168N V3.1)

A personal Android app that opens the admin page of one specific router, the ZTE ZXHN H168N V3.1,
inside the app itself. The router is at `192.168.1.1` and serves its page over HTTPS with TLS 1.0,
which current Android versions refuse to negotiate, so no ordinary browser or WebView on the phone
can open it at all. This app can, and it keeps the page usable: it fills the login form, signs in,
and shows the router's own pages. Since 4.2 the app opens on a five-page Arabic shell
(Home, Landline, Diagnostics, Router Settings, Account). Since 4.3.0 Home, Landline and
Account show real snapshots only: with no official WE reading and no router reading yet they say
«لسه ما اتصلتش» / «غير متاح» instead of showing mock numbers. Diagnostics and Router Settings render real local state; unavailable
capabilities are stated plainly. The original router page opens from a button on Home and
Router Settings, and no router connection starts until that button is tapped.

It is built for one person and one router. It is not a general router client and it will not work
with a different model.

## Why it exists

Three facts about this firmware explain the whole design.

1. The router only speaks TLS 1.0 with RSA key exchange, and only three old cipher suites. Android
   16 removed TLS 1.0 from its own TLS stack, so the platform cannot connect to it, ever.
2. Every plain HTTP request to the router is redirected to HTTPS, so there is no easy way around the
   TLS problem.
3. Libraries that still support TLS 1.0, such as BouncyCastle, send a modern ClientHello, and this
   firmware answers it with a fatal alert. The handshake only succeeds when the hello is a plain
   TLS 1.0 hello with no extensions and a short cipher list.

So the app speaks TLS itself. `RawTlsConnector` builds that hello byte by byte, finishes the
handshake in its own code (RSA key exchange, AES-CBC with HMAC-SHA1), and talks HTTP/1.0 to the
router over it. A small reverse proxy on `127.0.0.1` sits in front of that connection, and the
WebView loads the proxy over plain HTTP, which the app allows for loopback addresses only.

## How the login works

The router's login page does not accept a form post from just anywhere. In testing, a POST built by
the app was refused even with a correct user name, password, token and session cookie, while the
page's own submit went through. So the app does what a person does: it fills the two fields and
clicks the page's own login control, and the page's script fetches its token and posts the form
itself. The app waits until the page's script is ready to receive that click, and if nothing
happens it clicks once more.

The user name and password are stored encrypted on the phone, in a file in the app's private
storage, under a key that lives in the Android Keystore. They are never kept in preferences and
never appear in the log.

## What is in the app

- Five Arabic RTL pages (Home, Landline, Diagnostics, Router Settings, Account), light and
  dark following the system, teal/navy. Home, Landline and Account render dated real snapshots
  with their source, or an explicit not-connected/unavailable state; Diagnostics and Router
  Settings show real state; Wi-Fi change is gated until backup/rollback is proven.
- Phase 2 read-only foundation: quota/DSL/device snapshot models with explicit unknowns, local
  24-month snapshot history with redacted export and delete, quota calculations and exhaustion
  forecast from real snapshots only, and GET-only router discovery through the session the user
  already signed in to. Discovery only reads an explicit allowlist: capped pages the user
  actually visited (action/config names rejected, query extras dropped), the home page,
  documented fallbacks, and status-like pages linked by href/frame/GET-form/script literals.
  Redirects are revalidated, unrecognised fields stay
  unavailable. No WE endpoint is guessed: the official portal is opened in-app (below) and only
  its visible quota page is read, after the user signs in personally.
- The original router page, unchanged in purpose, behind a «صفحة الراوتر» button on Home and
  Router Settings. Back returns to the shell.
- All controls sit behind one small corner menu, which holds: the saved login, connection details,
  a speed test, a network check, a read-only settings check, the cache controls, and the app's log.
- A page pack can be embedded in the APK (the login page's static files), so the login page
  draws immediately. Builds without one are labelled `no-pagepack` in the APK name and
  versionName; the page then loads and caches from the router itself.
- A disk cache for static files, so repeat visits do not touch the router.
- A speed test that runs only when tapped, a network check (router, DNS, internet), and a settings
  check that reads the router's own pages and suggests improvements. The settings check never
  changes anything on the router.
- A redacted, shareable log includes the build line `start version 4.4.1-no-pagepack (46)`, so you can identify the installed build.
- Modem file responses are captured and saved locally. On Android 10 and later they go to Downloads; on earlier versions they go to the app-specific Downloads folder.
- In-app update on the Account page: a throttled check on open plus an always-available
  «التحقق من التحديثات» button against the public GitHub Releases of this repository (no token).
  Downloading starts only on tap, shows real percent/speed/size, can be cancelled and resumed,
  and the APK is offered for install only after its SHA-256, signing certificate (pinned),
  package name and newer versionCode all verify; the system installer then opens automatically (Android confirmation still required).
  That adds `android.permission.REQUEST_INSTALL_PACKAGES`; Android still asks the user to
  allow unknown-sources installs for this app before the first update install.
- Diagnostics export on the Diagnostics and Account pages: a user-triggered redacted `.txt`
  (build/Android/device, TLS/cache/performance state, and the last discovery trace with every
  attempted page basename, HTTP/content-type category, timing, label/value/client counts, and
  rejection reason). Only the last trace is kept locally (capped, replaceable, deletable); no
  passwords, tokens, cookies, full MACs, device IPs, IPv6 addresses, device names, SSIDs,
  PPPoE usernames, line numbers, query strings, or signed URLs are included, and nothing is
  uploaded automatically.
- Official WE portal (`https://my.te.eg`, exact official hosts only) in its own WebView: the user
  signs in personally (CAPTCHA/2FA are theirs to complete, never bypassed), then «قراءة الباقة»
  reads only the visible text of the quota page and saves a dated official snapshot shown on Home
  and Account. Username/password are saved only if the user explicitly enters them in the app,
  encrypted with AES/GCM under an Android Keystore key on the phone only (`allowBackup=false`, so
  no cloud backup and a reinstall deletes them; never logged or in diagnostics export). Autofill
  and bounded auto-relogin (max two attempts, ten minutes apart, then a six-hour pause; never
  after CAPTCHA or a rejected login) happen only on the exact official host, so reopening WE
  normally lands already connected; WE may still force expiry, in which case the app says so.
  Editing/deleting saved WE data asks for the device credential when one is set, and a delete
  button removes credentials, cookie backup and the WebView session. A failed quota parse saves a
  structure-only trace (known labels/counts, no identifiers) included in diagnostics export.
- Permissions: `INTERNET` and `REQUEST_INSTALL_PACKAGES`. No storage permission, location, or accounts.

## How it fits together

```
MainActivity            the single activity: WebView, connecting screen, the menu, the log view
LegacyTlsProxy          loopback reverse proxy: rewrites URLs, injects a viewport fix, caches
  RawTlsConnector       hand-written TLS 1.0 client, the one that works on this router
  BcTlsConnector        BouncyCastle path, tried first when it can work
  PlatformTlsConnector  the stock stack, kept for diagnostics only, cannot work on Android 16
DiskCache               static files on disk, served without touching the router
PagePack                the 40 static files inside the APK
CredentialStore         user name and password, AES/GCM under an Android Keystore key
SettingsAudit           reads the router's status pages, suggests, never writes
RealData                read-only snapshots, conservative parsers, GET-only discovery + trace
DiagnosticsExport       redacted diagnostics .txt and capped last-discovery trace store
UpdaterCore             GitHub Releases parsing, allowlisted https download/resume, SHA-256
UpdateManager           update state machine, archive verification, installer handoff
AppLog                  redacted log, shareable from the menu
```

The router answers HTTP/1.0, closes the connection after every response and holds one conversation
at a time, so the proxy keeps a single serial upstream connection and no warm-up.

## How to build it

Requirements:

- JDK 17
- Android SDK with build-tools 34.0.0 and platform 34 (`$SDK`, default `$HOME/sdk/android`)
- BouncyCastle 1.78.1: `bcprov-jdk18on`, `bctls-jdk18on`, `bcutil-jdk18on`, in `$LIB`
  (default `$HOME/sdk/lib`). They are dexed into the app.
- python3, for `api_check.py`

There is no Gradle project. `build.sh` runs the five SDK tools directly: `aapt2`, `javac`, `d8`,
`zipalign` and `apksigner`. That keeps the APK small and the build reproducible without AndroidX
or Kotlin.

```
export KEYSTORE_FILE=/path/to/keystore.jks   # existing release keystore
export KEY_ALIAS='...'                       # signing key alias
export MODEM_STOREPASS='...'                 # keystore password
export MODEM_KEYPASS='...'                   # key password (no fallback)
./build.sh                        # writes ModemLogin-<versionName>.apk + .sha256
```

### Signing

`build.sh` **never generates a keystore or a key**. If `KEYSTORE_FILE` does not exist, or
`KEY_ALIAS`, `MODEM_STOREPASS` or `MODEM_KEYPASS` is unset, or the alias does not open with the
given store password, the build fails up front, before touching `build/`, and says exactly what is
missing. Keep the same keystore between releases, or Android will refuse to update the app in
place. The keystore, `signing.env` and any password are git-ignored and are not part of this
repository, and they never will be.

In GitHub Actions (`.github/workflows/build.yml`, on pushes to `phase1-foundation-ui` and manual
dispatch) the same four inputs come from the repository secrets `MODEMLOGIN_KEYSTORE_BASE64`,
`MODEMLOGIN_KEYSTORE_PASSWORD`, `MODEMLOGIN_KEY_ALIAS` and `MODEMLOGIN_KEY_PASSWORD`. There is no
pagepack secret: CI always builds the labelled no-pagepack APK (see below), runs the unit and
mock-modem suites first, verifies the signature with `apksigner`, prints the certificate SHA-256
and the APK SHA-256, and uploads the APK with its `.sha256` file as an artifact.

### Page pack labelling

If `pagepack.mpk` (or `$PACK`) is present it is embedded and the build is labelled
`with-pagepack`; if it is absent the build is labelled `no-pagepack`. The label appears in the APK
file name, in `versionName` (for example `4.2.1-no-pagepack`), in `build/build-info.txt`, and on
stdout, so a pack-less build can never be mistaken for a full one. `versionCode` is not changed by
the label, so upgrades keep working either way. Setting `PACK` explicitly to a missing file is a
hard failure rather than a silent no-pagepack build.

Other knobs, all optional: `SDK` (else `$ANDROID_SDK_ROOT`/`$ANDROID_HOME`/`$HOME/sdk/android`),
`LIB`, `BUILD_TOOLS_VERSION` (default `34.0.0`), `BT`, `PLATFORM` (default `android-34`),
`ANDROID_JAR`, `API_VERSIONS_XML`, `VERSION_CODE`, `VERSION_NAME`, `OUTPUT_APK`, `JAVA_HOME`.
BouncyCastle is pinned to 1.78.1: every jar in `$LIB` must report that version or the build fails.
The version defaults live at the top of `build.sh`. Bump the code for every release, so the APK
upgrades in place and the log names the build honestly.

`api_check.py` verifies that every platform API the dex reaches exists at the app's minimum SDK
(24), which is what catches accidental use of a newer API.

## Tests

The tests are plain `main()` classes against a local mock router, run on the JVM, with no JUnit.
`test/LegacyServer.java` is the mock: it imitates this firmware, including the login rules that
made the app what it is (a token that only the page's own control obtains, a session handed out by
the login page, a refusal until that session is carried). `test/js/run.sh` runs the injected page script under Node, where its click
timing and its never-post-by-itself rule can be checked without a phone.

The suites cover the proxy, raw TLS client, serial connection, disk cache, page pack, cold login path, skip logic, settings audit, log redaction, and modem download handoff.

```
LIB=/path/to/bc-jars test/run-tests.sh        # unit suites, no network
LIB=/path/to/bc-jars test/run-tests.sh mock   # mock-modem suites, loopback only
LIB=/path/to/bc-jars test/run-tests.sh all    # both
LIB=/path/to/bc-jars test/run-tests.sh PackTest SerialTest   # named suites
```

`test/run-tests.sh` is the portable runner: it compiles the Android-free sources and the selected
suites into a throwaway temp dir (nothing is written into the repository), generates the mock's
self-signed cert there, starts `LegacyServer` per mock suite with the `-D` flags that suite
documents, and exits non-zero if compilation or any suite fails — including a suite that prints
`FAIL` but exits 0. It needs the same BouncyCastle 1.78.1 jars in `$LIB` as the build.

## Privacy

No analytics, no crash reporting, no accounts. Network traffic is the app's requests to the
router on the local network through the loopback proxy, plus update checks/downloads from the
public GitHub Releases of this repository when the user opens the app (throttled) or taps check.
No token or account data is sent to GitHub. The saved login
is encrypted on the phone and stays there. The log is redacted before it is written: no passwords,
no cookie values.

## Known behaviour

- The first launch after an install or an update can be slow, sometimes twenty seconds or more.
  Two things cause it: the cache starts empty, so the router's page is fetched over its slow TLS,
  and on that one start the saved login can read back empty for the first few seconds. Every later
  launch is about six seconds from tap to the router's dashboard. If a first launch feels stuck,
  closing and reopening the app is enough.
- The router's TLS and its self-signed certificate are accepted without the checks a browser would
  make. That is a deliberate workaround for one device on a home network. Nothing here should be
  copied as a security model.
- The app reads the router and posts the router's own login form. It does not change router
  settings, and the settings check only suggests.

## Version history

| Version | What changed |
| --- | --- |
| 1.0 | First complete app: one screen, the router's page in a WebView, a connecting screen and a diagnostics screen. Only the platform TLS stack, which cannot connect on Android 16. |
| 1.1 | His own modem photo on the connecting screen; BouncyCastle bundled for a second TLS path. |
| 1.2 | Child-first class loader, so BouncyCastle loads on Android 16; per-protocol probe. |
| 1.3 | Per-suite probe. The router accepts TLS 1.0 with a hand-built hello of 32 suites and no extensions. |
| 1.4 | Short cipher lists through BouncyCastle, still refused by the router. |
| 1.5 | Hand-written TLS 1.0 client. The router's page opens on a phone for the first time. |
| 2.0 | Redesign: launcher icon from the modem photo, label "Zte login", one menu with the speed test, network check and a read-only settings check. |
| 2.1 | Speed: upstream connection reuse and a pool, a static file cache, performance numbers in diagnostics. |
| 2.2 | In-app redacted log, with a share action. |
| 2.3 | Fixes from a device log: audit reasons, prefetch failure, the platform line in diagnostics. |
| 2.4 | The extra features requested: night styling, a home-screen widget, the disk cache, and sharing the log. |
| 2.5 | Widget fix and the platform line. |
| 2.6 | The widget renders; night mode moved from injected CSS to the platform's own dark handling. |
| 2.7 | App chrome dark, the router's page still light. |
| 2.8 | Night mode rule fixes: images and box borders. |
| 2.9 | More night mode fixes from screenshots. |
| 3.0 | Night mode finished, images included. |
| 3.1 | Night mode removed entirely, by request. Source published to GitHub. |
| 3.2 | Page pack: the login page's 40 static files inside the APK, plus an export action for them. |
| 3.2.1 | The app clicks the page's own login control; its own token and POST path kept as a fallback. |
| 3.2.2 | No POST without a token: wait up to eight seconds for the token and say why if it never comes. |
| 3.2.3 | Token and click corrections from a device log. |
| 3.2.4 | Automatic login lands: the token POST first, then the page's own control. |
| 3.3 | Page pack seeding, an honest version line, and a "the login landed" log line. Cold open from about 35 s to about 2 s. |
| 3.4 | The pack seeds on a fresh install, and a dead dashboard entry is dropped so the app never opens on a stale page. |
| 3.5 | Click timing: the click is what starts the page's own token fetch, so it no longer waits for it. |
| 3.6 | The app learns that the click alone works on this firmware and skips its own POST, with a fallback. |
| 3.7 | Only the login page is cached, never a page from behind the login; one serial upstream connection. |
| 3.8 | Session priming before the click. |
| 3.9 | Priming deleted, the click is the first attempt on every start, and the login page keeps its own cookies so the click's first submit carries the session. |
| 4.0 | The saved login read says why it came back empty and asks again; the click waits for the page's script to be ready; one more click if nothing happens; the silent post-click check cut from 20 s to 4.5 s. |
| 4.1 | Captures modem file responses and saves them instead of letting the WebView drop them. |
| 4.2 | Phase 1 foundation: five-page Arabic RTL shell with labelled mock data (light/dark, teal/navy), original router page behind a button; loopback proxy now requires a per-process session secret, autofill/click limited to the confirmed login form, session cookies never cached, connection pool keyed by TLS identity; frozen build (never generates a signing key, no-pagepack labelled) with CI workflow and a portable test runner. New signing key: installing 4.2 over 4.1 requires uninstalling first, which clears the saved login. |
| 4.2.1 | Narrow experience fixes before first install: router-page failure now reopens on a clear retry card instead of a blank WebView; leaving/re-entering during load or login resumes without reloading or consuming an auto-login attempt; the demo state switcher is hidden in normal use (mock label and designed states remain); diagnostics before the router page was opened once explains that clearly in Arabic. |
| 4.5.10 | WLAN Device List with empty Name on the router reads count/IP/masked MAC with name shown unavailable from the router (never invented), hyphen MACs accepted, guessed seed pages no longer eat the discovery cap before real menu links, embedded SSID/guest values read. |
| 4.5.9 | Background self-login now uses the router page own Login click in a WebView behind the dashboard (the manual path that works on this firmware) instead of the app POST the firmware refuses; success hands the live session to discovery for live DSL/devices, bounded poll/cancel/pause, one session-drop relogin per minute. |
| 4.5.8 | Live refresh actually completes: a pause-cancelled automatic discovery resumes immediately on return to foreground (a user-pressed cancel does not), an expired router session is detected, dropped and re-logged-in once with saved credentials in the same minute, busy flags can no longer stick after an exception, the minute tick reschedules in finally, and a hidden router page no longer blocks dashboard refresh. Discovery reaches WLAN/Guest config pages GET-only (action parameters still rejected) including onclick menu links, so SSID/guest state/limits are read or a specific missing-reason is shown in the message, settings and trace. WE login fills service number/password first, then selects and confirms LandLine before enabling submit (never an unconfirmed submit), with bounded rechecks and a fresh attempt generation. Freshness row labels no longer break vertically beside long saved-reading values. |
| 4.5.7 | Auto-login matches the manual tap: the real Login control is found anywhere in the document (it and Frm_Logintoken live outside the form on this firmware, so the old in-form search + f.submit() bypassed the page handler and posted tokenless), the manual event order is replayed, the FakePasPassword decoy stays empty, credentials never travel in a GET/URL, and an attempt counts only when a login POST actually reaches the router. Discovery: the home page's own getpage/pid/nextpage device links outrank guessed seed pages (404 session_error) and device pages are accepted by the allowlist, with a specific devices-missing reason in the diagnostics trace. Freshness: identical re-reads advance the reading time/Showtime instead of deduping into a stale snapshot, the foreground refresh reads the router every minute from attempt start, and Home/Landline label readings live vs «محفوظة من كذا (منذ …)» with 12-hour ص/م time, never presenting saved data as live. Update: after download + SHA-256/signature verification the system installer opens automatically (Android confirmation still required, never silent); missing install permission routes to system settings and resumes on return. |
| 4.5.6 | Auto-login repair: the token field is resolved before the token value is fetched (a page read in between rotated SID and bound the token to the previous session), the login POST is rebuilt with exactly one fresh token last instead of appending it after the page's stale token, a refusal gets one bounded retry with a fresh token in the refusal session, the click script finds the token input outside the form and waits 6s before any second click on this slow router, and background self-discovery no longer rotates the session under a visible login form. Correct saved credentials are no longer refused by the app's own sequencing. |
| 4.5.5 | Self-discovery at app open: saved-login (identity-gated) plus always-queued allowlisted GET seeds read DSL, LAN/WLAN devices, the real Wi-Fi SSID and guest state/limits in the background, live every minute foreground-only, with per-page and overall deadlines, wavy progress and cancel; visited pages no longer displace the seeds and DSL+devices no longer stop the run before the WLAN page. The client table's `SSID1` interface label is rejected everywhere (including old snapshots) — the real SSID value is shown, or unavailable. Guest-network toggle and guest speed/data/time limits show the real read state and require explicit confirmation with current/proposed/risk, but execution stays gated until config backup and rollback are proven on this firmware; until then the app explains and opens the original router page, and unread limit types are shown unavailable, never invented or claimed unsupported. |
| 4.5.4 | In-app update install repair: the verified APK now installs through a PackageInstaller session with a real result receiver (pending-confirmation, success, and failure with the system reason), a recorded attempt so returning on the old version is a visible failure with the verified file kept for retry without re-downloading, and the narrow provider intent kept only as a fallback. |
| 4.5.3 | Router auto-login repair: only a confirmed login form consumes one of the two bounded attempts (dashboard/no-form pages no longer burn the cap), a landed login resets the episode, and a later explicit reopen starts a fresh bounded episode while rapid close/reopen keeps the cap. Saving router credentials inside the app encrypts them under Android Keystore, clears the password field, enables auto-login, and resets the cap; credentials are never accepted from chat, code, logs, or exports. |
| 4.5.2 | Router bar stays visible when the window shrinks or the page zooms: width is measured from the app window (not the full display, which overflowed split/shrunk windows and pushed buttons off-screen), compact labels survive every refresh, and scale/scroll re-raises the bar below overlays. WE keep-connected fixed: cookie backup is saved only from an authenticated page (a login page no longer overwrites it), restore never clobbers a live/rotated session, SPA-shell inspections retry until the form/quota renders, an auto-login attempt counts only when actually submitted, and a failed silent refresh no longer burns the six-hour window. CAPTCHA/2FA/rejection still hand control to the user. |
| 4.5.1 | Crash fix: 4.5.0 reused the router bar back view inside the WE portal bar during onCreate, so Android threw “child already has a parent” and the app died on cold start; WE now has its own back view and a regression check guards the single-parent invariant. |
| 4.5.0 | One-minute foreground auto-refresh; compact router bar in narrow/split windows; self-discovery with saved router login after one confirmed router identity, safe GET status-page seeds, no visiting every page; real diagnostics/settings pages; Wi-Fi name/password change dialog with current/proposed/risk and a hard backup/rollback gate (no unsafe write, original page fallback). BouncyCastle stays pinned at 1.78.1: newer releases exist, but upgrading the legacy TLS 1.0 path needs separate on-router proof and must not bloat or break the lightweight Java/build.sh app; no AndroidX/Material dependency was added for the same reason. |
| 4.4.4 | Live DOM snapshot recursively captures same-origin frames/iframes (depth/frame/size caps, secrets removed per document) and merges them, so a WLAN/LAN client table inside a frame is read; an incomplete shell home page is detected, its frame sources are followed GET-only (action/settings rejected) or home is re-read once, and a partial reading never replaces the last complete DSL snapshot. Discovery trace adds frameCount/frameSources/homeShell reason, redacted. |
| 4.4.3 | Devices from the real ZTE transposed WLAN/LAN Client table (clients as columns, labels as rows) and header DHCP/ARP tables; the live DOM snapshot is parsed as the page the user actually opened instead of always as home, so opening Local Network → WLAN Client Status and pressing discovery reads the visible table without replaying its session-sensitive URL. Router data auto-refreshes every 45 seconds only while the app is foreground and the router session is signed in, stops/cancels in background, has an immediate «تحديث الآن» button, shows last successful refresh in 12-hour time, and keeps the last good snapshot on failure. MAC masked in display/export; IPv6 presence only. |
| 4.4.1 | WE quota accuracy: explicit plan total in parentheses or brackets wins over rounded Remaining+Used sums, legacy rounded-sum snapshots are repaired on load, source precision/decimals are stored (Q2) and shown without invented .00 for whole-GB card values, decimal Usage Details values keep fractions, and renewal/expiry labels in Arabic and English (including Arabic month names) parse without guessing absent dates. |
| 4.4.0 | Discovery replays visited firmware pages with only allowlisted routing query keys (pid/nextpage), never logintoken/action/token parameters; 404 session-error documents are classified as path/query routing failures. DSL/client values are extracted without executing JS from embedded objects/arrays/assignments/element assignments and hidden non-secret inputs. WE parser supports the real card shape: plan total from [GB] and bare Remaining/Used numbers inside Usage Overview/Home Internet, with bill/inconsistent rejection. Diagnostics trace adds embedded-mechanism counts, preserved query key names only, and specific session-error/WE failure reasons. |
| 4.3.9 | Official WE portal in-app (exact my.te.eg/te.eg hosts): personal sign-in, visible quota-page reading into dated official snapshots, explicitly saved username/password encrypted under Android Keystore on-phone only with device-credential guard and delete, persistent session with bounded auto-relogin (never after CAPTCHA/rejection), silent six-hour refresh, and structure-only WE trace in diagnostics export. |
| 4.3.8 | Diagnostics export (.txt, redacted, user-shared only) from Diagnostics/Account, capped local last-discovery trace with per-page outcome/reason counts, specific discovery failure messages, frame/meta/GET-form/script menu-link following, opaque visited-page re-reads, redirect revalidation, and discovery-local cookie rotation without overwriting the live session. |
| 4.3.7 | DSL/client discovery reads firmware input-value and script-filled (Transfer_meaning) cells, never accepts a known label as a value, drops pre-fix shifted snapshots, follows onclick status menus to depth three with DSL/client priority, a 15 s per-page deadline, progress text and cancel; wavy progress has no track line under the wave. |
| 4.3.6 | Read-only discovery follows safe Internet/Local Network status links to depth two and parses the firmware DSL Link Information Up/Down pairs and WLAN/LAN Client-N blocks (IPv6 presence only, MAC masked in display/export); wavy teal progress for update download percent and indeterminate checks/discovery/router loading, respecting reduced motion. |
| 4.3.5 | In-app update button on the Account page with percent/speed download, cancel/resume, and SHA-256 + pinned-certificate + package + versionCode verification before the system installer opens on tap. |
| 4.3.4 | The original router page now has an always-visible Arabic top bar: «رجوع للوحة» exits to the shell without signing out of the router or killing the proxy session, and «اكتشاف قراءة فقط» returns to the shell and starts read-only discovery once the signed-in page has settled. |
| 4.3.3 | Static audit/diagnostics busy guards across recreation, cache-clear/save excluded during any check, and a locked single-start guard so recreation cannot launch duplicate router starts. |
| 4.3.2 | Final QA fixes after 4.3.1: diagnostics overlay no longer restores as stuck running, audit/diagnostics/discovery/reconnect/cache-clear/save are mutually exclusive with feedback, snapshot delete removes side files before the main file so failure stays truthful, expired-renewal quota hides contradictory forecast and account labels stale reads, export double-tap guard, and proxy creation is locked against recreation races. |
| 4.3.1 | Release gate fixes from an independent adversarial review of every button: recreation during discovery no longer freezes buttons or kills the router session, back navigates router history, speed test warns about quota first, destructive actions confirm, empty username rejected, account page shows messages, stale quota labelled, DSL values no longer merged across times, delete removes corrupt backup/temp too, scroll preserved, and discovery/audit/diagnostics/reconnect are mutually exclusive. WE still waits for the user to sign in personally; DSL/device fields remain unproven until discovery runs on the real router. |
| 4.3.0 | Phase 2 read-only foundation: real-snapshot models with source/time/explicit unknowns, local 24-month history with redacted export/delete, quota math and forecast from real snapshots only, conservative labelled parsers, GET-only router discovery through the signed-in session, and Home/Landline/Account showing not-connected/unavailable instead of mock numbers. WE official wiring still waits for the user to sign in personally and approve portal inspection; DSL/device fields remain unproven until discovery runs on the real router. |

## What is not in this repository

- Build outputs (`build/`, `*.apk`).
- The signing keystore, `signing.env`, and any password.
- The mock server's self-signed key material (`test/srv.p12`, regenerate with `test/make-cert.sh`).
- The page pack export as supplied; the copy inside the APK is built from it.
