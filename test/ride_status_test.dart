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
    });
    expect(lost, isA<AlertEvent>().having((a) => a.lost, 'lost', isTrue));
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
