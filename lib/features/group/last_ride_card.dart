import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../core/bridge/ride_status.dart';
import '../../theme/app_theme.dart';
import '../ride/ride_providers.dart';

/// "1 h 12 min", "8 min" or "40 s".
String formatDuration(Duration d) {
  if (d.inMinutes < 1) return '${d.inSeconds} s';
  if (d.inHours < 1) return '${d.inMinutes} min';
  return '${d.inHours} h ${d.inMinutes % 60} min';
}

/// The lines of a ride summary, most useful first.
List<String> summaryLines(RideSummary s) => [
  s.riders.isEmpty
      ? 'No other riders were heard.'
      : 'Rode with ${s.riders.join(', ')} (up to ${s.mostRidersAtOnce} at once).',
  'You talked ${formatDuration(Duration(seconds: s.talkS))}, heard '
      '${formatDuration(Duration(seconds: s.heardS))}.',
  if (s.audioQualityPct case final q?) 'Audio $q% clean.',
  if (s.batteryUsedPct case final b?) 'Battery used: $b%.',
  if (s.relayed > 0) 'Relayed ${s.relayed} packets for other riders.',
];

/// What the last ride amounted to, shown on the home screen until the next ride ends.
class LastRideCard extends ConsumerWidget {
  const LastRideCard({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final summary = ref.watch(lastRideSummaryProvider).value;
    if (summary == null) return const SizedBox.shrink();
    final started = TimeOfDay.fromDateTime(summary.startedAt).format(context);
    return Card(
      color: AppTheme.panel,
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(
              'Last ride: ${formatDuration(summary.duration)} from $started',
              style: const TextStyle(fontSize: 18, fontWeight: FontWeight.w700),
            ),
            if (summary.endedBecause case final reason?)
              Padding(
                padding: const EdgeInsets.only(top: 8),
                child: Text(
                  reason,
                  style: const TextStyle(
                    color: AppTheme.amber,
                    fontWeight: FontWeight.w600,
                  ),
                ),
              ),
            const SizedBox(height: 8),
            for (final line in summaryLines(summary))
              Padding(
                padding: const EdgeInsets.only(top: 4),
                child: Text(
                  line,
                  style: const TextStyle(color: AppTheme.muted),
                ),
              ),
          ],
        ),
      ),
    );
  }
}
