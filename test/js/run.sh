#!/bin/sh
# The auto-login script, tested outside the phone. Run from the repo root.
set -e
cd "$(dirname "$0")/../.."
python3 test/js/extract-script.py src/com/ahmed/modemlogin/MainActivity.java > /tmp/autologin.js
node --check /tmp/autologin.js
node test/js/click-timing.js /tmp/autologin.js
node test/js/attempt1.js /tmp/autologin.js
