import 'dart:io';

import 'package:test/test.dart';

import '../lib/src/shards.dart';
import '../lib/src/tree_hash.dart';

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

  ShardSync sync({String Function(List<String>)? hash}) => ShardSync(
    realRoot: real,
    sourceDirs: const ['mobile/app', 'mobile/packages'],
    packageDirs: const ['mobile/app', 'mobile/packages/p'],
    pubGet: (dir) async => pubGets.add(dir.replaceAll(r'\', '/')),
    hash: hash ?? treeHash,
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

  test('a hash mismatch refuses with a clear error', () async {
    var n = 0;
    final s = sync(hash: (_) => '${n++}');
    await expectLater(
      s.sync(shard),
      throwsA(
        isA<ShardSyncException>().having(
          (e) => e.message,
          'message',
          allOf(contains(shard), contains('does not match')),
        ),
      ),
    );
  });
}
