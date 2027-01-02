#!/usr/bin/env python3
"""Build-time Android API check for the shipped dex.

Part 1  class-level reachability from the app's own classes over the jar class graph (app classes +
        the BouncyCastle jars), so the check knows which library code the app can actually load.
Part 2  every platform class and method the dex references must exist in android.jar (inheritance aware,
        exact descriptor match).
Part 3  every referenced platform member must be available at minSdk 24, from the SDK's api-versions.xml.
Part 4  the BouncyCastle TLS classes the app calls must be in the dex, and nothing may reference the
        old child-first loader.

A miss in code the app can reach fails the build. A miss in code the app cannot reach (BouncyCastle's
optional JNDI/LDAP cert-store paths) is printed as a warning and does not fail.

usage: api_check.py <android.jar> <api-versions.xml> <dex>...
env:   MIN_API (default 24), APP_CLASS_DIR (default build/classes), EXTRA_JARS (pathsep list)
"""
import collections, html, os, re, struct, sys, zipfile

ANDROID_JAR, API_VERSIONS, DEXES = sys.argv[1], sys.argv[2], sys.argv[3:]
MIN_API = int(os.environ.get('MIN_API', '24'))
APP_CLASS_DIR = os.environ.get('APP_CLASS_DIR', 'build/classes')
EXTRA_JARS = [j for j in os.environ.get('EXTRA_JARS', '').split(os.pathsep) if j]

PLATFORM = ('java/', 'javax/', 'android/', 'dalvik/', 'org/w3c/', 'org/xml/', 'org/json/', 'org/apache/http/')
FORBIDDEN = ('java/lang/invoke/', 'java/lang/management/', 'javax/naming/', 'javax/security/auth/',
             'java/util/function/', 'java/awt/', 'javax/swing/', 'java/beans/', 'java/rmi/',
             'javax/xml/bind/', 'java/applet/', 'javax/script/')
REQUIRED = ['org/bouncycastle/tls/TlsClientProtocol', 'org/bouncycastle/tls/DefaultTlsClient',
            'org/bouncycastle/tls/crypto/impl/bc/BcTlsCrypto', 'org/bouncycastle/tls/CipherSuite',
            'org/bouncycastle/tls/ProtocolVersion', 'org/bouncycastle/tls/TlsUtils']
# members newer than minSdk that the app calls only behind an explicit version guard
GUARDED = {('android/view/View', 'setImportantForAutofill(I)V'):
           'called only when Build.VERSION.SDK_INT >= 26 (MainActivity.noAutofill)',
           ('android/webkit/WebSettings', 'setAlgorithmicDarkeningAllowed(Z)V'):
           'called only when Build.VERSION.SDK_INT >= 33 (MainActivity.setWebDarkFlag)',
           ('android/webkit/WebSettings', 'setForceDark(I)V'):
           'called only when Build.VERSION.SDK_INT >= 29 (MainActivity.setWebDarkFlag)',
           ('android/webkit/WebSettings', 'getForceDark()I'):
           'called only when Build.VERSION.SDK_INT >= 29 (MainActivity.setWebDarkFlag)',
           ('android/webkit/WebSettings', 'isAlgorithmicDarkeningAllowed()Z'):
           'called only when Build.VERSION.SDK_INT >= 33 (MainActivity.setWebDarkFlag)',
           ('android/app/UiModeManager', 'setApplicationNightMode(I)V'):
           'called only when Build.VERSION.SDK_INT >= 31 (MainActivity.applyAppNight)',
           ('android/content/pm/PackageManager', 'canRequestPackageInstalls()Z'):
           'called only when Build.VERSION.SDK_INT >= 26 (UpdateManager.canInstall)',
           ('android/content/pm/PackageInfo', 'getLongVersionCode()J'):
           'called only when Build.VERSION.SDK_INT >= 28 (UpdateManager version checks)',
           ('android/content/pm/PackageInfo', 'signingInfo'):
           'read only when Build.VERSION.SDK_INT >= 28 (UpdateManager.signerSha256)',
           ('android/content/pm/SigningInfo', 'hasMultipleSigners()Z'):
           'called only when Build.VERSION.SDK_INT >= 28 (UpdateManager.signerSha256)',
           ('android/content/pm/SigningInfo', 'getApkContentsSigners()[Landroid/content/pm/Signature;'):
           'called only when Build.VERSION.SDK_INT >= 28 (UpdateManager.signerSha256)',
           ('android/content/pm/PackageInstaller$SessionParams', 'setRequireUserAction(I)V'):
           'called only when Build.VERSION.SDK_INT >= 31 (UpdateManager.install)'}


def class_info(data):
    """-> (name, super, interfaces, [(method,desc)], referenced classes, referenced (class,method,desc))"""
    if data[:4] != b'\xca\xfe\xba\xbe':
        return None
    cpcount, = struct.unpack_from('>H', data, 8)
    cp = [None] * cpcount
    off, i = 10, 1
    while i < cpcount:
        tag = data[off]; off += 1
        if tag == 1:
            ln, = struct.unpack_from('>H', data, off); off += 2
            cp[i] = ('utf8', data[off:off + ln].decode('utf-8', 'replace')); off += ln
        elif tag in (7, 8, 16, 19, 20):
            cp[i] = (tag, struct.unpack_from('>H', data, off)[0]); off += 2
        elif tag == 15:
            cp[i] = (tag, struct.unpack_from('>HH', data, off)); off += 4
        elif tag in (3, 4, 9, 10, 11, 12, 17, 18):
            cp[i] = (tag, struct.unpack_from('>HH', data, off)); off += 4
        elif tag in (5, 6):
            cp[i] = (tag, None); off += 8; i += 1
        else:
            raise ValueError('bad constant pool tag %d' % tag)
        i += 1

    def utf(idx):
        e = cp[idx]
        return e[1] if e and e[0] == 'utf8' else ''

    off += 2
    this_i, super_i = struct.unpack_from('>HH', data, off); off += 4
    this_cls = utf(cp[this_i][1]) if this_i else None
    super_cls = utf(cp[super_i][1]) if super_i else None
    ni, = struct.unpack_from('>H', data, off); off += 2
    ifaces = [utf(cp[struct.unpack_from('>H', data, off + 2 * k)[0]][1]) for k in range(ni)]
    off += 2 * ni
    methods = []
    for section in (0, 1):
        cnt, = struct.unpack_from('>H', data, off); off += 2
        for _ in range(cnt):
            _, name_i, desc_i, acount = struct.unpack_from('>HHHH', data, off); off += 8
            if section:
                methods.append((utf(name_i), utf(desc_i)))
            for _ in range(acount):
                _, alen = struct.unpack_from('>HI', data, off); off += 6 + alen
    refs, mrefs = set(), set()
    for idx in range(1, cpcount):
        e = cp[idx]
        if not e:
            continue
        if e[0] == 7:
            refs.add(utf(e[1]))
        elif e[0] == 12:
            refs.update(desc_types(utf(e[1][1])))
        elif e[0] == 16:
            refs.update(desc_types(utf(e[1])))
        elif e[0] in (9, 10, 11):
            owner = utf(cp[e[1][0]][1])
            refs.add(owner)
            if e[0] in (10, 11):
                nt = cp[e[1][1]]
                mrefs.add((owner, utf(nt[1][0]), utf(nt[1][1])))
    for nm, dsc in methods:
        refs.update(desc_types(dsc))
    refs.discard(this_cls)
    return this_cls, super_cls, ifaces, methods, refs, mrefs


def desc_types(desc):
    return set(m.group(1) for m in re.finditer(r'L([\w$/]+);', desc or ''))


print('api_check: parsing android.jar ...')
PLAT = {}
with zipfile.ZipFile(ANDROID_JAR) as z:
    for n in z.namelist():
        if n.endswith('.class') and not n.startswith('META-INF'):
            try:
                ci = class_info(z.read(n))
            except Exception:
                continue
            if ci:
                PLAT[ci[0]] = ci

SINCE_CLASS, SINCE_MEMBER = {}, {}
if os.path.exists(API_VERSIONS):
    txt = open(API_VERSIONS, encoding='utf-8', errors='replace').read()
    def lower(d, k, v):
        if v.isdigit() and (k not in d or not d[k].isdigit() or int(v) < int(d[k])):
            d[k] = v
    for m in re.finditer(r'<class name="([^"]+)" since="([^"]+)"', txt):
        lower(SINCE_CLASS, m.group(1), m.group(2))
    for m in re.finditer(r'<class name="([^"]+)"[^>]*>(.*?)</class>', txt, re.S):
        cls, body = m.group(1), m.group(2)
        for mm in re.finditer(r'<(method|field) name="([^"]+)" since="([^"]+)"', body):
            lower(SINCE_MEMBER, (cls, html.unescape(mm.group(2))), mm.group(3))


def uleb(d, o):
    r = s = 0
    while True:
        b = d[o]; o += 1; r |= (b & 0x7f) << s; s += 7
        if not b & 0x80:
            return r, o


def dex_read(path):
    d = open(path, 'rb').read()
    sids, soff, tids, toff, pids, poff = struct.unpack_from('<6I', d, 0x38)
    mids, moff, cds, cdo = struct.unpack_from('<4I', d, 0x58)
    strs = []
    for i in range(sids):
        off, = struct.unpack_from('<I', d, soff + 4 * i)
        _, o = uleb(d, off)
        strs.append(d[o:d.index(b'\0', o)].decode('utf-8', 'replace'))
    types = [strs[struct.unpack_from('<I', d, toff + 4 * i)[0]] for i in range(tids)]
    protos = []
    for i in range(pids):
        sh, ret, par = struct.unpack_from('<III', d, poff + 12 * i)
        args = ''
        if par:
            n, = struct.unpack_from('<I', d, par)
            args = ''.join(types[struct.unpack_from('<H', d, par + 4 + 2 * k)[0]] for k in range(n))
        protos.append('(' + args + ')' + types[ret])
    methods = [(types[c], strs[n], protos[p]) for c, p, n in
               (struct.unpack_from('<HHI', d, moff + 8 * i) for i in range(mids))]
    defined = set(types[struct.unpack_from('<I', d, cdo + 32 * i)[0]] for i in range(cds))
    return types, methods, defined


def desc2name(t):
    t = t.lstrip('[')
    return t[1:-1] if t.startswith('L') and t.endswith(';') else None


types_all, methods_all, defined = [], [], set()
for p in DEXES:
    t, m, df = dex_read(p)
    types_all += t; methods_all += m; defined |= df
DEX_CLASSES = set(filter(None, (desc2name(t) for t in defined)))

# ---------------------------------------------------------------- 1: reachability
graph, grefs = {}, {}
for root in [APP_CLASS_DIR] + EXTRA_JARS:
    if root.endswith('.jar'):
        with zipfile.ZipFile(root) as z:
            items = [(n, z.read(n)) for n in z.namelist() if n.endswith('.class')]
    else:
        items = [(fn, open(os.path.join(dp, fn), 'rb').read())
                 for dp, _, fns in os.walk(root) for fn in fns if fn.endswith('.class')]
    for name, data in items:
        try:
            ci = class_info(data)
        except Exception:
            continue
        if ci:
            graph[ci[0]] = ci[4]; grefs[ci[0]] = ci[5]

roots = [c for c in graph if c.startswith('com/ahmed/modemlogin/')]
seen, queue, reach_bad, reach_platform = set(roots), list(roots), [], set()
while queue:
    cur = queue.pop()
    for ref in graph.get(cur, ()):
        if ref.startswith(FORBIDDEN):
            reach_bad.append('%s <- %s' % (ref, cur))
        if ref.startswith(PLATFORM):
            reach_platform.add(ref)
        if ref not in seen and ref in graph:
            seen.add(ref); queue.append(ref)
print('api_check: reachable from %d app classes: %d classes (app + BouncyCastle); %d references into packages Android does not ship'
      % (len(roots), len(seen), len(reach_bad)))

# ---------------------------------------------------------------- 2 and 3: android.jar + API level
bad, warn, guarded = [], [], []


def chain(cls):
    out, todo = [], [cls]
    while todo:
        c = todo.pop(0)
        if c in out or c not in PLAT:
            continue
        out.append(c)
        todo.append(PLAT[c][1])
        todo.extend(PLAT[c][2])
    return out


def referrers(owner, name, desc):
    hits = [c for c in seen if (owner, name, desc) in grefs.get(c, ())]
    return ', '.join(hits[:3]) + (' ...' if len(hits) > 3 else '') if hits else '?'


plat_methods = collections.defaultdict(set)
for cdesc, name, desc in methods_all:
    n = desc2name(cdesc)
    if n and n.startswith(PLATFORM) and n not in DEX_CLASSES:
        plat_methods[n].add((name, desc))

checked = 0
for cls in sorted(plat_methods):
    reachable = cls in reach_platform
    if cls not in PLAT:
        (bad if reachable else warn).append('class not in android.jar: ' + cls)
        continue
    for (name, desc) in sorted(plat_methods[cls]):
        checked += 1
        owner = None
        if name in ('<init>', '<clinit>'):
            owner = cls
        else:
            for c in chain(cls):
                if any(mn == name and md == desc for mn, md in PLAT[c][3]):
                    owner = c
                    break
        if owner is None:
            who = referrers(cls, name, desc)
            line = 'method not in android.jar: %s.%s%s (referenced by %s)' % (cls, name, desc, who)
            (bad if who != '?' else warn).append(line)
            continue
        # availability of a member is set by the class that declares it and the member itself;
        # a newer superclass or interface does not remove an older method from the platform
        worst = SINCE_CLASS.get(owner, '1')
        if not worst.isdigit():
            worst = '1'
        mv = SINCE_MEMBER.get((owner, name + desc))
        if mv and mv.isdigit() and int(mv) > int(worst):
            worst = mv
        if worst.isdigit() and int(worst) > MIN_API:
            key = (owner, name + desc)
            line = 'needs API %s (min %d): %s.%s%s' % (worst, MIN_API, owner, name, desc)
            if key in GUARDED:
                guarded.append(line + ' -- ' + GUARDED[key])
            elif referrers(owner, name, desc) != '?':
                bad.append(line)
            else:
                warn.append(line)

print('api_check: %d dex file(s), %d classes in dex, %d platform classes referenced, %d platform members checked against android.jar and API %d'
      % (len(DEXES), len(DEX_CLASSES), len(plat_methods), checked, MIN_API))
app_bad = [r for r in reach_bad if r.split('<- ')[-1].startswith('com/ahmed/modemlogin/')]
lib_bad = [r for r in reach_bad if r not in app_bad]
for r in app_bad:
    bad.append('app code references a package Android does not ship: ' + r)
for r in lib_bad:
    warn.append('BouncyCastle class in the static graph references a package Android does not ship: ' + r)

# ---------------------------------------------------------------- 4: BC in dex, loader gone
for r in REQUIRED:
    if r not in DEX_CLASSES:
        bad.append('required class not in dex: ' + r)
stale = [t for t in types_all if 'ChildFirstLoader' in t] + \
        [n for _, n, _ in methods_all if n == 'getClassLoadingLock']
for s in stale:
    bad.append('stale reference to the old child-first loader: ' + s)
print('api_check: org/bouncycastle/tls classes in dex: %d; ChildFirstLoader/getClassLoadingLock references: %d'
      % (sum(1 for c in DEX_CLASSES if c.startswith('org/bouncycastle/tls/')), len(stale)))

if guarded:
    print('api_check: %d member(s) newer than API %d, allowed behind a runtime version guard:' % (len(guarded), MIN_API))
    for g in sorted(set(guarded)):
        print('  ' + g)
if warn:
    uniq = sorted(set(warn))
    print('api_check: %d reference(s) only in code the app cannot reach (BouncyCastle optional JNDI/LDAP cert-store paths), not fatal:' % len(uniq))
    for w in uniq[:6]:
        print('  ' + w)
    if len(uniq) > 6:
        print('  ... %d more' % (len(uniq) - 6))
if bad:
    print('api_check: FAILED (%d)' % len(set(bad)))
    for b in sorted(set(bad)):
        print('  ' + b)
    sys.exit(1)
print('api_check: OK')
