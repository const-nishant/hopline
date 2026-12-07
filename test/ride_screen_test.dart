import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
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
    await tester.scrollUntilVisible(find.text('Lost: out of range'), 200);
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

  testWidgets('signals are one tap away and sent over the channel', (
    tester,
  ) async {
    final calls = <MethodCall>[];
    tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(
      const MethodChannel('app.hopline/control'),
      (call) async {
        calls.add(call);
        return null;
      },
    );
    await _pump(tester, const RideStatus(running: true));
    await tester.tap(find.text('Send a signal'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Regroup'));
    await tester.pumpAndSettle();

    expect(calls.single.method, 'sendSignal');
    expect(calls.single.arguments, {'code': 3});
    expect(find.text('Sent "Regroup" to the group'), findsOneWidget);
  });

  testWidgets(
    'a push-to-talk hold survives a finger drifting on a scrolling page',
    (tester) async {
      final calls = <MethodCall>[];
      tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(
        const MethodChannel('app.hopline/control'),
        (call) async {
          calls.add(call);
          return null;
        },
      );
      final crowd = [
        for (var i = 0; i < 8; i++)
          Rider(
            id: i,
            name: 'Rider $i',
            hops: 1,
            signal: 4,
            battery: 50,
            talking: false,
            lost: false,
          ),
      ];
      await _pump(
        tester,
        RideStatus(running: true, mode: TalkMode.pushToTalk, riders: crowd),
      );
      final hold = await tester.startGesture(
        tester.getCenter(find.text('Hold to talk')),
      );
      await hold.moveBy(const Offset(0, -40));
      await tester.pump();
      expect(calls.map((c) => c.arguments), [
        {'held': true},
      ]);
      await hold.up();
      await tester.pump();
      expect(calls.map((c) => c.arguments), [
        {'held': true},
        {'held': false},
      ]);
    },
  );

  testWidgets('ride settings show the current alert and button choices', (
    tester,
  ) async {
    await _pump(
      tester,
      const RideStatus(
        running: true,
        spokenAlerts: false,
        helmetButton: true,
        noiseReduction: true,
        noiseReductionActive: true,
        batterySaver: true,
      ),
    );
    await tester.tap(find.byTooltip('Ride settings'));
    await tester.pumpAndSettle();
    final switches = tester.widgetList<SwitchListTile>(
      find.byType(SwitchListTile),
    );
    expect(switches.map((s) => s.value), [
      false,
      true,
      false,
      false,
      true,
      true,
    ]);
  });

  testWidgets('noise reduction says when the phone cannot run it', (
    tester,
  ) async {
    await _pump(tester, const RideStatus(running: true, noiseReduction: true));
    await tester.tap(find.byTooltip('Ride settings'));
    await tester.pumpAndSettle();
    expect(find.textContaining('cannot record at 48 kHz'), findsOneWidget);
  });

  testWidgets('the sensitivity slider sends the margin when released', (
    tester,
  ) async {
    final calls = <MethodCall>[];
    tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(
      const MethodChannel('app.hopline/control'),
      (call) async {
        calls.add(call);
        return null;
      },
    );
    await _pump(tester, const RideStatus(running: true));
    await tester.tap(find.byTooltip('Ride settings'));
    await tester.pumpAndSettle();
    final slider = find.byType(Slider);
    await tester.ensureVisible(slider);
    await tester.drag(slider, const Offset(400, 0));
    await tester.pumpAndSettle();
    expect(calls.map((c) => c.method), ['setVoiceSensitivity']);
    expect(calls.single.arguments, {'marginDb': RideStatus.minVoiceMarginDb});
  });

  testWidgets('tapping a rider opens volume controls that mute them', (
    tester,
  ) async {
    final calls = <MethodCall>[];
    tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(
      const MethodChannel('app.hopline/control'),
      (call) async {
        calls.add(call);
        return null;
      },
    );
    await _pump(
      tester,
      const RideStatus(
        running: true,
        riders: [
          Rider(
            id: 7,
            name: 'Asha',
            hops: 1,
            signal: 4,
            battery: 60,
            talking: false,
            lost: false,
            link: LinkSpeed.fast,
          ),
        ],
      ),
    );
    await tester.scrollUntilVisible(find.text('Asha'), 200);
    expect(find.textContaining('fast link'), findsOneWidget);
    await tester.tap(find.text('Asha'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Mute for me'));
    expect(calls.single.method, 'setRiderVolume');
    expect(calls.single.arguments, {'rider': 7, 'volume': 0.0});
  });

  testWidgets('private talk starts from the rider sheet and shows a banner', (
    tester,
  ) async {
    final calls = <MethodCall>[];
    tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(
      const MethodChannel('app.hopline/control'),
      (call) async {
        calls.add(call);
        return null;
      },
    );
    const asha = Rider(
      id: 7,
      name: 'Asha',
      hops: 1,
      signal: 4,
      battery: 60,
      talking: true,
      lost: false,
      hasKey: true,
      talkingPrivately: true,
    );
    await _pump(
      tester,
      const RideStatus(
        running: true,
        riders: [asha],
        privateTarget: PrivateTarget(id: 7, name: 'Asha', ready: false),
      ),
    );
    expect(find.textContaining('Waiting for Asha'), findsOneWidget);
    expect(find.textContaining('Talking to you privately'), findsOneWidget);

    await tester.tap(find.text('Talk to all'));
    expect(calls.single.arguments, {'rider': null});

    await tester.ensureVisible(find.text('Asha'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Asha'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Talk to everyone again'));
    expect(calls.last.method, 'setPrivateTarget');
    expect(calls.last.arguments, {'rider': null});
  });

  testWidgets('removing a rider names everyone else who will be cut off', (
    tester,
  ) async {
    final calls = <MethodCall>[];
    tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(
      const MethodChannel('app.hopline/control'),
      (call) async {
        calls.add(call);
        return null;
      },
    );
    await _pump(
      tester,
      const RideStatus(
        running: true,
        riders: [
          Rider(
            id: 7,
            name: 'Asha',
            hops: 1,
            signal: 4,
            battery: 60,
            talking: false,
            lost: false,
            hasKey: true,
          ),
          Rider(
            id: 8,
            name: 'Old',
            hops: 1,
            signal: 4,
            battery: 60,
            talking: false,
            lost: false,
          ),
          Rider(
            id: 9,
            name: 'Far',
            hops: 2,
            signal: 0,
            battery: 60,
            talking: false,
            lost: true,
            hasKey: true,
          ),
        ],
      ),
    );
    await tester.scrollUntilVisible(find.text('Asha'), 200);
    await tester.tap(find.text('Asha'));
    await tester.pumpAndSettle();
    await tester.ensureVisible(find.text('Remove from ride…'));
    await tester.tap(find.text('Remove from ride…'));
    await tester.pumpAndSettle();

    expect(find.text('Remove Asha?'), findsOneWidget);
    expect(find.text('• Old (Hopline older than 0.6.0)'), findsOneWidget);
    expect(find.text('• Far (out of range)'), findsOneWidget);
    await tester.tap(find.text('Remove Asha'));
    await tester.pumpAndSettle();
    expect(calls.single.method, 'removeRider');
    expect(calls.single.arguments, {'rider': 7});
  });

  testWidgets('a rider on an old app cannot be talked to privately', (
    tester,
  ) async {
    await _pump(
      tester,
      const RideStatus(
        running: true,
        riders: [
          Rider(
            id: 8,
            name: 'Old',
            hops: 1,
            signal: 4,
            battery: 60,
            talking: false,
            lost: false,
          ),
        ],
      ),
    );
    await tester.scrollUntilVisible(find.text('Old'), 200);
    await tester.tap(find.text('Old'));
    await tester.pumpAndSettle();
    expect(find.textContaining('older than 0.6.0'), findsOneWidget);
    expect(find.textContaining('Talk only to'), findsNothing);
  });

  testWidgets('a rider calling for help is shown with distance and direction', (
    tester,
  ) async {
    final semantics = tester.ensureSemantics();
    await _pump(
      tester,
      const RideStatus(
        running: true,
        heading: 90,
        riders: [
          Rider(
            id: 3,
            name: 'Asha',
            hops: 1,
            signal: 4,
            battery: 50,
            talking: false,
            lost: false,
            distanceM: 1234,
            bearingDeg: 45,
            locationAgeS: 2,
            sos: true,
          ),
        ],
      ),
    );
    expect(find.text('Asha needs help · 1.2 km NE'), findsOneWidget);
    expect(find.text('1.2 km'), findsOneWidget);
    expect(
      find.bySemanticsLabel(RegExp('1.2 km, to your left')),
      findsOneWidget,
    );
    semantics.dispose();
  });

  testWidgets("a crash countdown is cancelled with I'm OK", (tester) async {
    final calls = <MethodCall>[];
    tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(
      const MethodChannel('app.hopline/control'),
      (call) async {
        calls.add(call);
        return null;
      },
    );
    await _pump(tester, const RideStatus(running: true, crashCountdown: 17));
    expect(find.textContaining('Alerting the group in 17 s'), findsOneWidget);
    await tester.tap(find.text("I'm OK"));
    expect(calls.single.method, 'imOk');
  });

  testWidgets('calling for help needs a long press', (tester) async {
    final calls = <MethodCall>[];
    tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(
      const MethodChannel('app.hopline/control'),
      (call) async {
        calls.add(call);
        return null;
      },
    );
    await _pump(tester, const RideStatus(running: true));
    await tester.tap(find.text('Send a signal'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Hold to call riders for help'));
    await tester.pump();
    expect(calls, isEmpty);
    await tester.longPress(find.text('Hold to call riders for help'));
    await tester.pumpAndSettle();
    expect(calls.single.method, 'callForHelp');
  });

  testWidgets('an empty group explains what to do', (tester) async {
    await _pump(tester, const RideStatus(running: true));
    expect(find.textContaining('No other riders yet'), findsOneWidget);
    expect(find.textContaining('Searching for riders'), findsOneWidget);
  });
}
