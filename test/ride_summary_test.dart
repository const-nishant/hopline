import 'package:flutter_test/flutter_test.dart';
import 'package:hopline/core/bridge/ride_status.dart';
import 'package:hopline/features/group/last_ride_card.dart';

void main() {
  test('a ride summary is parsed and written as plain lines', () {
    final summary = RideSummary.fromMap(<Object?, Object?>{
      'startedAtMs': 1765100000000,
      'durationS': 4320,
      'riders': ['Asha', 'Ravi'],
      'mostRidersAtOnce': 2,
      'talkS': 190,
      'heardS': 600,
      'audioQualityPct': 96,
      'batteryUsedPct': 14,
      'relayed': 812,
    });
    expect(formatDuration(summary.duration), '1 h 12 min');
    expect(summaryLines(summary), [
      'Rode with Asha, Ravi (up to 2 at once).',
      'You talked 3 min, heard 10 min.',
      'Audio 96% clean.',
      'Battery used: 14%.',
      'Relayed 812 packets for other riders.',
    ]);
  });

  test('a lone ride leaves out what was not measured', () {
    final summary = RideSummary.fromMap(<Object?, Object?>{
      'startedAtMs': 0,
      'durationS': 40,
      'riders': <Object?>[],
      'mostRidersAtOnce': 0,
      'talkS': 0,
      'heardS': 0,
      'audioQualityPct': null,
      'batteryUsedPct': null,
      'relayed': 0,
    });
    expect(formatDuration(summary.duration), '40 s');
    expect(summary.endedBecause, isNull);
    expect(summaryLines(summary), [
      'No other riders were heard.',
      'You talked 0 s, heard 0 s.',
    ]);
  });

  test('the reason a ride was ended for this rider is kept', () {
    final summary = RideSummary.fromMap(<Object?, Object?>{
      'startedAtMs': 0,
      'durationS': 40,
      'riders': <Object?>[],
      'mostRidersAtOnce': 0,
      'talkS': 0,
      'heardS': 0,
      'relayed': 0,
      'endedBecause': 'A rider removed you from this group.',
    });
    expect(summary.endedBecause, 'A rider removed you from this group.');
  });
}
