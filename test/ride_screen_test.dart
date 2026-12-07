import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:hopline/core/bridge/ride_status.dart';
import 'package:hopline/features/ride/ride_providers.dart';
import 'package:hopline/features/ride/ride_screen.dart';
import 'package:hopline/theme/app_theme.dart';

class _FixedStatus extends RideStatusNotifier {
  _FixedStatus(this.status);

  final RideStatus status;

  @override
  RideStatus build() => status;
}

Future<void> _pump(WidgetTester tester, RideStatus status) => tester.pumpWidget(
  ProviderScope(
    overrides: [rideStatusProvider.overrideWith(() => _FixedStatus(status))],
    child: MaterialApp(theme: AppTheme.dark(), home: const RideScreen()),
  ),
);

void main() {
  const riders = [
    Rider(
      id: 1,
      name: 'Ravi',
      hops: 1,
      signal: 4,
      battery: 70,
      talking: true,
      lost: false,
    ),
    Rider(
      id: 2,
      name: 'Meera',
      hops: 3,
      signal: 0,
      battery: 40,
      talking: false,
      lost: true,
    ),
  ];

  testWidgets('shows riders with hop counts and a lost banner', (tester) async {
    await _pump(
      tester,
      const RideStatus(
        running: true,
        groupName: 'Ghats',
        neighbours: 1,
        riders: riders,
      ),
    );

    expect(find.text('Ghats'), findsOneWidget);
    expect(find.text('Ravi'), findsOneWidget);
    expect(find.text('direct · 70%'), findsOneWidget);
    expect(find.text('Rider lost: Meera'), findsOneWidget);
    expect(find.text('Lost: out of range'), findsOneWidget);
  });

  testWidgets('push-to-talk mode asks the rider to hold', (tester) async {
    await _pump(
      tester,
      const RideStatus(running: true, mode: TalkMode.pushToTalk),
    );
    expect(find.text('Hold to talk'), findsOneWidget);
  });

  testWidgets('muted state is shown on the talk button', (tester) async {
    await _pump(tester, const RideStatus(running: true, muted: true));
    expect(find.text('Muted'), findsOneWidget);
  });

  testWidgets('a clock-skew warning tells riders how to fix it', (
    tester,
  ) async {
    await _pump(tester, const RideStatus(running: true, clockSkewMinutes: -20));
    expect(find.textContaining('about 20 min behind yours'), findsOneWidget);
    expect(find.textContaining('automatic date and time'), findsOneWidget);
  });

  testWidgets('a rider on another version is told to update', (tester) async {
    await _pump(tester, const RideStatus(running: true, foreignVersion: 1));
    expect(find.textContaining('different version of Hopline'), findsOneWidget);
  });

  testWidgets('an empty group explains what to do', (tester) async {
    await _pump(tester, const RideStatus(running: true));
    expect(find.textContaining('No other riders yet'), findsOneWidget);
    expect(find.textContaining('Searching for riders'), findsOneWidget);
  });
}
