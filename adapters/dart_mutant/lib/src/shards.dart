import 'dart:convert';
import 'dart:io';

import 'tree_hash.dart';

class ShardSyncException implements Exception {
  ShardSyncException(this.message);

  final String message;

  @override
  String toString() => 'ShardSyncException: $message';
}

/// Brings a shard worktree to exactly the real tree's source before a run.
///
/// Sync is a reset, not an overlay: the shard is forced to the real HEAD and
/// cleaned of everything untracked except `.dart_tool`/`build` (so a mutant
/// stranded by a killed run cannot survive), then every dirty or untracked
/// file under [sourceDirs] is copied over and every deletion repeated. A
/// package whose `pubspec.yaml`/`pubspec.lock` changed, or that was never
/// resolved in the shard, gets [pubGet]. Finally the `lib/`+`test/` hash of
/// every [packageDirs] entry must equal the real tree's, or the run is
/// refused.
class ShardSync {
  ShardSync({
    required this.realRoot,
    required this.sourceDirs,
    required this.packageDirs,
    required this.pubGet,
    this.hash = treeHash,
  });

  /// The real repository's top-level directory.
  final String realRoot;

  /// Repo-relative directories whose uncommitted changes are mirrored.
  final List<String> sourceDirs;

  /// Repo-relative package roots: resolved with [pubGet] and hashed, the
  /// app first.
  final List<String> packageDirs;

  final Future<void> Function(String packageDir) pubGet;
  final String Function(List<String> roots) hash;

  static const _pubFiles = ['pubspec.yaml', 'pubspec.lock'];

  Future<void> sync(String shardRoot) async {
    final before = {for (final p in packageDirs) p: _pubState(shardRoot, p)};

    final head = _git(realRoot, ['rev-parse', 'HEAD']).trim();
    _git(shardRoot, ['checkout', '-q', '-f', '--detach', head]);
    _git(shardRoot, ['clean', '-q', '-fdx', '-e', '.dart_tool', '-e', 'build']);

    for (final (path, deleted) in _changes()) {
      final target = File('$shardRoot/$path');
      if (deleted) {
        if (target.existsSync()) target.deleteSync();
      } else {
        target.parent.createSync(recursive: true);
        File('$realRoot/$path').copySync(target.path);
      }
    }

    for (final p in packageDirs) {
      final resolved = File(
        '$shardRoot/$p/.dart_tool/package_config.json',
      ).existsSync();
      if (!resolved || _pubState(shardRoot, p) != before[p]) {
        await pubGet('$shardRoot/$p');
      }
    }

    final realHash = hash([for (final p in packageDirs) '$realRoot/$p']);
    final shardHash = hash([for (final p in packageDirs) '$shardRoot/$p']);
    if (realHash != shardHash) {
      throw ShardSyncException(
        'shard $shardRoot does not match the real tree after sync '
        '(lib/test hash $shardHash, real $realHash); refusing to run',
      );
    }
  }

  /// Dirty and untracked paths under [sourceDirs], repo-relative, with
  /// whether the real tree deleted them.
  List<(String, bool)> _changes() {
    final out = _git(realRoot, [
      'status',
      '--porcelain',
      '-z',
      '--untracked-files=all',
      '--no-renames',
      '--',
      ...sourceDirs,
    ]);
    return [
      for (final entry in out.split('\x00'))
        if (entry.length > 3)
          (entry.substring(3), entry[0] == 'D' || entry[1] == 'D'),
    ];
  }

  String _pubState(String root, String package) => [
    for (final f in _pubFiles)
      File('$root/$package/$f').existsSync()
          ? File('$root/$package/$f').readAsStringSync()
          : '',
  ].join('\x00');

  String _git(String dir, List<String> args) {
    // git writes paths as UTF-8; the default decoder is the system code page.
    final r = Process.runSync(
      'git',
      args,
      workingDirectory: dir,
      stdoutEncoding: null,
    );
    if (r.exitCode != 0) {
      throw ShardSyncException('git ${args.join(' ')} in $dir: ${r.stderr}');
    }
    return utf8.decode(r.stdout as List<int>);
  }
}

/// Returns [count] shard worktrees of [realRoot] under [root], creating only
/// those that do not exist yet: shards persist across runs so each keeps its
/// own resolved `.dart_tool`.
///
/// [root] defaults to `<repo name>-mutation-shards` beside the repository, so
/// the shards are never inside the tree they mirror. Each is a full-repo
/// detached worktree, so relative path dependencies between packages resolve.
List<String> ensureShards({
  required String realRoot,
  required int count,
  String? root,
}) {
  final repo = Directory(realRoot).absolute;
  final base =
      root ??
      '${repo.parent.path}/${repo.uri.pathSegments.lastWhere((s) => s.isNotEmpty)}-mutation-shards';
  Directory(base).createSync(recursive: true);
  return [
    for (var i = 0; i < count; i++) _ensureShard(repo.path, '$base/shard-$i'),
  ];
}

String _ensureShard(String realRoot, String path) {
  if (!File('$path/.git').existsSync()) {
    final r = Process.runSync('git', [
      'worktree',
      'add',
      '-q',
      '--detach',
      path,
      'HEAD',
    ], workingDirectory: realRoot);
    if (r.exitCode != 0) {
      throw ShardSyncException('git worktree add $path: ${r.stderr}');
    }
  }
  return path;
}
