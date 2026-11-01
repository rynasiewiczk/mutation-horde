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
/// resolved in the shard, gets [pubGet]. Finally the git-visible
/// `lib/`+`test/` files of every [packageDirs] entry must match the real
/// tree's ([treeManifest]), or the run is refused naming the first
/// differing file.
class ShardSync {
  ShardSync({
    required this.realRoot,
    required this.sourceDirs,
    required this.packageDirs,
    required this.pubGet,
  });

  /// The real repository's top-level directory.
  final String realRoot;

  /// Repo-relative directories whose uncommitted changes are mirrored.
  final List<String> sourceDirs;

  /// Repo-relative package roots: resolved with [pubGet] and hashed, the
  /// app first.
  final List<String> packageDirs;

  final Future<void> Function(String packageDir) pubGet;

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

    final diff = firstDifference(
      treeManifest([for (final p in packageDirs) '$realRoot/$p']),
      treeManifest([for (final p in packageDirs) '$shardRoot/$p']),
    );
    if (diff != null) {
      final slash = diff.indexOf('/');
      final index = int.parse(diff.substring(0, slash));
      final path = '${packageDirs[index]}/${diff.substring(slash + 1)}';
      throw ShardSyncException(
        'shard $shardRoot does not match the real tree after sync: '
        '$path differs; refusing to run',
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
/// [root] defaults to [defaultShardBase]. Each shard is a full-repo detached
/// worktree, so relative path dependencies between packages resolve.
///
/// On Windows a shard path longer than [realRoot] is refused unless long
/// paths are enabled: the real tree is known to build at its own depth, and
/// native build output (dartcv4 under `.dart_tool`) is what overruns
/// MAX_PATH first.
List<String> ensureShards({
  required String realRoot,
  required int count,
  String? root,
  bool Function() longPathsEnabled = windowsLongPathsEnabled,
  bool? windows,
}) {
  final repo = Directory(realRoot).absolute;
  final base = root ?? defaultShardBase(repo.path, windows: windows);
  final paths = [for (var i = 0; i < count; i++) '$base/s$i'];
  if ((windows ?? Platform.isWindows) && paths.isNotEmpty) {
    final longest = Directory(paths.last).absolute.path;
    if (longest.length > repo.path.length && !longPathsEnabled()) {
      throw ShardSyncException(
        'shard path $longest is longer than the repository path '
        '${repo.path} and Windows long paths are not enabled; enable both '
        '`git config --global core.longpaths true` and the LongPathsEnabled '
        'registry value, or configure a shorter shard root',
      );
    }
  }
  Directory(base).createSync(recursive: true);
  return [for (final p in paths) _ensureShard(repo.path, p)];
}

/// Where shards live when no root is configured: never inside the repo.
///
/// On Windows a short `<drive>:/mshards/<repo name>` keeps deep build paths
/// under MAX_PATH; elsewhere `<repo name>-mutation-shards` beside the repo.
String defaultShardBase(String realRoot, {bool? windows}) {
  final repo = Directory(realRoot).absolute;
  final name = repo.uri.pathSegments.lastWhere((s) => s.isNotEmpty);
  if (windows ?? Platform.isWindows) {
    final path = repo.path.replaceAll(r'\', '/');
    final drive = RegExp(r'^[A-Za-z]:').stringMatch(path) ?? 'C:';
    final short = name.length > 16 ? name.substring(0, 16) : name;
    return '$drive/mshards/$short';
  }
  return '${repo.parent.path}/$name-mutation-shards';
}

/// Whether both git (`core.longpaths`) and Windows (`LongPathsEnabled`)
/// accept paths past MAX_PATH.
bool windowsLongPathsEnabled() {
  final git = Process.runSync('git', ['config', '--get', 'core.longpaths']);
  if ((git.stdout as String).trim().toLowerCase() != 'true') return false;
  final reg = Process.runSync('reg', [
    'query',
    r'HKLM\SYSTEM\CurrentControlSet\Control\FileSystem',
    '/v',
    'LongPathsEnabled',
  ]);
  return RegExp(r'0x0*1\b').hasMatch(reg.stdout as String);
}

/// Reuses [path] only when it is a worktree of [realRoot]'s repository;
/// otherwise creates it. A registration whose directory was deleted is
/// pruned first, and `add -f` covers one that is still locked or listed.
String _ensureShard(String realRoot, String path) {
  if (File('$path/.git').existsSync() || Directory('$path/.git').existsSync()) {
    final mine = _commonDir(realRoot);
    final theirs = _commonDir(path);
    if (theirs != mine) {
      throw ShardSyncException(
        'shard $path is a worktree of another repository '
        '(${theirs ?? 'unreadable'}); remove it or configure another '
        'shard root',
      );
    }
    return path;
  }
  _runGit(realRoot, ['worktree', 'prune']);
  _runGit(realRoot, ['worktree', 'add', '-q', '-f', '--detach', path, 'HEAD']);
  return path;
}

String? _commonDir(String dir) {
  final r = Process.runSync('git', [
    'rev-parse',
    '--path-format=absolute',
    '--git-common-dir',
  ], workingDirectory: dir);
  if (r.exitCode != 0) return null;
  final p = (r.stdout as String).trim().replaceAll(r'\', '/');
  return Platform.isWindows ? p.toLowerCase() : p;
}

void _runGit(String dir, List<String> args) {
  final r = Process.runSync('git', args, workingDirectory: dir);
  if (r.exitCode != 0) {
    throw ShardSyncException('git ${args.join(' ')} in $dir: ${r.stderr}');
  }
}
