#!/usr/bin/env python3
"""Query OSV for the actual resolved Maven graph. Sends only public package coordinates."""
import json
import pathlib
import sys
import urllib.request

inventory = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else 'app/build/reports/security/maven-dependencies.txt')
coordinates = [line.strip().split(':') for line in inventory.read_text().splitlines() if line.strip()]
if not coordinates or any(len(c) != 3 for c in coordinates):
    raise SystemExit('Missing or malformed resolved dependency inventory')
queries = [{'package': {'ecosystem': 'Maven', 'name': f'{g}:{a}'}, 'version': v} for g, a, v in coordinates]
request = urllib.request.Request('https://api.osv.dev/v1/querybatch',
    data=json.dumps({'queries': queries}).encode(), headers={'Content-Type': 'application/json'})
with urllib.request.urlopen(request, timeout=120) as response:
    result = json.load(response)
results = result.get('results', [])
if len(results) != len(coordinates):
    raise SystemExit('Incomplete OSV response; scan is not valid')
findings = [{'dependency': ':'.join(c), 'advisories': [v['id'] for v in r.get('vulns', [])]}
            for c, r in zip(coordinates, results) if r.get('vulns')]
report = {'scannedCoordinates': len(coordinates), 'source': 'https://api.osv.dev/v1/querybatch', 'findings': findings}
path = inventory.with_name('osv-results.json')
path.write_text(json.dumps(report, indent=2) + '\n')
print(json.dumps(report, indent=2))
raise SystemExit(1 if findings else 0)
