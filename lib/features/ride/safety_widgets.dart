import 'dart:math' as math;

import 'package:flutter/material.dart';

import '../../core/bridge/ride_status.dart';
import '../../theme/app_theme.dart';

/// "340 m" up to a kilometre, then "1.2 km".
String formatDistance(int metres) =>
    metres < 1000 ? '$metres m' : '${(metres / 1000).toStringAsFixed(1)} km';

/// The nearest of eight compass points, e.g. "NE".
String compassPoint(int degrees) => const [
  'N',
  'NE',
  'E',
  'SE',
  'S',
  'SW',
  'W',
  'NW',
][((degrees + 22) % 360) ~/ 45];

/// Where a rider is: an arrow relative to the way this rider faces (or a compass point when the
/// heading is unknown) and the distance. Greyed out when the position is over a minute old.
class RiderDirection extends StatelessWidget {
  const RiderDirection({
    required this.distanceM,
    required this.bearingDeg,
    required this.heading,
    required this.ageS,
    super.key,
  });

  final int distanceM;
  final int bearingDeg;
  final int? heading;
  final int ageS;

  @override
  Widget build(BuildContext context) {
    final color = ageS > 60 ? AppTheme.muted : Colors.white;
    final pointer = heading == null
        ? Text(
            compassPoint(bearingDeg),
            style: TextStyle(color: color, fontWeight: FontWeight.w700),
          )
        : Transform.rotate(
            angle: (bearingDeg - heading!) * math.pi / 180,
            child: Icon(Icons.navigation, color: color, size: 28),
          );
    final place = heading == null
        ? '${compassPoint(bearingDeg)} of you'
        : _side(bearingDeg - heading!);
    return Semantics(
      label: '${formatDistance(distanceM)}, $place',
      excludeSemantics: true,
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          pointer,
          Text(formatDistance(distanceM), style: TextStyle(color: color)),
        ],
      ),
    );
  }

  static String _side(int relative) {
    final r = (relative % 360 + 360) % 360;
    if (r < 30 || r > 330) return 'straight ahead';
    if (r >= 150 && r <= 210) return 'behind you';
    return r < 180 ? 'to your right' : 'to your left';
  }
}

/// Red banner for each rider who has called for help, with where they are when known.
class HelpBanner extends StatelessWidget {
  const HelpBanner({required this.rider, super.key});

  final Rider rider;

  @override
  Widget build(BuildContext context) {
    final where = switch ((rider.distanceM, rider.bearingDeg)) {
      (final d?, final b?) => ' · ${formatDistance(d)} ${compassPoint(b)}',
      _ => '',
    };
    return Semantics(
      liveRegion: true,
      child: Container(
        width: double.infinity,
        color: AppTheme.alertRed,
        padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 14),
        child: Row(
          children: [
            const Icon(Icons.sos, color: Colors.black, size: 32),
            const SizedBox(width: 12),
            Expanded(
              child: Text(
                '${rider.name} needs help$where',
                style: const TextStyle(
                  color: Colors.black,
                  fontSize: 20,
                  fontWeight: FontWeight.w800,
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

/// This rider's crash countdown or active help call, with a large "I'm OK" button.
class OwnHelpCard extends StatelessWidget {
  const OwnHelpCard({required this.status, required this.onImOk, super.key});

  final RideStatus status;
  final VoidCallback onImOk;

  @override
  Widget build(BuildContext context) {
    final message = switch (status.crashCountdown) {
      final s? => 'Possible crash. Alerting the group in $s s.',
      null => 'Help call sent. Riders in range are being alerted.',
    };
    return Semantics(
      liveRegion: true,
      child: Container(
        width: double.infinity,
        color: AppTheme.alertRed,
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Text(
              message,
              style: const TextStyle(
                color: Colors.black,
                fontSize: 20,
                fontWeight: FontWeight.w800,
              ),
            ),
            const SizedBox(height: 12),
            FilledButton(
              style: FilledButton.styleFrom(
                backgroundColor: Colors.black,
                foregroundColor: Colors.white,
                minimumSize: const Size.fromHeight(64),
                textStyle: const TextStyle(
                  fontSize: 24,
                  fontWeight: FontWeight.w800,
                ),
              ),
              onPressed: onImOk,
              child: const Text("I'm OK"),
            ),
          ],
        ),
      ),
    );
  }
}
