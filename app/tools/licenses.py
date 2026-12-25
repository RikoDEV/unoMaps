"""Writes androidApp/src/main/assets/licenses.json, the list behind Settings > About > Open-source licences.

Run from app/ after changing dependencies:

    ./gradlew -q :androidApp:dependencies --configuration releaseRuntimeClasspath > deps.txt
    python tools/licenses.py deps.txt

Names and licences come from the Maven POMs and from cargo; licence texts are the files the libraries ship.
"""
import glob
import hashlib
import json
import os
import re
import subprocess
import sys
import zipfile

APP = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ROOT = os.path.dirname(APP)
CACHE = os.path.expanduser('~') + '/.gradle/caches/modules-2/files-2.1/'
NAMES = {
    'The Apache Software License, Version 2.0': 'Apache-2.0',
    'The Apache License, Version 2.0': 'Apache-2.0',
    'BSD 2-Clause License': 'BSD-2-Clause',
}
# POMs that name no licence of their own (it is in a parent), and JNA, which offers two.
KNOWN = {'com.google.guava:listenablefuture': 'Apache-2.0', 'org.jspecify:jspecify': 'Apache-2.0', 'net.java.dev.jna:jna': 'Apache-2.0'}

# Libraries that ship no licence file: the one from the top of their own repository, kept in tools/licences.
UPSTREAM = {
    'com.stadiamaps.ferrostar:': 'ferrostar',
    'io.github.rallista:': 'valhalla-mobile',
    'org.maplibre.compose:': 'maplibre-compose',
    'org.maplibre.nativeffi:': 'maplibre-native-ffi',
    'org.maplibre.spatialk:': 'spatial-k',
    'uniffi': 'uniffi',
}

# C++ compiled into valhalla-mobile's native library, which no POM tells of (its src/vcpkg.json).
COMPILED_IN = [
    ('Valhalla', 'MIT', 'https://github.com/valhalla/valhalla', 'valhalla'),
    ('Protocol Buffers', 'BSD-3-Clause', 'https://github.com/protocolbuffers/protobuf', 'protobuf'),
    ('Boost', 'BSL-1.0', 'https://www.boost.org', 'boost'),
    ('RapidJSON', 'MIT', 'https://github.com/Tencent/rapidjson', 'rapidjson'),
    ('LZ4', 'BSD-2-Clause', 'https://github.com/lz4/lz4', 'lz4'),
    ('Abseil', 'Apache-2.0', 'https://github.com/abseil/abseil-cpp', 'abseil'),
]

texts = {}


def file_text(name):
    return keep(open(os.path.join(APP, 'tools', 'licences', name + '.txt'), encoding='utf-8').read())


def complete(library):
    for prefix, name in UPSTREAM.items():
        if library['name'].startswith(prefix):
            text = file_text(name)
            if text not in library['notices']:
                library['notices'].append(text)
            return library
    # A choice of licences that includes Apache is taken as Apache.
    if not library['notices'] and 'Apache-2.0' in library['licence'].split(' OR '):
        library['notices'] = [file_text('apache-2.0')]
    return library


def keep(text):
    text = text.replace('\r\n', '\n').strip()
    key = hashlib.sha1(text.encode()).hexdigest()[:10]
    texts[key] = text
    return key


def choices(expression):
    """The same choice written two ways is one licence: "MIT/Apache-2.0" and "Apache-2.0 OR MIT"."""
    if '(' in expression or ' AND ' in expression or ' WITH ' in expression:
        return expression
    return ' OR '.join(sorted(re.split(r'\s+OR\s+|/', expression)))


def android(deps):
    found = set()
    for line in open(deps, encoding='utf-8', errors='replace'):
        m = re.search(r'--- ([\w.\-]+):([\w.\-]+)(?::([\w.\-]+))?(?: -> ([\w.\-]+))?', line)
        if m and (m.group(4) or m.group(3)):
            found.add((m.group(1), m.group(2), m.group(4) or m.group(3)))
    for group, artifact, version in sorted(found):
        base = f'{CACHE}{group}/{artifact}/{version}/'
        poms = glob.glob(base + '*/*.pom')
        archives = [a for a in glob.glob(base + '*/*.aar') + glob.glob(base + '*/*.jar') if not a.endswith('-sources.jar')]
        if not poms:
            continue  # A constraint, not something that ships.
        pom = open(poms[0], encoding='utf-8', errors='replace').read()
        named = re.findall(r'<license>\s*<name>\s*(.*?)\s*</name>', pom, re.S)
        licence = KNOWN.get(f'{group}:{artifact}') or (NAMES.get(named[0], named[0]) if named else 'Unknown')
        url = re.search(r'<url>\s*(https?://[^<\s]+)', re.sub(r'<licenses>.*?</licenses>', '', pom, flags=re.S))
        notices = []
        for archive in archives:
            z = zipfile.ZipFile(archive)
            for name in z.namelist():
                if re.search(r'META-INF/.*(LICENSE|NOTICE|COPYING|licenses/.*\.txt)', name) and not name.endswith('/'):
                    notices.append(keep(z.read(name).decode('utf-8', 'replace')))
        yield {'name': f'{group}:{artifact}', 'version': version, 'licence': licence,
               'url': url.group(1) if url else None, 'notices': sorted(set(notices))}


def rust():
    def run(*args):
        return subprocess.run(['cargo', *args], cwd=ROOT, capture_output=True, text=True, encoding='utf-8', check=True).stdout

    tree = run('tree', '-p', 'unomaps-core', '--target', 'aarch64-linux-android', '-e', 'normal', '--prefix', 'none')
    used = {tuple(line.split()[:2]) for line in tree.splitlines() if line.strip()}
    for p in json.loads(run('metadata', '--format-version', '1'))['packages']:
        if (p['name'], 'v' + p['version']) not in used or p['name'].startswith('unomaps'):
            continue
        folder = os.path.dirname(p['manifest_path'])
        files = sorted(f for f in os.listdir(folder) if re.match(r'(LICEN[CS]E|COPYING|NOTICE|UNLICENSE)', f, re.I))
        yield {'name': p['name'], 'version': p['version'], 'licence': choices(p['license'] or 'Unknown'),
               'url': p['repository'],
               'notices': [keep(open(os.path.join(folder, f), encoding='utf-8', errors='replace').read())
                           for f in files if os.path.isfile(os.path.join(folder, f))]}


def compiled_in():
    for name, licence, url, file in COMPILED_IN:
        yield {'name': name, 'version': 'native', 'licence': licence, 'url': url, 'notices': [file_text(file)]}


libraries = sorted(map(complete, [*android(sys.argv[1]), *rust(), *compiled_in()]), key=lambda l: l['name'].lower())
out = os.path.join(APP, 'androidApp', 'src', 'main', 'assets', 'licenses.json')
with open(out, 'w', encoding='utf-8', newline='\n') as file:
    json.dump({'libraries': libraries, 'texts': texts}, file, ensure_ascii=False, separators=(',', ':'))
bare = [l['name'] for l in libraries if not l['notices']]
print(len(libraries), 'libraries,', len(texts), 'texts,', os.path.getsize(out) // 1024, 'KiB')
print('No licence text:', ', '.join(bare) or 'none')
