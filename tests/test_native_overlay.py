import sys
import tempfile
import unittest
from pathlib import Path
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'scripts'))
from apply_native_ui import transform_manifest, apply

EXAMPLE = '''<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application>
<activity android:name=".ui.main.MainActivity" android:exported="true">
<intent-filter><action android:name="android.intent.action.MAIN" />
<category android:name="android.intent.category.LAUNCHER" />
<category android:name="android.intent.category.LEANBACK_LAUNCHER" /></intent-filter>
</activity></application></manifest>'''

class OverlayTest(unittest.TestCase):
    def test_launcher_replaced_once(self):
        new = transform_manifest(EXAMPLE)
        self.assertIn('KurdVPNHomeActivity', new)
        self.assertEqual(new.count('android.intent.category.LAUNCHER'), 1)
        self.assertIn('android.intent.category.LEANBACK_LAUNCHER', new)
    def test_refuses_double_injection(self):
        with self.assertRaises(ValueError):
            transform_manifest(transform_manifest(EXAMPLE))
    def test_installs_sources(self):
        with tempfile.TemporaryDirectory() as d:
            proj = Path(d)
            manifest = proj/'app/src/main/AndroidManifest.xml'
            manifest.parent.mkdir(parents=True)
            manifest.write_text(EXAMPLE)
            overlay = Path(__file__).resolve().parents[1]/'android-overlay'
            apply(proj, overlay)
            self.assertTrue((proj/'app/src/main/kotlin/com/v2ray/ang/ui/kurdvpn/KurdVPNHomeActivity.kt').exists())
            self.assertIn('KurdVPNHomeActivity', manifest.read_text())

if __name__ == '__main__': unittest.main()
