"""Inventory every bundled sample without executing it.

The device compiler probe consumes sources.json. A reference scan is evidence
for review, not a JavaScript parser or proof that a sample can run.
"""
import argparse
import hashlib
import json
import re
from collections import Counter
from pathlib import Path


def resolve_relative(source, request):
    base = source.parent / request
    for candidate in (base, Path(str(base) + '.js'), base / 'index.js'):
        if candidate.is_file():
            return candidate
    package = base / 'package.json'
    if package.is_file():
        try:
            main = json.loads(package.read_text(encoding='utf-8-sig')).get('main', 'index.js')
            target = base / main
            if target.is_file():
                return target
        except (ValueError, OSError):
            pass
    return None


def project_entry(directory, config):
    """Report the same source-entry fallback the IDE uses before an APK build."""
    main = config.get('main')
    if main is None:
        main = 'main.js'
    if not isinstance(main, str) or not main.strip():
        raise ValueError('project.json 的 main 必须是非空字符串')
    directory = directory.resolve()
    configured = (directory / main).resolve()
    if configured.is_file():
        return configured, 'configured'
    scripts = config.get('scripts')
    build_hook = scripts.get('build-apk-pre-prepare') if isinstance(scripts, dict) else None
    info = config.get('buildInfo')
    release = isinstance(info, dict) and any(info.get(key) is True for key in ('isRelease', 'is_release', 'release'))
    if (not release and isinstance(build_hook, str) and build_hook.strip()
            and configured.is_relative_to(directory) and configured.parent != directory
            and configured.name.endswith('.node.js') and (directory / 'package.json').is_file()):
        source = (directory / configured.name).resolve()
        if source.parent == directory and source.is_file():
            return source, 'frontend-source'
    return None, None


ENGINES = {'rhino': 'rhino', 'quickjs': 'quickjs', 'nodejs': 'node'}
# The category follows the project. A cross-engine example can have a Rhino entry.
MIXED_RHINO = {
    'Node 引擎/Node.js/脚本引擎与通信/Node.js启动Rhino引擎与通信/悬浮窗.js',
    'Node 引擎/Node.js/脚本引擎与通信/Rhino中启动Node.js代码与通信/main.js',
}
HEADER_TOKEN = re.compile(
    r'(?P<space>\s+)|(?P<comment>//[^\r\n]*|/\*[\s\S]*?\*/)|'
    r"""(?P<quote>["'])(?P<directive>[\w -]+)(?P=quote)[ \t]*;"""
)


def audit_header(data, relative, category):
    """Read the prologue only. Do not scan UI strings or rewrite original scripts."""
    bundle = relative.endswith('/Vue2+Vant(SFC)/web/vue-vant.js')
    expected = None if bundle else 'rhino' if relative in MIXED_RHINO else category
    result = dict(directives=[], engine_comment=[], expected_engine=expected,
                  header_kind='browser-bundle' if bundle else 'script', issues=[])

    def issue(kind, value, line=1):
        result['issues'].append(dict(kind=kind, value=value, line=line, confidence='confirmed'))

    if not data.strip():
        issue('empty_script', relative)
    if bundle:
        result['runtime_engine'] = category
        return result

    cursor = 0
    declarations = []
    while token := HEADER_TOKEN.match(data, cursor):
        cursor = token.end()
        if token['space']:
            continue
        line = data.count('\n', 0, token.start()) + 1
        if token['comment']:
            text = token['comment']
            annotation = re.match(r'//\s*@engine\s+(\w+)', text)
            if annotation:
                result['engine_comment'].append(annotation[1])
                declarations.append((annotation[1], line))
            field = re.match(r'//\s*(用途|前置|覆盖)\s*[：:]\s*(.*)', text)
            if field:
                value = field[2].strip()
                if value in ('', '—', '-', '待补', '待填', 'TODO'):
                    issue('placeholder_header', field[1], line)
                if field[1] == '前置' and re.search(r'^无[（；].*需要.*权限', value):
                    issue('conflicting_prerequisite', value, line)
            continue
        flags = token['directive'].split()
        if not set(flags).intersection({'ui', 'auto', *ENGINES}):
            continue
        directive = ' '.join(flags)
        if directive in result['directives']:
            issue('repeated_directive', directive, line)
        result['directives'].append(directive)
        declarations.extend((name, line) for name in flags if name in ENGINES)

    if not declarations:
        issue('engine_directive_missing', expected)
    for name, line in declarations:
        if ENGINES.get(name) != expected:
            issue('unexpected_engine', name, line)
    result['runtime_engine'] = ENGINES.get(declarations[0][0], category) if declarations else category
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', default='output/three-engine-audit-20261019')
    parser.add_argument('--check-headers', action='store_true', help='fail on a sample prologue issue')
    args = parser.parse_args()
    root = Path(__file__).resolve().parent.parent
    samples = root / 'apps/app/src/main/assets/sample'
    output = (root / args.output).resolve()
    output.mkdir(parents=True, exist_ok=True)
    rows, sources = [], []
    for path in sorted(samples.rglob('*')):
        if not path.is_file():
            continue
        relative = path.relative_to(samples).as_posix()
        engine = {'Rhino 引擎': 'rhino', 'QuickJS 引擎': 'quickjs', 'Node 引擎': 'node'}[path.relative_to(samples).parts[0]]
        kind = 'script' if path.suffix.lower() in ('.js', '.mjs', '.cjs') else 'project' if path.name == 'project.json' else 'resource'
        row = dict(path=relative, engine=engine, kind=kind, bytes=path.stat().st_size)
        if kind in ('script', 'project'):
            data = path.read_text(encoding='utf-8-sig')
            row['sha256'] = hashlib.sha256(path.read_bytes()).hexdigest()
            row['issues'] = []
            if kind == 'script':
                row.update(audit_header(data, relative, engine))
                runtime_engine = row['runtime_engine']
                frontend = '/React/src/' in relative or '/Vue3+CLI/src/' in relative
                row['source_kind'] = 'frontend-build-source' if frontend else 'engine-script'
                row['requires_xml_preprocessor'] = bool(re.search(
                    r'\b(?:ui\s*\.\s*(?:layout|inflate)|floaty\s*\.\s*(?:window|rawWindow))\s*\(\s*<',
                    data))
                # Literal discovery deliberately keeps commented references for human review.
                row['literal_requires'] = sorted(set(re.findall(r'\brequire\s*\(\s*["\']([^"\']+)["\']\s*\)', data)))
                row['relative_requires'] = []
                for request in row['literal_requires']:
                    if not request.startswith('.'):
                        continue
                    resolved = resolve_relative(path, request)
                    row['relative_requires'].append(dict(request=request, resolved=str(resolved.relative_to(root).as_posix()) if resolved else None))
                    if not resolved:
                        row['issues'].append(dict(kind='relative_require_unresolved', value=request, confidence='review_required'))
                row['member_calls'] = sorted(set('.'.join(pair) for pair in re.findall(r'(?<![\w$.])([$\w]+)\.([$\w]+)\s*\(', data)))
                sources.append(dict(path=relative, engine=runtime_engine, category_engine=engine, source_kind=row['source_kind'], source=data, sha256=row['sha256']))
            else:
                try:
                    config = json.loads(data)
                    if not isinstance(config, dict):
                        raise ValueError('project.json 必须是 JSON 对象')
                    row['main'] = config.get('main')
                    row['type'] = config.get('type')
                    entry, entry_kind = project_entry(path.parent, config)
                    if entry is None:
                        row['issues'].append(dict(kind='project_main_missing', value=config.get('main') or 'main.js',
                                                  confidence='confirmed'))
                    else:
                        row['ide_entry'] = entry.relative_to(samples.resolve()).as_posix()
                        row['ide_entry_kind'] = entry_kind
                except ValueError as error:
                    row['issues'].append(dict(kind='invalid_json', value=str(error), confidence='confirmed'))
        rows.append(row)
    scripts = [row for row in rows if row['kind'] == 'script']
    header_issues = [(row['path'], issue) for row in scripts for issue in row['issues']
                     if issue.get('line') is not None]
    summary = {engine: dict(Counter(row['kind'] for row in rows if row['engine'] == engine)) for engine in ('rhino', 'quickjs', 'node')}
    report = dict(scope='all bundled sample files', summary=summary, files=rows,
                  header_check=dict(checked=len(scripts), issues=len(header_issues),
                                    kinds=dict(Counter(row['header_kind'] for row in scripts))))
    (output / 'inventory.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
    (output / 'sources.json').write_text(json.dumps(sources, ensure_ascii=False), encoding='utf-8')
    print(json.dumps(summary, ensure_ascii=False))
    print('Header check:', report['header_check'])
    if args.check_headers and header_issues:
        for path, issue in header_issues:
            print(f"{path}:{issue['line']}: {issue['kind']} {issue['value']}")
        raise SystemExit(1)
    print('Script/project issues:', sum(len(row.get('issues', [])) for row in rows))


if __name__ == '__main__':
    main()
