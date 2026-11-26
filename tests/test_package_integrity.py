import re, unittest
from pathlib import Path
import yaml
ROOT=Path(__file__).resolve().parents[1]
class PackageTest(unittest.TestCase):
 def test_yaml_valid_job(self):
  content=(ROOT/'.github/workflows/android-build.yml').read_text()
  y=yaml.safe_load(content)
  self.assertIn('jobs', y)
  self.assertIn('build_apk', y['jobs'])
  self.assertIn('workflow_dispatch', y['on'])
  self.assertIn('apply_native_ui.py', content)
 def test_native_paths(self):
  p=ROOT/'android-overlay/com/v2ray/ang/ui/kurdvpn'
  for f in ('KurdVPNHomeActivity.kt','GitHubCatalog.kt','KurdStore.kt','ProfilePolicy.kt','ManualProbe.kt','SubscriptionImporter.kt','DualEngineContract.kt'):
   self.assertTrue((p/f).exists(),f)
 def test_explicit_mode_safety(self):
  txt=(ROOT/'android-overlay/com/v2ray/ang/ui/kurdvpn/KurdVPNHomeActivity.kt').read_text()
  self.assertIn('موتور اتصال هنوز ادغام نشده', txt)
  self.assertIn('performFetch',txt)
  self.assertIn('saveConfigs()',txt)
 def test_no_insecure_tls_override(self):
  txt=(ROOT/'android-overlay/com/v2ray/ang/ui/kurdvpn/GitHubCatalog.kt').read_text()
  self.assertIn('parsed.protocol == "https"',txt)
  self.assertNotIn('HostnameVerifier',txt)
  self.assertNotIn('trustAll',txt)
if __name__=='__main__':unittest.main()
