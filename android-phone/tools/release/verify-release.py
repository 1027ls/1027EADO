#!/usr/bin/env python3
"""Inspect the actual signed release, without reading any account or signing secrets."""
import argparse
import hashlib
import json
import re
import struct
import subprocess
from pathlib import Path
from zipfile import ZipFile

parser = argparse.ArgumentParser()
parser.add_argument('apk')
parser.add_argument('--aapt2', required=True)
parser.add_argument('--source-assets', required=True)
parser.add_argument('--report', required=True)
args = parser.parse_args()
apk = Path(args.apk)
badging = subprocess.check_output([args.aapt2, 'dump', 'badging', str(apk)], text=True)
assert "package: name='cn.eado1027.phone'" in badging, 'unexpected application'
assert 'application-debuggable' not in badging and 'instrumentation:' not in badging, 'release contains a debug/test entry'

def dex_classes(data):
    read = lambda offset: struct.unpack_from('<I', data, offset)[0]
    strings = []
    for i in range(read(56)):
        offset = read(read(60) + 4 * i)
        while data[offset] & 128:
            offset += 1
        offset += 1
        strings.append(data[offset:data.index(0, offset)].decode('utf-8', 'replace'))
    classes, source_names = [], set()
    for i in range(read(96)):
        offset = read(100) + i * 32
        classes.append(strings[read(read(68) + read(offset) * 4)])
        source = read(offset + 16)
        if source != 0xffffffff:
            source_names.add(strings[source])
    assert not any(name.endswith('.java') for name in source_names), 'Java source names were retained'
    return classes, sorted(source_names)

# Detect repeated prefixes on legacy car-brand labels without embedding names.
legacy_labels = (
    re.compile(rb'([a-z]{3})[_. -]?\1[_. -]?chang[_. -]?an', re.I),
    re.compile(rb'((?:[a-z]\0){3})(?:[_. -]\0)?\1(?:[_. -]\0)?c\0h\0a\0n\0g\0(?:[_. -]\0)?a\0n\0', re.I),
    re.compile(rb'([\xe4-\xe9][\x80-\xbf]{2})\1(?:' + '长安|長安'.encode() + rb')'),
    re.compile(rb'(.[\x4e-\x9f])\1(?:' + b'|'.join(re.escape(s.encode('utf-16le')) for s in ('长安', '長安')) + rb')', re.S),
    re.compile(rb'(\\u[4-9][0-9a-f]{3})\1\\u(?:957f|9577)\\u5b89', re.I),
)

def check_labels(data, name):
    assert not any(pattern.search(data) for pattern in legacy_labels), 'legacy label in ' + name

classes, source_names = [], set()
with ZipFile(apk) as archive:
    names = archive.namelist()
    forbidden = [name for name in names if name.endswith(('.map', '.java', '.pro'))
                 or 'provenance' in name.lower() or name.endswith('-SOURCES.json')]
    assert not forbidden, 'source/protection metadata was packaged: ' + repr(forbidden)
    for name in names:
        data = archive.read(name)
        check_labels(data, name)
        if re.fullmatch(r'classes\d*\.dex', name):
            found, sources = dex_classes(data)
            classes.extend(found); source_names.update(sources)
    required = ['MainActivity', 'DashcamActivity', 'DrivingActivity', 'CarQrScannerActivity',
                'MaintenanceActivity', 'CloudVehicleActivity', 'PhoneTrackService',
                'MaintenanceActivity$ReminderReceiver', 'OwnerToolsActivity', 'OwnerToolsActivity$Reminder', 'VehicleWatch', 'CachedStatusActivity']
    assert all('Lcn/eado1027/phone/' + name + ';' in classes for name in required), 'manifest component missing from DEX'
    assert any(name.startswith('Lp/') for name in classes), 'internal classes were not obfuscated'
    for name in ['vehicle/LICENSE-three.txt', 'vehicle/LICENSE-meshoptimizer.txt',
                 'licenses/MaterialDesignIcons-LICENSE.txt', 'licenses/ZXing-LICENSE.txt', 'licenses/ZXing-NOTICE.txt']:
        assert archive.read('assets/' + name) == (Path(args.source_assets) / name).read_bytes(), 'third-party notice changed'
    assert archive.read('assets/vehicle/sedan.js') == (Path(args.source_assets) / 'vehicle/sedan.js').read_bytes()
    assert not any(name.endswith(('.glb','.hdr')) or '/vehicle/cube/' in name for name in archive.namelist())
    viewer = archive.read('assets/vehicle/viewer.js')
    for api in ['setState', 'setVehicleState', 'setView', 'playEntryLights', 'stopEntryLights',
                'playEntryWheels', 'stopEntryWheels']:
        assert api.encode() in viewer, 'presentation API removed: ' + api
    report = {'apkSHA256': hashlib.sha256(apk.read_bytes()).hexdigest(), 'bytes': apk.stat().st_size,
              'package': next(line for line in badging.splitlines() if line.startswith('package:')),
              'dexClassCount': len(classes), 'sourceFileNames': sorted(source_names),
              'manifestComponentsPreserved': len(required), 'privateClassesObfuscated': True,
              'sourceMetadataShipped': forbidden, 'brandMatches': [], 'licensesUnchanged': True,
              'releasedViewerSHA256': hashlib.sha256(viewer).hexdigest(), 'debuggable': False}
Path(args.report).write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
print('Release audit passed: obfuscated code/resources, preserved components/licenses, no upstream brand/source maps.')
