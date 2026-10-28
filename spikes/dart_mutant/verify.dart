// Spike check: events from events_shim.dart against the reconciled report, by id.
//   dart run verify.dart <events.ndjson> <reconciled report.json>
// ignore_for_file: avoid_print
import 'dart:convert';
import 'dart:io';

void main(List<String> args) {
  final events = [
    for (final line in File(args[0]).readAsLinesSync())
      if (line.isNotEmpty) jsonDecode(line) as Map<String, dynamic>,
  ];
  final report =
      jsonDecode(File(args[1]).readAsStringSync()) as Map<String, dynamic>;

  final started = <String>[];
  final tested = <String, Map<String, dynamic>>{};
  final late = <String>[];
  for (final e in events) {
    switch (e['type']) {
      case 'mutantStarted':
        started.add(e['id'] as String);
      case 'mutantTested':
        final id = e['mutant']['id'] as String;
        tested[id] = e['mutant'] as Map<String, dynamic>;
        if (started.last != id) late.add(id);
    }
  }

  final statuses = <String, int>{};
  final problems = <String>[];
  var withEvent = 0, statusMatch = 0, total = 0, fromReport = 0;
  final reportIds = <String>{};
  for (final file in (report['files'] as Map<String, dynamic>).values) {
    for (final m
        in (file as Map<String, dynamic>)['mutants'] as List<dynamic>) {
      total++;
      final id = m['id'] as String;
      final status = m['status'] as String;
      statuses.update(status, (n) => n + 1, ifAbsent: () => 1);
      if (!reportIds.add(id)) problems.add('$id: duplicate id in report');
      final event = tested[id];
      if (event == null) {
        // Killed on timeout before it could report: the report supplies it.
        if (started.contains(id) && status == 'Timeout') {
          fromReport++;
        } else {
          problems.add('$id: no mutantTested event');
        }
        continue;
      }
      withEvent++;
      if (event['status'] == status) {
        statusMatch++;
      } else {
        problems.add('$id: event ${event['status']} != report $status');
      }
    }
  }
  print(
    const JsonEncoder.withIndent(' ').convert({
      'reportMutants': total,
      'reportStatuses': statuses,
      'mutantStartedEvents': started.length,
      'mutantTestedEvents': tested.length,
      'reportMutantsWithEvent': withEvent,
      'statusMatches': statusMatch,
      'timeoutsFromReport': fromReport,
      'mismatchRate': total == 0
          ? null
          : (total - statusMatch - fromReport) / total,
      'lateResults': late.length,
      'eventsWithoutReportMutant': [
        for (final id in tested.keys)
          if (!reportIds.contains(id)) id,
      ],
      'runFinished': events.any((e) => e['type'] == 'runFinished'),
      'problems': problems,
    }),
  );
  exitCode = problems.isEmpty ? 0 : 1;
}
