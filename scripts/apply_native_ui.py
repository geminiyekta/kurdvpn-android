#!/usr/bin/env python3
"""Install an original KurdVPN Compose launcher into an upstream v2rayNG checkout.

This is deliberately strict: abort before changing project files when the
upstream Manifest layout changes; never silently create an invalid APK.
"""
from pathlib import Path
import argparse
import re
import shutil

MAIN_ACTIVITY = re.compile(r'<activity\s+android:name="\.ui\.main\.MainActivity".*?</activity>', re.S)
NEW_ACTIVITY = '''        <activity
            android:name=".ui.kurdvpn.KurdVPNHomeActivity"
            android:exported="true"
            android:theme="@style/AppThemeDayNight.NoActionBar">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
'''


def transform_manifest(source: str) -> str:
    if 'android:name=".ui.kurdvpn.KurdVPNHomeActivity"' in source:
        raise ValueError('KurdVPN launcher already installed; patch only once')
    matches = list(MAIN_ACTIVITY.finditer(source))
    if len(matches) != 1:
        raise ValueError('Expected exactly one upstream MainActivity')
    m = matches[0]
    block = m.group()
    target = '<category android:name="android.intent.category.LAUNCHER" />'
    if block.count(target) != 1:
        raise ValueError('Upstream launcher pattern changed; inspect manifest before editing')
    block = block.replace(target, '<category android:name="android.intent.category.DEFAULT" />', 1)
    return source[:m.start()] + NEW_ACTIVITY + block + source[m.end():]


def apply(project: Path, overlay: Path):
    manifest = project / 'app/src/main/AndroidManifest.xml'
    if not manifest.is_file():
        raise FileNotFoundError(manifest)
    ui = overlay / 'com/v2ray/ang/ui/kurdvpn'
    required = ('KurdVPNHomeActivity.kt', 'GitHubCatalog.kt', 'KurdStore.kt', 'ProfilePolicy.kt', 'ManualProbe.kt', 'SubscriptionImporter.kt', 'DualEngineContract.kt')
    if not all((ui / name).is_file() for name in required):
        raise RuntimeError('One or more UI source files are missing')
    original = manifest.read_text('utf8')
    new = transform_manifest(original)
    target = project / 'app/src/main/kotlin/com/v2ray/ang/ui/kurdvpn'
    target.mkdir(parents=True, exist_ok=True)
    for name in required:
        shutil.copy2(ui / name, target / name)
    manifest.write_text(new, 'utf8')
    print('KurdVPN native Compose launcher added:', target)


if __name__ == '__main__':
    ap = argparse.ArgumentParser()
    ap.add_argument('--project', type=Path, required=True)
    ap.add_argument('--overlay', type=Path, default=Path('android-overlay'))
    args = ap.parse_args()
    apply(args.project, args.overlay)
