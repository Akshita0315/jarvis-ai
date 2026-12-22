import 'package:flutter/services.dart';

import 'tool_catalog.dart';

typedef ToolHandler = Future<Map<String, Object?>> Function(
  Map<String, Object?> args,
);

sealed class ToolResult {
  const ToolResult();
}

class ToolSuccess extends ToolResult {
  const ToolSuccess(this.data);
  final Map<String, Object?> data;
}

/// The tool did not run. Ask the user, then call again with `confirmed: true`.
class ToolNeedsConfirmation extends ToolResult {
  const ToolNeedsConfirmation();
}

class ToolFailure extends ToolResult {
  const ToolFailure(this.code, this.message);
  final String code;
  final String message;
}

/// The only way tools run, whether the fast path, Claude or a button asked.
///
/// Arguments are checked and confirmation is enforced here, on the phone, so
/// neither can be skipped by whatever chose the tool.
class ToolExecutor {
  ToolExecutor(this.catalog, this._handlers) {
    for (final name in _handlers.keys) {
      if (!(catalog[name]?.platforms.contains('android') ?? false)) {
        throw ArgumentError('$name is not an Android tool in the catalog');
      }
    }
  }

  final ToolCatalog catalog;
  final Map<String, ToolHandler> _handlers;

  /// Tools this version of the app can run.
  Iterable<ToolSpec> get available =>
      catalog.tools.where((tool) => _handlers.containsKey(tool.name));

  Future<ToolResult> run(
    String name,
    Map<String, Object?> args, {
    bool confirmed = false,
  }) async {
    final spec = catalog[name];
    final handler = _handlers[name];
    if (spec == null || handler == null) {
      return ToolFailure('unknown_tool', 'I cannot do "$name" yet.');
    }
    final problems = spec.problemsWith(args);
    if (problems.isNotEmpty) {
      return ToolFailure('invalid_arguments', problems.join('; '));
    }
    // riskyTarget counts as always until screen control can judge the target.
    if (spec.confirm != Confirm.never && !confirmed) {
      return const ToolNeedsConfirmation();
    }
    try {
      return ToolSuccess(await handler(args));
    } on PlatformException catch (error) {
      return ToolFailure(error.code, error.message ?? 'That did not work.');
    }
  }
}
