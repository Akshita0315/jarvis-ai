import 'dart:convert';

import 'package:flutter/services.dart';
import 'package:json_schema/json_schema.dart';

/// When a tool needs a spoken yes before it runs.
enum Confirm {
  never,
  always,

  /// Depends on what is being tapped, for example a Send or Pay button.
  riskyTarget,
}

/// One entry of `shared/tools.json`.
class ToolSpec {
  ToolSpec._(Map<String, dynamic> json)
    : name = json['name'] as String,
      description = json['description'] as String,
      platforms = {...(json['platforms'] as List).cast<String>()},
      offline = json['offline'] as bool,
      confirm = switch (json['confirm']) {
        'never' => Confirm.never,
        'always' => Confirm.always,
        'risky_target' => Confirm.riskyTarget,
        final other => throw FormatException('Unknown confirm value: $other'),
      },
      _schema = JsonSchema.create(json['input_schema'] as Map<String, dynamic>);

  final String name;
  final String description;
  final Set<String> platforms;
  final bool offline;
  final Confirm confirm;
  final JsonSchema _schema;

  /// Problems with [args]; empty when they are valid.
  List<String> problemsWith(Map<String, Object?> args) => [
    for (final error in _schema.validate(args).errors) error.toString(),
  ];
}

class ToolCatalog {
  ToolCatalog.parse(String source)
    : _tools = {
        for (final json in (jsonDecode(source) as Map)['tools'] as List)
          (json as Map<String, dynamic>)['name'] as String: ToolSpec._(json),
      };

  static Future<ToolCatalog> load([AssetBundle? bundle]) async =>
      ToolCatalog.parse(
        await (bundle ?? rootBundle).loadString(
          'packages/jarvis_shared/tools.json',
        ),
      );

  final Map<String, ToolSpec> _tools;

  Iterable<ToolSpec> get tools => _tools.values;
  ToolSpec? operator [](String name) => _tools[name];
}
