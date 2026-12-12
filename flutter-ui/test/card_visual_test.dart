import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

/// task-156（V1–V4）源码钉。
void main() {
  test('资源卡使用主题元信息，状态行保持短文案', () {
    final src = File('lib/catalog_page.dart').readAsStringSync();

    // 引擎、分类和大小组合显示，去掉每行重复的作者标记。
    expect(src.contains('if (engine.isNotEmpty) engine,'), isTrue);
    expect(src.contains("creator != '本地资源'"), isTrue);
    expect(src.contains('color: colors.onSurfaceVariant'), isTrue);
    expect(src.contains('String resourceEngineLabel(Map item)'), isTrue);
    expect(src.contains('Text(summary(item),\n                            maxLines: 2,'), isFalse);
    expect(src.contains("metadata.join(' · '),"), isTrue);
    // V4 短文案含版本号
    expect(src.contains("nativeDetail.length <= 16"), isTrue);
    expect(src.contains("return '已装 v' + versionOf(item)"), isTrue);

    // task-157：category 层级路径只显示最后一段
    expect(src.contains('String categoryTail(String value)'), isTrue);
    expect(src.contains("final category = categoryTail(text(item, 'category'));"), isTrue);
  });
}
