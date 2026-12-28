"""Offline checks for sample headers without starting an engine."""
from pathlib import Path
import runpy
import unittest


audit = runpy.run_path(str(Path(__file__).resolve().parents[1] / 'audit-engine-samples.py'))
header = audit['audit_header']


class SampleHeaderTest(unittest.TestCase):
    def test_combined_and_separate_flags(self):
        for source in ('"ui nodejs";', '"nodejs ui";', '"ui"; "nodejs";',
                       '"nodejs";\n"ui nodejs";'):
            with self.subTest(source=source):
                self.assertEqual([], header(source, 'main.js', 'node')['issues'])

    def test_comments_and_literals_do_not_change_engine(self):
        source = '// @engine quickjs\n/* "rhino"; */\nvar mode = "nodejs";'
        result = header(source, 'demo.js', 'quickjs')
        self.assertEqual([], result['issues'])
        self.assertEqual('quickjs', result['runtime_engine'])
        self.assertEqual([], result['directives'])

    def test_missing_and_duplicate_directives(self):
        result = header('const x = "rhino";', 'main.js', 'rhino')
        self.assertEqual('engine_directive_missing', result['issues'][0]['kind'])
        result = header('"auto"; "rhino";\n"rhino";', 'main.js', 'rhino')
        self.assertEqual('repeated_directive', result['issues'][0]['kind'])

    def test_header_diagnostics_use_original_line_numbers(self):
        source = '// 示例\n"rhino";\n// 覆盖：—\n// 前置：无（需要悬浮窗权限）'
        result = header(source, 'main.js', 'node')
        self.assertEqual({'unexpected_engine': 2, 'placeholder_header': 3,
                          'conflicting_prerequisite': 4},
                         {item['kind']: item['line'] for item in result['issues']})

    def test_intentional_mixed_examples(self):
        for item in audit['MIXED_RHINO']:
            result = header('"rhino";', item, 'node')
            self.assertEqual('rhino', result['runtime_engine'])
            self.assertEqual([], result['issues'])

    def test_browser_bundle_and_empty_input(self):
        path = 'project/Vue2+Vant(SFC)/web/vue-vant.js'
        self.assertEqual([], header('(()=>{})();', path, 'node')['issues'])
        self.assertEqual('empty_script', header('', path, 'node')['issues'][0]['kind'])


if __name__ == '__main__':
    unittest.main()
