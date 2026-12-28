"""Export the generated AI.js Pro reference as one offline HTML document."""

import argparse
import base64
import hashlib
import json
from html import escape
from html.parser import HTMLParser
from pathlib import Path
import re


DOCS = Path(__file__).resolve().parents[1] / 'apps/app/src/main/assets/docs'
DATA_PREFIX = 'window.AIJS_API_REFERENCE='
MIME = {'.png': 'image/png', '.jpg': 'image/jpeg', '.svg': 'image/svg+xml'}


def asset(name):
    path = (DOCS / name).resolve()
    path.relative_to(DOCS.resolve())
    return path


def image_uri(name):
    path = asset(name)
    path.relative_to((DOCS / 'images').resolve())
    if path.suffix.lower() not in MIME:
        raise ValueError(f'Unsupported documentation image: {name}')
    return 'data:' + MIME[path.suffix.lower()] + ';base64,' + base64.b64encode(path.read_bytes()).decode('ascii')


class OfflineFragment(HTMLParser):
    """Keep sample text and markup intact, dropping links to unavailable chapters."""

    def __init__(self):
        super().__init__(convert_charrefs=False)
        self.parts = []

    def handle_starttag(self, tag, attrs):
        if tag == 'img':
            attributes = dict(attrs)
            attributes['src'] = image_uri(attributes['src'])
            attributes.pop('srcset', None)
            self.parts.append('<img' + ''.join(
                ' ' + key + ('="' + escape(value, quote=True) + '"' if value is not None else '')
                for key, value in attributes.items()) + '>')
        elif tag != 'a':
            self.parts.append(self.get_starttag_text())

    handle_startendtag = handle_starttag

    def handle_endtag(self, tag):
        if tag != 'a':
            self.parts.append('</' + tag + '>')

    def handle_data(self, text):
        self.parts.append(text)

    def handle_entityref(self, name):
        self.parts.append('&' + name + ';')

    def handle_charref(self, name):
        self.parts.append('&#' + name + ';')

    def handle_decl(self, decl):
        self.parts.append('<!' + decl + '>')


def offline_fragment(source):
    if not re.search(r'<(?:a|img)\b', source, re.I):
        return source
    parser = OfflineFragment()
    parser.feed(source)
    parser.close()
    return ''.join(parser.parts)


def bundle_data(source):
    if not source.startswith(DATA_PREFIX):
        raise ValueError('Unexpected data file. Run tools/build-api-reference.py first.')
    data = json.loads(source[len(DATA_PREFIX):].strip().removesuffix(';'))
    for row in data['records']:
        row['link'] = None
        row['html'] = offline_fragment(row['html'])
    # Escape every opening delimiter in JSON strings, including in example code
    # and search text. The JS parser restores the original characters at runtime.
    payload = json.dumps(data, ensure_ascii=False, separators=(',', ':')).replace('<', r'\u003c')
    return DATA_PREFIX + payload + ';'


def csp_hash(source):
    digest = hashlib.sha256(source.encode('utf-8')).digest()
    return "'sha256-" + base64.b64encode(digest).decode('ascii') + "'"


def export():
    page = asset('api-reference.html').read_text(encoding='utf-8-sig')
    page = re.sub(r'<div class="links">.*?</div>', '', page, flags=re.S)
    page = re.sub(r'<noscript>.*?</noscript>', '<noscript>请在支持 JavaScript 的浏览器中打开此离线文档。</noscript>',
                  page, flags=re.S)
    page = offline_fragment(page)
    scripts, styles, deferred = [], [], []

    def inline_style(match):
        css = asset(match[1]).read_text(encoding='utf-8-sig')
        if re.search(r'</style\b|@import\b|url\s*\(', css, re.I):
            raise ValueError(f'Unsupported inline CSS in {match[1]}')
        styles.append(csp_hash(css))
        return '<style>' + css + '</style>'

    def inline_script(match):
        name = match[2]
        source = asset(name).read_text(encoding='utf-8-sig')
        if name == 'api-reference-data.js':
            source = bundle_data(source)
        if name == 'vendor/prism/prism-core.min.js':
            license_text = asset('vendor/prism/LICENSE').read_text(encoding='utf-8-sig')
            source = '/* PrismJS\n' + license_text + '*/\n' + source
        if re.search(r'</script\b', source, re.I):
            raise ValueError(f'Unsafe inline script terminator in {name}')
        scripts.append(csp_hash(source))
        block = '<script>' + source + '</script>'
        # Browsers ignore defer on inline scripts. The theme must run in the
        # head, but the reference viewer depends on the complete body.
        if match[1]:
            deferred.append(block)
            return ''
        return block

    page = re.sub(r'<link rel="stylesheet" href="([^"]+)">', inline_style, page)
    page = re.sub(r'<script (defer )?src="([^"]+)"></script>', inline_script, page)
    if not styles or not scripts or not deferred or '</body>' not in page or re.search(r'<(?:script|link)\s', page, re.I):
        raise ValueError('Unexpected script or stylesheet markup in api-reference.html')
    page = page.replace('</body>', '\n'.join(deferred) + '\n</body>', 1)
    policy = ("default-src 'none'; script-src " + ' '.join(scripts) + '; style-src ' + ' '.join(styles)
              + "; img-src data:; connect-src 'none'; base-uri 'none'; form-action 'none'")
    page, count = re.subn(r'(<meta http-equiv="Content-Security-Policy" content=")[^"]+', r'\g<1>' + policy, page)
    if count != 1:
        raise ValueError('The manual needs one Content-Security-Policy')
    return page.encode('utf-8')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', required=True, type=Path, help='Output .html file outside the app assets')
    output = parser.parse_args().output.resolve()
    if output.suffix.lower() != '.html' or DOCS.resolve() in output.parents:
        parser.error('Choose an .html file outside the documentation asset directory')
    content = export()
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_bytes(content)
    print(f'{output} ({len(content)} bytes)')


if __name__ == '__main__':
    main()
