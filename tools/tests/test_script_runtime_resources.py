"""Resources resolved by scripts and engine code must survive Android resource shrinking."""
import json
import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path


REPO = Path(__file__).resolve().parents[2]
RES = REPO / 'apps/app/src/main/res'
ENGINE = REPO / 'modules/engine/src/main'
TOOLS_KEEP = '{http://schemas.android.com/tools}keep'


def keep_names(filename):
    rules = ET.parse(RES / 'raw' / filename).getroot().attrib[TOOLS_KEEP]
    return {item.strip() for item in rules.split(',')}


class ScriptResourceContracts(unittest.TestCase):
    def test_host_ui_icons(self):
        module = (ENGINE / 'assets/modules/__ui__.js').read_text(encoding='utf-8')
        source = module.split('function buildHostUiR()', 1)[1]
        names_start = re.search(r'\bvar\s+names\s*=\s*', source)
        self.assertIsNotNone(names_start)
        names, _ = json.JSONDecoder().raw_decode(source[names_start.end():])
        required = {'@drawable/' + name for name in names}
        sample = keep_names('com_jdkshen_aijspro_script_icons_keep.xml')
        runtime = keep_names('com_jdkshen_aijspro_runtime_keep.xml')
        self.assertEqual(required - sample, {x for x in runtime if x.startswith('@drawable/')})
        files = {'@drawable/' + path.stem for path in RES.glob('drawable*/*') if path.is_file()}
        self.assertFalse(required - files, 'Missing drawables: ' + str(sorted(required - files)))

    def test_engine_overlays_and_script_compatibility(self):
        names = keep_names('com_jdkshen_aijspro_runtime_keep.xml')
        for name in names:
            with self.subTest(resource=name):
                self.assertRegex(name, r'^@[a-z]+/[a-z0-9_]+$')
        required = {'@layout/floating_console_expand', '@string/text_accessibility_service_description',
                    '@string/text_already_stop_n_scripts', '@mipmap/ic_launcher', '@bool/flutter_main_entry'}
        self.assertTrue(required <= names, required - names)
        self.assertTrue((RES / 'layout/floating_console_expand.xml').is_file())
        self.assertTrue(any(RES.glob('mipmap*/ic_launcher.*')))
        keys = {'@' + node.tag + '/' + node.get('name', '')
                for filename in ['values/strings.xml', 'values-en/strings.xml', 'values/flutter_entry.xml']
                for node in ET.parse(RES / filename).getroot()}
        values = {entry for entry in required if entry.startswith(('@string/', '@bool/'))}
        self.assertTrue(values <= keys, values - keys)


if __name__ == '__main__':
    unittest.main()
