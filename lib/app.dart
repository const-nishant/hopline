import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import 'core/bridge/ride_status.dart';
import 'features/group/home_screen.dart';
import 'features/ride/ride_providers.dart';
import 'features/ride/ride_screen.dart';
import 'theme/app_theme.dart';

class HoplineApp extends StatelessWidget {
  const HoplineApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'Hopline',
      theme: AppTheme.dark(),
      home: const RootScreen(),
    );
  }
}

/// Shows the ride while the service runs, otherwise the home screen, and surfaces
/// rider-lost alerts and service errors wherever the user is.
class RootScreen extends ConsumerWidget {
  const RootScreen({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    ref.listen(rideEventsProvider, (_, next) {
      final message = switch (next.value) {
        AlertEvent(lost: true, :final riderName) =>
          '$riderName is out of range',
        AlertEvent(lost: false, :final riderName) => '$riderName is back',
        ErrorEvent(:final message) => message,
        _ => null,
      };
      if (message == null) return;
      if (next.value case AlertEvent(lost: true)) {
        unawaited(HapticFeedback.heavyImpact());
      }
      ScaffoldMessenger.of(context)
          .showSnackBar(SnackBar(content: Text(message)));
    });
    final running = ref.watch(rideStatusProvider.select((s) => s.running));
    return running ? const RideScreen() : const HomeScreen();
  }
}
