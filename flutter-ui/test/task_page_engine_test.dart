import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

import '../lib/main.dart';

RuntimeTask _task(String engine) => RuntimeTask({
  'token': 'script:1',
  'kind': 'script',
  'name': 'probe.js',
  'path': '/sdcard/脚本/probe.js',
  'engine': engine,
});

void main() {
  test('runtime receipt engine names map to task badges', () {
    expect(_task('Node').engine, 'Node');
    expect(_task('QuickJS').engine, 'QuickJS');
    expect(_task('Rhino').engine, 'Rhino');
    expect(_task('quickjs').engine, 'QuickJS');
    expect(_task('node').engine, 'Node');
    expect(_task('nodejs').engine, 'Node');
    expect(_task('Node.js').engine, 'Node');
    expect(_task('Node').matches('node.js'), isTrue);
    expect(_task('node24').engine, 'Node');
    expect(_task('rhino').engine, 'Rhino');
    expect(_task('com.stardust.autojs.script.JavaScriptSource.Node24').engine, 'Node');
    expect(_task('com.stardust.autojs.script.JavaScriptSource.QuickJS').engine, 'QuickJS');
    expect(_task('com.stardust.autojs.script.JavaScriptSource.Engine').engine, 'Rhino');
    expect(_task('  QuickJS  ').engine, 'QuickJS');
    expect(_task('').engine, '待确认');
    expect(_task('unknown-engine').engine, '待确认');
    // Strict mapping: only canonical ENGINE_* values and known aliases are badges. Any
    // other name ending in .engine (recording AutoFileSource.Engine, vendor names) or
    // merely containing a known engine word must stay pending.
    expect(_task('mystery.engine').engine, '待确认');
    expect(_task('com.stardust.autojs.script.AutoFileSource.Engine').engine, '待确认');
    expect(_task('vendor.node.engine').engine, '待确认');
    expect(_task('node-engineer').engine, '待确认');
    expect(_task('quickjs-notes').engine, '待确认');
    expect(_task('rhino-vendor').engine, '待确认');
    expect(_task('Node').matches('node'), isTrue);
    expect(_task('QuickJS').matches('quickjs'), isTrue);
    expect(_task('待确认').matches('node'), isFalse);
  });

  testWidgets('unknown engine badge stays pending instead of defaulting to Node',
      (tester) async {
    await tester.pumpWidget(MaterialApp(
        home: Row(children: [
          TaskEngineBadge(engine: 'Node'),
          TaskEngineBadge(engine: 'QuickJS'),
          TaskEngineBadge(engine: 'Rhino'),
          TaskEngineBadge(engine: '待确认'),
        ])));
    expect(find.text('N'), findsOneWidget);
    expect(find.text('Q'), findsOneWidget);
    expect(find.text('R'), findsOneWidget);
    expect(find.text('?'), findsOneWidget);
  });
}
