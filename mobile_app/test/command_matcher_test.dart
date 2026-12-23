import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:jarvis_mobile/router/command_matcher.dart';
import 'package:jarvis_mobile/tools/tool_catalog.dart';

void main() {
  String shared(String name) => File('../shared/$name').readAsStringSync();

  final catalog = ToolCatalog.parse(shared('tools.json'));
  final cases = jsonDecode(shared('grammar_cases.json')) as Map;
  final now = DateTime.parse(cases['now'] as String);

  test('questions are asked for what a phrase leaves out', () {
    final matcher = CommandMatcher(shared('grammar.json'), catalog: catalog);
    for (final [text as String, tool, args, asks as List]
        in (cases['android_asks'] as List).cast<List<dynamic>>()) {
      final call = matcher.match(text, now: now);
      expect([call?.tool, call?.args], [tool, args], reason: text);
      expect(call!.asks.keys, asks, reason: text);
      final properties = catalog[call.tool]!.inputSchema['properties'] as Map;
      expect(properties.keys, containsAll(asks), reason: text);
    }
  });

  // Running the Windows cases too proves both matchers agree.
  for (final platform in ['android', 'windows']) {
    final matcher = CommandMatcher(
      shared('grammar.json'),
      catalog: catalog,
      platform: platform,
    );

    group(platform, () {
      for (final [text as String, tool as String?, ...rest]
          in (cases[platform] as List).cast<List<dynamic>>()) {
        test('"$text"', () {
          final call = matcher.match(text, now: now);
          expect(call?.tool, tool);
          if (call == null) return;
          expect(call.asks, isEmpty);
          expect(call.args, rest.single);
          expect(catalog[call.tool]!.problemsWith(call.args), isEmpty);
        });
      }
    });
  }
}
