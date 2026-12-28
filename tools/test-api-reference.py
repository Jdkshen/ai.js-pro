import importlib.util
import json
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location('api_docs', Path(__file__).with_name('build-api-reference.py'))
module = importlib.util.module_from_spec(spec); spec.loader.exec_module(module)

class ApiReferenceTest(unittest.TestCase):
    def test_code_is_text_not_executable_html(self):
        result = module.markdown(['```js', '<script>throw Error("x")</script>', '```'])
        self.assertNotIn('<script>', result)
        self.assertIn('&lt;script&gt;', result)

    def test_signatures_with_union_types_remain_one_cell(self):
        self.assertEqual(['`color: string | number`', '颜色'], module.table_cells('| `color: string | number` | 颜色 |'))

    def test_parameter_tables_and_fences_have_stable_markup(self):
        value = module.markdown(['| 参数 | 返回 |', '| --- | --- |', '| `path` | `string` |', '', '```js', 'files.read(path);', '```'])
        self.assertEqual(1, value.count('<table>'))
        self.assertEqual(1, value.count('<pre>'))
        self.assertNotIn('---', value)

    def test_legacy_extraction_excludes_scripts_and_handlers(self):
        parser = module.LegacySections('files.html')
        parser.feed('<h2>files.read(path)<a id="read">#</a></h2><p onclick="run()">读取</p>'
                    '<script>danger()</script><a href="javascript:run()">bad</a><h2>files.write(path)</h2><p>写入文件</p>')
        parser.flush()
        self.assertEqual('read', parser.rows[0][2])
        self.assertNotIn('danger', parser.rows[0][1])
        self.assertNotIn('onclick', parser.rows[0][1])
        self.assertNotIn('javascript:', parser.rows[0][1])

    def test_local_cross_references_keep_the_source_chapter(self):
        parser = module.LegacySections('files.html'); parser.feed('<h2>files.read</h2><p><a href="#write">写</a></p>'); parser.flush()
        self.assertIn('href="files.html#write"', parser.rows[0][1])

    def test_unclosed_examples_fail_generation(self):
        with self.assertRaises(ValueError): module.markdown(['```js', 'missing end'])

    def test_mcp_legacy_examples_preserve_whitespace_entities_and_unicode(self):
        code = 'const x = "中文 😀";\n  if (x < 3 && y > 0) {\n    log(x);\n  }\n'
        import html
        value = module.readable_markdown('<p>说明</p><pre><code>' + html.escape(code) + '</code></pre>')
        self.assertIn('```\n' + code + '```', value)
        self.assertNotIn('&lt;', value)

    def test_mcp_code_containing_fences_is_not_cut_short(self):
        value = module.readable_markdown('<pre>const s = "```";</pre>')
        self.assertTrue(value.startswith('````\n'))
        self.assertTrue(value.endswith('\n````'))

    def test_language_and_structured_examples_preserve_source(self):
        code = 'const s = "中文 😀 <script> &lt;";\n  log(s);'
        value = module.markdown(['### 示例', '```js', *code.split('\n'), '```'])
        self.assertIn('<h3>示例</h3>', value)
        self.assertIn('class="language-js"', value)
        self.assertEqual([{'language': 'javascript', 'code': code}], module.code_examples(value))

    def test_detail_section_headings_inside_code_are_not_parsed_as_navigation(self):
        sections = module.detailed_sections(['### 用途', '读取', '### 示例', '```js', '### not a heading', '```', '### 返回值', '字符串'])
        self.assertEqual(['用途', '示例', '返回值'], [x['title'] for x in sections])
        self.assertIn('### not a heading', sections[1]['content'])

    def test_illustrations_are_local_and_whitelisted(self):
        parser = module.LegacySections('ui.html')
        parser.feed('<h2>布局</h2><img src="images/ex1.png" onerror="no()">'
                    '<img src="images/../ex1.png"><img src="https://example.org/ex1.png">')
        parser.flush()
        html = parser.rows[0][1]
        self.assertEqual(1, html.count('<img '))
        self.assertIn('images/ex1.png', html)
        self.assertNotIn('onerror', html)
        self.assertNotIn('example.org', html)

    def test_handbook_covers_each_engine_without_mixing_modules(self):
        data = json.loads(module.build().split('=', 1)[1].strip().removesuffix(';'))
        records = data['records']
        observed = json.loads((module.ROOT / module.SNAPSHOT).read_text(encoding='utf8'))
        self.assertEqual('Canvas', records[789]['title'])
        for row in records:
            if 'members' not in row:
                continue
            self.assertEqual(list(row['contracts']),row['members'])
            for name, fields in row['contracts'].items():
                self.assertEqual(4,len(fields),name)
                self.assertTrue(all(isinstance(v,str) and v.strip() for v in fields),name)
                self.assertIn(fields[3],('checked','negative','namespace','isolated','read','found','loaded','unavailable','untested','context'))
        self.assertTrue(any('threads.atomic' in row.get('contracts',{}) and
                            'incrementAndGet' in row['contracts']['threads.atomic'][2] for row in records))
        self.assertEqual(len(records), len({r['id'] for r in records}))
        tables = [r for r in records if 'members' in r]
        for row in tables:
            self.assertEqual(len(row['members']) + 1, row['html'].count('<tr>'), row['title'])
            self.assertTrue(all(name.lower() in row['search'] for name in row['aliases']))
        for row in records:
            if row['title'].startswith(('5.2 Node.js', '9.1 Node ')):
                self.assertEqual(['nodejs'], row['engines'])
        inventory = module.inventory(module.ROOT)
        for engine, snapshot in observed['engines'].items():
            entries = [r for r in tables if engine in r['engines']]
            actual = {(r['access'], r['module'], n) for r in entries for n in r['members']}
            self.assertEqual(data['memberCounts'][engine], len(actual))
            expected = {('global', 'global', n) for n in snapshot['globals']}
            expected.update(('require', 'builtin', n) for n in snapshot['builtins'])
            expected.update(('global', 'opencv', 'opencv.' + n) for n in observed['opencv'])
            for group, access in [('modules', 'global'), ('require', 'require')]:
                for mod, names in snapshot[group].items():
                    if access == 'require':
                        expected.add((access, mod, mod))
                    expected.update((access, mod, mod + '.' + n) for n in names)
            for r in inventory:
                if r['engine'] == engine:
                    mod = 'global' if r['access'] == 'global' and r['name'] == r['module'] else r['module']
                    expected.add((r['access'], mod, r['name']))
            self.assertEqual(set(), expected - actual, engine)
            self.assertTrue(any('$opencv.' in r['search'] for r in entries))
            self.assertGreaterEqual(sum(r['category'] == '动手实践' and r['engines'] == [engine]
                                        and bool(r['examples']) for r in records), 8)

if __name__ == '__main__': unittest.main()
