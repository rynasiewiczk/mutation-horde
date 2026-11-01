import 'dart:io';

import 'package:test/test.dart';

import '../lib/src/shards.dart';

void git(String dir, List<String> args) {
  final r = Process.runSync('git', [
    '-c',
    'user.name=t',
    '-c',
    'user.email=t@t',
    '-c',
    'core.autocrlf=false',
    ...args,
  ], workingDirectory: dir);
  if (r.exitCode != 0) throw StateError('git $args: ${r.stderr}');
}

void write(String root, String path, String body) => File('$root/$path')
  ..createSync(recursive: true)
  ..writeAsStringSync(body);

String read(String root, String path) => File('$root/$path').readAsStringSync();

bool exists(String root, String path) => File('$root/$path').existsSync();

void main() {
  group('ensureShards', creationTests);

  late Directory tmp;
  late String real;
  late String shard;
  late List<String> pubGets;

  setUp(() {
    tmp = Directory.systemTemp.createTempSync('shards_');
    real = '${tmp.path}/real';
    shard = '${tmp.path}/shard';
    Directory(real).createSync();
    git(real, ['init', '-q']);
    write(real, 'mobile/app/pubspec.yaml', 'name: app');
    write(real, 'mobile/app/lib/a.dart', 'int a = 1;');
    write(real, 'mobile/app/lib/gone.dart', 'int g = 1;');
    write(real, 'mobile/app/test/a_test.dart', 'void main() {}');
    write(real, 'mobile/packages/p/pubspec.yaml', 'name: p');
    write(real, 'mobile/packages/p/lib/p.dart', 'int p = 1;');
    git(real, ['add', '-A']);
    git(real, ['commit', '-q', '-m', 'init']);
    git(real, ['worktree', 'add', '-q', '--detach', shard]);
    pubGets = [];
  });

  tearDown(() {
    try {
      tmp.deleteSync(recursive: true);
    } on FileSystemException {
      // Windows can hold a handle briefly; a leaked temp dir is harmless.
    }
  });

  ShardSync sync({void Function(String dir)? afterPubGet}) => ShardSync(
    realRoot: real,
    sourceDirs: const ['mobile/app', 'mobile/packages'],
    packageDirs: const ['mobile/app', 'mobile/packages/p'],
    pubGet: (dir) async {
      pubGets.add(dir.replaceAll(r'\', '/'));
      afterPubGet?.call(dir);
    },
  );

  test('restores a mutated, a deleted and an untracked file', () async {
    write(shard, 'mobile/app/lib/a.dart', 'int a = 999;');
    File('$shard/mobile/app/lib/gone.dart').deleteSync();
    write(shard, 'mobile/app/lib/stray.dart', 'int s = 1;');

    await sync().sync(shard);

    expect(read(shard, 'mobile/app/lib/a.dart'), 'int a = 1;');
    expect(read(shard, 'mobile/app/lib/gone.dart'), 'int g = 1;');
    expect(exists(shard, 'mobile/app/lib/stray.dart'), isFalse);
  });

  test('keeps .dart_tool and build in the shard', () async {
    write(shard, 'mobile/app/.dart_tool/package_config.json', '{}');
    write(shard, 'mobile/app/build/out.bin', 'x');

    await sync().sync(shard);

    expect(exists(shard, 'mobile/app/.dart_tool/package_config.json'), isTrue);
    expect(exists(shard, 'mobile/app/build/out.bin'), isTrue);
  });

  test('copies dirty, untracked and deletions from the real tree', () async {
    write(real, 'mobile/app/lib/a.dart', 'int a = 2;');
    write(real, 'mobile/app/lib/new/n.dart', 'int n = 1;');
    write(real, 'mobile/packages/p/lib/q.dart', 'int q = 1;');
    File('$real/mobile/app/lib/gone.dart').deleteSync();

    await sync().sync(shard);

    expect(read(shard, 'mobile/app/lib/a.dart'), 'int a = 2;');
    expect(read(shard, 'mobile/app/lib/new/n.dart'), 'int n = 1;');
    expect(read(shard, 'mobile/packages/p/lib/q.dart'), 'int q = 1;');
    expect(exists(shard, 'mobile/app/lib/gone.dart'), isFalse);
  });

  test('follows a new real HEAD', () async {
    write(real, 'mobile/app/lib/a.dart', 'int a = 3;');
    git(real, ['commit', '-q', '-am', 'next']);

    await sync().sync(shard);

    expect(read(shard, 'mobile/app/lib/a.dart'), 'int a = 3;');
  });

  test('a pubspec change triggers pub get for that package only', () async {
    write(shard, 'mobile/app/.dart_tool/package_config.json', '{}');
    write(shard, 'mobile/packages/p/.dart_tool/package_config.json', '{}');
    await sync().sync(shard);
    expect(pubGets, isEmpty);

    write(real, 'mobile/packages/p/pubspec.yaml', 'name: p\n# changed');
    await sync().sync(shard);

    expect(pubGets, ['$shard/mobile/packages/p'.replaceAll(r'\', '/')]);
  });

  test('a package never resolved in the shard gets pub get', () async {
    await sync().sync(shard);
    expect(pubGets, hasLength(2));
  });

  test('a drift sync missed refuses and names the file', () async {
    final s = sync(
      afterPubGet: (_) => write(shard, 'mobile/app/lib/a.dart', 'int a = 6;'),
    );
    await expectLater(
      s.sync(shard),
      throwsA(
        isA<ShardSyncException>().having(
          (e) => e.message,
          'message',
          allOf(
            contains(shard),
            contains('does not match'),
            contains('mobile/app/lib/a.dart'),
          ),
        ),
      ),
    );
  });

  test('a gitignored generated file under lib does not refuse', () async {
    write(real, 'mobile/app/.gitignore', '*.g.dart\n');
    git(real, ['add', '-A']);
    git(real, ['commit', '-q', '-m', 'ignore']);
    write(real, 'mobile/app/lib/a.g.dart', 'int generated = 1;');

    await sync().sync(shard);

    expect(exists(shard, 'mobile/app/lib/a.g.dart'), isFalse);
  });

  test('a line-ending-only difference under autocrlf matches', () async {
    // The real tree keeps an LF file git reports clean under
    // core.autocrlf=true, while the shard's checkout of the same blob is
    // CRLF. (The reverse, a CRLF edit of an LF blob, git reports as
    // modified, so sync copies it byte for byte.)
    write(real, 'mobile/app/lib/a.dart', 'int a = 1;\nint b = 2;\n');
    git(real, ['commit', '-q', '-am', 'lines']);
    Process.runSync('git', [
      'config',
      'core.autocrlf',
      'true',
    ], workingDirectory: real);

    await sync().sync(shard);

    expect(read(real, 'mobile/app/lib/a.dart'), 'int a = 1;\nint b = 2;\n');
    expect(
      read(shard, 'mobile/app/lib/a.dart'),
      'int a = 1;\r\nint b = 2;\r\n',
    );
  });
}

void creationTests() {
  late Directory tmp;
  late String real;

  setUp(() {
    tmp = Directory.systemTemp.createTempSync('shard_create_');
    real = '${tmp.path}/repo';
    Directory(real).createSync();
    git(real, ['init', '-q']);
    write(real, 'a.txt', 'a');
    git(real, ['add', '-A']);
    git(real, ['commit', '-q', '-m', 'init']);
  });

  tearDown(() {
    try {
      tmp.deleteSync(recursive: true);
    } on FileSystemException {
      // Windows can hold a handle briefly; a leaked temp dir is harmless.
    }
  });

  List<String> worktrees() =>
      (Process.runSync('git', [
                'worktree',
                'list',
                '--porcelain',
              ], workingDirectory: real).stdout
              as String)
          .split('\n')
          .where((l) => l.startsWith('worktree '))
          .toList();

  List<String> shards(int count, {String? root}) => ensureShards(
    realRoot: real,
    count: count,
    root: root ?? '${tmp.path}/shards',
    longPathsEnabled: () => true,
  );

  test('first call creates N worktrees', () {
    final made = shards(3);
    expect(made, hasLength(3));
    for (final s in made) {
      expect(File('$s/a.txt').readAsStringSync(), 'a');
    }
    expect(worktrees(), hasLength(4));
  });

  test('a second call reuses them', () {
    final first = shards(2);
    write(first[0], 'marker', 'kept');
    final second = shards(2);
    expect(second, first);
    expect(File('${first[0]}/marker').readAsStringSync(), 'kept');
    expect(worktrees(), hasLength(3));
  });

  test('growing N adds only the new ones', () {
    final first = shards(2);
    write(first[1], 'marker', 'kept');
    final grown = shards(4);
    expect(grown.take(2), first);
    expect(File('${first[1]}/marker').readAsStringSync(), 'kept');
    expect(worktrees(), hasLength(5));
  });

  test('the root defaults outside the repo', () {
    String slash(String p) => p.replaceAll(r'\', '/');
    final repo = slash(Directory(real).absolute.path);
    for (final windows in [true, false]) {
      final base = slash(defaultShardBase(real, windows: windows));
      expect(base.startsWith('$repo/'), isFalse);
    }
    expect(
      slash(defaultShardBase(real, windows: false)),
      startsWith('${slash(tmp.path)}/'),
    );
  });

  test('the Windows default shard path stays short', () {
    const deep =
        'C:/Users/someone/AndroidStudioProjects/a/very/long/path/to/project';
    final base = defaultShardBase(deep, windows: true);
    expect(base, startsWith('C:/mshards/'));
    expect('$base/s9'.length, lessThanOrEqualTo(40));
  });

  test('a shard path longer than the real root fails fast without long '
      'paths', () {
    expect(
      () => ensureShards(
        realRoot: real,
        count: 1,
        root: '${tmp.path}/a/much/longer/shard/root/than/the/repo',
        longPathsEnabled: () => false,
        windows: true,
      ),
      throwsA(
        isA<ShardSyncException>().having(
          (e) => e.message,
          'message',
          allOf(contains('core.longpaths'), contains('LongPathsEnabled')),
        ),
      ),
    );
  });

  test('long paths enabled lets a long shard root through', () {
    final made = ensureShards(
      realRoot: real,
      count: 1,
      root: '${tmp.path}/a/much/longer/shard/root/than/the/repo',
      longPathsEnabled: () => true,
      windows: true,
    );
    expect(made, hasLength(1));
  });

  test('a shard directory deleted by hand is recreated', () {
    final first = shards(2);
    Directory(first[1]).deleteSync(recursive: true);
    final again = shards(2);
    expect(again, first);
    expect(File('${first[1]}/a.txt').readAsStringSync(), 'a');
    expect(worktrees(), hasLength(3));
  });

  test('a shard whose .git points at a foreign repo is never reused', () {
    final other = '${tmp.path}/other';
    Directory(other).createSync();
    git(other, ['init', '-q']);
    write(other, 'b.txt', 'b');
    git(other, ['add', '-A']);
    git(other, ['commit', '-q', '-m', 'init']);
    final foreign = '${tmp.path}/shards/s0';
    git(other, ['worktree', 'add', '-q', '--detach', foreign]);

    expect(
      () => shards(1),
      throwsA(
        isA<ShardSyncException>().having(
          (e) => e.message,
          'message',
          allOf(contains('s0'), contains('another repository')),
        ),
      ),
    );
    expect(File('$foreign/a.txt').existsSync(), isFalse);
  });

  test('a configured root is used', () {
    final root = '${tmp.path}/custom';
    final made = shards(1, root: root);
    expect(
      made.single.replaceAll(r'\', '/'),
      startsWith('$root/'.replaceAll(r'\', '/')),
    );
  });
}
