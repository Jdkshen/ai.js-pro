import copy
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import check_release as check


class ReleaseChecks(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.base = Path(tmp.name)
        self.key = 'apk-template'
        self.path = self.base / 'apk-template-component-1.0.zip'
        self.data = b'fixture'
        self.pin = dict(id=self.key, version='1.0', versionCode=10, minAppVersion=1809,
                        abi='arm64-v8a', resource='assets/template.apk', resourceBytes=len(self.data),
                        resourceSha256=hashlib.sha256(self.data).hexdigest(),
                        url=check.RELEASE + self.path.name)
        self.pins = {self.key: self.pin}
        self.build()

    def build(self, **override):
        meta = dict(self.pin, files={self.pin['resource']: self.pin['resourceSha256']})
        meta.update(override)
        with zipfile.ZipFile(self.path, 'w') as z:
            z.writestr('component.json', json.dumps(meta))
            z.writestr(self.pin['resource'], self.data)
        self.pin.update(sha256=hashlib.sha256(self.path.read_bytes()).hexdigest(),
                        sizeBytes=self.path.stat().st_size)
        self.catalog = dict(components=[dict(self.pin, url='./' + self.path.name)])
        self.save()

    def save(self):
        (self.base / 'components.json').write_text(json.dumps(self.catalog), encoding='utf-8')

    def test_floor_and_explicit_code(self):
        self.assertEqual(check.default_code({'appVersionCode': 465}, self.pins), 1809)
        self.assertEqual(check.default_code({'appVersionCode': 1820}, self.pins), 1820)
        check.verify_source(self.pins, 1809, self.base)
        with self.assertRaisesRegex(ValueError, 'below minimum'):
            check.verify_source(self.pins, 465, self.base)

    def test_catalog_and_zip(self):
        self.catalog['components'][0]['versionCode'] += 1
        self.save()
        with self.assertRaisesRegex(ValueError, 'catalog versionCode'):
            check.verify_source(self.pins, 1810, self.base)
        self.build(minAppVersion=1811)
        with self.assertRaisesRegex(ValueError, 'ZIP minAppVersion'):
            check.verify_source(self.pins, 1810, self.base)
        self.build()
        self.path.write_bytes(b'corrupt')
        with self.assertRaisesRegex(ValueError, 'SHA-256'):
            check.verify_source(self.pins, 1810, self.base)

    @patch.object(check, 'fetch')
    def test_public_branch_and_pinned_asset(self, fetch):
        self.catalog['components'][0]['url'] = self.pin['url']
        fetch.side_effect = [json.dumps(self.catalog).encode(), self.path.read_bytes()]
        check.verify_source(self.pins, 1810, 'github')
        self.assertEqual([call.args[0] for call in fetch.call_args_list],
                         [check.CATALOG, self.pin['url']])

    @patch.object(check.subprocess, 'check_output')
    def test_final_apk_and_pin(self, aapt):
        apk = self.base / 'test.apk'
        with zipfile.ZipFile(apk, 'w') as z:
            z.writestr('assets/on-demand/apk-template.json', json.dumps(self.pin))
        aapt.return_value = b"package: name='test' versionCode='1810'"
        check.verify_apk(apk, self.pins, 1810, 'aapt', public=True)
        aapt.return_value += b"\nuses-permission: name='android.permission.WRITE_SECURE_SETTINGS'\n"
        check.verify_apk(apk, self.pins, 1810, 'aapt')
        with self.assertRaisesRegex(ValueError, 'WRITE_SECURE_SETTINGS'):
            check.verify_apk(apk, self.pins, 1810, 'aapt', public=True)
        stale = copy.deepcopy(self.pins)
        stale[self.key]['version'] = '1.1'
        with self.assertRaisesRegex(ValueError, 'stale'):
            check.verify_apk(apk, stale, 1810, 'aapt')
        with self.assertRaisesRegex(ValueError, 'versionCode'):
            check.verify_apk(apk, self.pins, 1811, 'aapt')


if __name__ == '__main__':
    unittest.main()
