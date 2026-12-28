import 'dart:convert';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import '../lib/bridge.dart';
import '../lib/main.dart';

void main() {
  testWidgets('文件与 ZIP 各用原请求翻页，不依赖已打开的 APK', (tester) async {
    final messenger = tester.binding.defaultBinaryMessenger;
    final pages = <Map>[];
    messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, (message) async {
      final args = jsonDecode(message!)['args'] as Map;
      final name = args['name'];
      final query = args['arguments'] as Map;
      var data = <String, dynamic>{};
      if (name == 'apk_list_available_apks') {
        data['items'] = [];
      } else if (name != 'toolkit_status') {
        pages.add(args);
        if (query['cursor'] == '') data['nextCursor'] = 'page-$name';
      }
      return jsonEncode({'ok': true, 'data': {'ok': true, 'data': data}});
    });
    addTearDown(() => messenger.setMockDecodedMessageHandler<String>(LocalBridge.channel, null));
    await tester.binding.setSurfaceSize(const Size(360, 1400));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.pumpWidget(MaterialApp(theme: ThemeData.dark(), home: const ToolkitPage()));
    await tester.pumpAndSettle();
    Future<void> tap(String label) async {
      await tester.ensureVisible(find.text(label));
      await tester.pumpAndSettle();
      await tester.tap(find.text(label));
      await tester.pumpAndSettle();
    }
    await tap('浏览文件');
    await tap('下一页');
    expect(find.text('下一页'), findsNothing);
    await tester.enterText(find.byType(TextField), 'first.zip');
    await tester.pump();
    await tap('查看 ZIP');
    await tester.enterText(find.byType(TextField), 'second.zip');
    await tester.pump();
    await tap('下一页');
    expect(find.text('下一页'), findsNothing);
    expect(pages.map((e) => e['name']), ['file_list', 'file_list', 'zip_list', 'zip_list']);
    expect(pages[1]['arguments']['cursor'], 'page-file_list');
    expect(pages[3]['arguments']['cursor'], 'page-zip_list');
    expect(pages[3]['arguments']['path'], 'first.zip');
  });
}
