import 'package:flutter_test/flutter_test.dart';
import 'package:hopline/core/bridge/ride_status.dart';

void main() {
  test('parses a running status with riders', () {
    final event = RideEvent.fromMap(<Object?, Object?>{
      'type': 'status',
      'running': true,
      'groupName': 'Ghats',
      'riderName': 'Asha',
      'link': 'connected',
      'neighbours': 2,
      'transmitting': true,
      'mode': 'PUSH_TO_TALK',
      'muted': false,
      'route': 'bluetooth',
      'bitrate': 16000,
      'clockSkewMinutes': -20,
      'foreignVersion': 1,
      'spokenAlerts': false,
      'helmetButton': true,
      'locationSharing': true,
      'gpsOn': true,
      'hasFix': true,
      'heading': 90,
      'crashDetection': true,
      'crashCountdown': 12,
      'helpCallActive': false,
      'voiceMarginDb': 8,
      'noiseReduction': true,
      'noiseReductionActive': false,
      'batterySaver': true,
      'riders': [
        {
          'id': 7,
          'name': 'Ravi',
          'hops': 2,
          'signal': 3,
          'battery': 80,
          'talking': true,
          'lost': false,
          'rttMs': 42,
          'distanceM': 340,
          'bearingDeg': 45,
          'locationAgeS': 3,
          'sos': true,
          'volume': 0.5,
          'link': 'high',
        },
        {
          'id': 9,
          'name': 'Meera',
          'hops': 1,
          'signal': 0,
          'battery': 255,
          'talking': false,
          'lost': true,
          'rttMs': null,
        },
      ],
    });

    final status = (event as StatusEvent).status;
    expect(status.running, isTrue);
    expect(status.mode, TalkMode.pushToTalk);
    expect(status.riders.map((r) => r.name), ['Ravi', 'Meera']);
    expect(status.riders.first.rttMs, 42);
    expect(status.lostRiders.single.name, 'Meera');
    expect(status.clockSkewMinutes, -20);
    expect(status.foreignVersion, 1);
    expect(status.spokenAlerts, isFalse);
    expect(status.helmetButton, isTrue);
    expect(status.heading, 90);
    expect(status.crashCountdown, 12);
    expect(status.helpPending, isTrue);
    expect(status.ridersNeedingHelp.single.distanceM, 340);
    expect(status.riders.last.distanceM, isNull);
    expect(status.voiceMarginDb, 8);
    expect(status.noiseReduction && !status.noiseReductionActive, isTrue);
    expect(status.batterySaver, isTrue);
    expect(status.riders.first.volume, 0.5);
    expect(status.riders.first.link, LinkSpeed.fast);
    expect(status.riders.last.volume, 1);
    expect(status.riders.last.link, isNull);
  });

  test('private talk and rider keys are parsed', () {
    final status = RideStatus.fromMap(<Object?, Object?>{
      'running': true,
      'privateTarget': <Object?, Object?>{
        'id': 4,
        'name': 'Kim',
        'ready': true,
      },
      'riders': [
        <Object?, Object?>{
          'id': 4,
          'name': 'Kim',
          'hasKey': true,
          'talkingPrivately': true,
          'lost': false,
        },
        <Object?, Object?>{'id': 5, 'name': 'Lee', 'lost': false},
      ],
    });
    expect(status.privateTarget?.name, 'Kim');
    expect(status.privateTarget?.ready, isTrue);
    expect(status.riders.first.talkingPrivately, isTrue);
    expect(status.riders.last.hasKey, isFalse);
    expect(status.leftOutByRemoving(status.riders.first).map((r) => r.name), [
      'Lee',
    ]);
    expect(RideStatus.fromMap({'running': true}).privateTarget, isNull);
  });

  test('a stopped service parses as idle', () {
    final event = RideEvent.fromMap(<Object?, Object?>{
      'type': 'status',
      'running': false,
    });
    expect((event as StatusEvent).status.running, isFalse);
  });

  test('alerts and errors are typed; unknown shapes surface as errors', () {
    final lost = RideEvent.fromMap(<Object?, Object?>{
      'type': 'alert',
      'kind': 'lost',
      'name': 'Ravi',
      'text': 'Ravi is out of range',
    });
    expect(
      lost,
      isA<AlertEvent>()
          .having((a) => a.kind, 'kind', AlertKind.lost)
          .having((a) => a.text, 'text', 'Ravi is out of range')
          .having((a) => a.urgent, 'urgent', isTrue),
    );
    final back = RideEvent.fromMap(<Object?, Object?>{
      'type': 'alert',
      'kind': 'returned',
      'name': 'Ravi',
      'text': 'Ravi is back',
    });
    expect((back as AlertEvent).urgent, isFalse);
    final sos = RideEvent.fromMap(<Object?, Object?>{
      'type': 'alert',
      'kind': 'sos',
      'name': 'Ravi',
      'text': 'Ravi needs help',
    });
    expect((sos as AlertEvent).kind, AlertKind.sos);
    expect(sos.urgent, isTrue);
    expect(
      RideEvent.fromMap(<Object?, Object?>{'type': 'error', 'message': 'x'}),
      isA<ErrorEvent>(),
    );
    expect(RideEvent.fromMap('nonsense'), isA<ErrorEvent>());
    expect(
      RideEvent.fromMap(<Object?, Object?>{'type': 'mystery'}),
      isA<ErrorEvent>(),
    );
  });

  test('unknown talk modes fall back to voice activated', () {
    expect(TalkMode.fromWire('SOMETHING'), TalkMode.voiceActivated);
    expect(TalkMode.fromWire(TalkMode.pushToTalk.wire), TalkMode.pushToTalk);
  });
}
