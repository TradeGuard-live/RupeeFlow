#!/usr/bin/env python3
"""Read-only release check for invitation domain associations; never deploys anything."""
import json
from pathlib import Path
import re
import sys

root = Path(__file__).resolve().parents[1]
android = json.loads((root / 'hosting/payment-page/.well-known/assetlinks.json').read_text())
apple = json.loads((root / 'hosting/payment-page/.well-known/apple-app-site-association').read_text())
errors = []
for association in android:
    for fingerprint in association.get('target', {}).get('sha256_cert_fingerprints', []):
        if not re.fullmatch(r'(?:[0-9A-Fa-f]{2}:){31}[0-9A-Fa-f]{2}', fingerprint):
            errors.append('Android association needs a real production signing certificate fingerprint.')
for detail in apple.get('applinks', {}).get('details', []):
    for app_id in detail.get('appIDs', []):
        if not re.fullmatch(r'[A-Z0-9]{10}\.com\.naman\.rupeeflow', app_id):
            errors.append('Apple association needs the real Team ID and bundle identifier.')
for error in errors:
    print(error)
if errors:
    sys.exit(1)
print('Association syntax passed. Device/OS domain verification is still required.')
