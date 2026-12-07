# Hopline

Offline group voice intercom for motorcycle riders. Phones talk to each other directly over
Bluetooth and Wi-Fi (Google Nearby Connections) and relay each other's voice, so a rider at the back
of the group can hear the leader through the phones in between. No internet, no servers, no accounts.

- Android 8.0 (API 26) to Android 17 (API 37). Built with compileSdk 37, targetSdk 36.
- Create a group, show its QR code, and other riders scan it to join. The QR holds the group key.
- Voice is Opus at 16 kbps (8 kbps on bad links), end-to-end encrypted with AES-GCM, and flooded
  through up to 4 relays.
- Voice-activated or push-to-talk; Bluetooth headsets are used automatically.
- Lost riders and one-tap group signals (stop, fuel, regroup, hazard, slow down, all good) are
  spoken through the headset. Music from other apps is lowered while riders talk.
- Optional location sharing: each rider's distance and an arrow pointing to them, using the GPS
  course while moving and the compass when stopped.
- Help calls: *Hold to call riders for help*, or an opt-in crash alert. Both reach **only Hopline
  riders within radio range** (directly or through relays); Hopline never calls emergency
  services. See the crash alert limits in LIMITS.md.
- Per-rider volume and mute (tap a rider), a voice-activation sensitivity slider, optional
  RNNoise noise reduction, a battery saver, a link-speed hint for direct links, and a summary of
  the last ride on the home screen.
- Private talk to one rider, and removing a rider from the group (the key changes for everyone
  else in range), from the rider's sheet.
- Mute from the notification or a Quick Settings tile (**Hopline mic**); in push-to-talk mode the
  notification has a Talk button. The headset play/pause button can talk or mute (experimental,
  off by default, in the ride settings).

Known limits and risks are in [LIMITS.md](LIMITS.md). Read it before relying on this on a ride.

## Build

Requirements:

| Tool | Version used |
|---|---|
| Flutter / Dart | 3.47.5 / 3.13.4 |
| JDK | 21 (`flutter config --jdk-dir` or `JAVA_HOME`) |
| Android SDK platform | 37 (compile), build-tools from Android Gradle Plugin 9.1.0 |
| Android NDK | 28.2.13676358 |
| CMake | 3.22.1 (from the SDK manager) |

```sh
flutter pub get
flutter build apk            # release APK in build/app/outputs/flutter-apk/app-release.apk
```

The release APK holds native code for three CPU types plus the ML Kit QR scanner (about 68 MB).
For phones, `flutter build apk --split-per-abi` gives one APK per CPU type; most riders need
`app-arm64-v8a-release.apk`.

The first build needs internet once: CMake downloads libopus 1.6.1 from downloads.xiph.org and
RNNoise 0.2 from its GitHub release, checks each against a pinned SHA-256 and builds them. The
RNNoise hash was taken from the first download, because Xiph publishes none for it (see
LIMITS.md). Later builds reuse `build/third_party`. Both libraries are BSD licensed; their notices
are in `assets/licenses/` and on the app's licence page (ⓘ on the home screen).

### Signing

Release builds are signed with the key named in `android/key.properties` (git-ignored):

```properties
storeFile=/absolute/path/to/hopline-release.jks
storePassword=…
keyPassword=…
keyAlias=hopline
```

Without that file (a fresh clone) release builds fall back to the debug key, so they still build
and install, but they cannot update a copy signed with the release key.

The official key's certificate SHA-256 is
`32:46:A0:BA:4C:B9:59:58:16:04:82:5C:00:71:C8:EE:C7:5D:FA:6C:D7:23:25:93:B8:79:F5:98:3E:37:23:48`;
check an APK with `apksigner verify --print-certs <apk>`. **Back up the keystore and its password.**
If either is lost, existing installs can only be replaced by uninstalling first.

### Tests

```sh
flutter analyze && flutter test                      # Dart: invite codec, status parsing, permissions, ride screen
cd android
JAVA_HOME=/usr/lib/jvm/java-21-openjdk ./gradlew :core:test   # packet codec, crypto, dedup, hop limits, mesh on simulated networks
./gradlew :app:connectedDebugAndroidTest              # Opus round trip, RNNoise speed, 48 kHz capture on a connected phone
```

Debug builds install as `app.hopline.debug`, beside the release app, so device tests never
replace a rider's signed copy. MIUI asks to confirm each USB install on the phone.

If the system `java` is newer than 21, point `JAVA_HOME` at a JDK 21 for direct Gradle runs, as above.

The `:core` module is plain Kotlin with no Android dependencies. Its mesh tests run on `SimNetwork`:
a 5-node chain, a node beyond the hop limit, lossy links, a full mesh at 20% loss, a relay dropping
and returning, replay rejection after a restart, and the clock-skew check.

## Code layout

```
lib/                         Flutter UI (Riverpod)
  core/bridge/               MethodChannel/EventChannel client and status model
  features/group/            create / join by QR, invite format
  features/ride/             ride screen, talk button, rider list, banners
  features/permissions/      runtime permissions per Android version
android/core/                pure Kotlin: transport interface + simulator, packet codec, crypto,
                             mesh router, voice gate, jitter buffer, mixer, session, rider table
android/app/src/main/
  cpp/                       libopus build (CMake) and JNI wrapper
  kotlin/app/hopline/        audio engine and routing, Nearby transport, foreground service,
                             metrics log, Flutter bridge
```

## Permissions

| Permission | Android versions | Why |
|---|---|---|
| Microphone (`RECORD_AUDIO`) | all | capture voice |
| Location (`ACCESS_COARSE/FINE_LOCATION`) | 8 – 12L (API 26–32) at ride start; any version for location sharing | Nearby needs it to scan for Bluetooth/Wi-Fi peers. Location services must also be switched on. Hopline reads your position only while *Share my location* is on, and sends it only to riders in the group. Choose **Precise**. |
| Nearby devices (`BLUETOOTH_SCAN/ADVERTISE/CONNECT`) | 12+ (API 31+) | find and connect to other riders' phones |
| Nearby Wi-Fi devices (`NEARBY_WIFI_DEVICES`) | 13+ (API 33+) | Wi-Fi links between phones |
| Notifications (`POST_NOTIFICATIONS`) | 13+ (API 33+), optional | the ride notification with Mute and Leave buttons, and help-call alerts |
| Install-time: foreground service (microphone, connected device, location), wake lock, modify audio settings, Bluetooth/Wi-Fi state | — | keep the ride running with the screen off, share location with the screen off, and route audio to a headset |

The app asks for these when you start or join a ride. If one is refused permanently, the error
offers a button to open the app's settings.

## Phone setup (do this on every phone)

1. Turn on **Bluetooth** (the app refuses to start a ride without it), **Wi-Fi** (no network needed, just the radio) and, on Android 12L or
   older, **Location**.
2. Turn on **automatic date and time**. Phones whose clocks differ by more than 5 minutes ignore
   each other (anti-replay protection). The ride screen shows an amber warning when this happens.
3. Exempt Hopline from battery optimisation (Settings → Apps → Hopline → Battery → Unrestricted).
   On Xiaomi/MIUI also enable **Autostart** and lock the app in recents; Samsung: add it to
   "Never sleeping apps".
4. Xiaomi only: to install from a computer, enable Developer options → **Install via USB**.
5. Google Play services must be installed and up to date.

## Reading the logs

Each ride writes two CSV files on the phone:

```sh
adb pull /sdcard/Android/data/app.hopline/files/logs/ ./hopline-logs
```

- `latency-<time>.csv`, every 10 s: frames sent, capture-to-send time, jitter buffer depth, audio
  output buffer, hop count of the current talker, neighbour round-trip time, and
  `estimated_mouth_to_ear_ms`. The estimate adds the measured local stages to half the round-trip
  per hop; it does not include the far phone's capture path or the Bluetooth headset's own delay.
  The last columns count received frames: `rx_played`; `rx_stalled` (filled in by Opus while the
  buffer waited for delayed audio, so the link is bursty); `rx_lost` (never arrived, rebuilt from
  the next frame's error-correction data or concealed, so the link drops packets); `rx_late`
  (arrived after their turn and dropped); `rx_skipped` (dropped to cut a long backlog); and
  `jitter_target_ms_max` (how deep the adaptive buffer got). Everything except played is
  audible loss.
- `battery-<time>.csv`, every minute: battery level and charge counter. The last row has
  `drain_pct_per_hour` for the whole ride.

To measure true mouth-to-ear latency, use a **clap test**: put two phones side by side, record both
with a third device (a video at 240 fps is best), clap next to phone A, and measure the gap between
the clap and the click from phone B's speaker. Repeat with 1, 2 and 3 relays in between.

## Three-phone test checklist

Use phones A, B and C. Run the phone setup above on all three. Record the Android version of each.

**Joining**
- [ ] A: enter a name, Create group, Start ride. The notification "Riding with …" appears.
- [ ] B and C: enter names, Join by QR, scan A's code. Within ~15 s every phone lists the other two
      as *direct*.
- [ ] A scanned code from another app (any non-Hopline QR) is rejected with a message.
- [ ] Leave on B, then rejoin with the *Rejoin* card on the home screen without scanning.

**Voice**
- [ ] Voice mode: speak on A; B and C hear it, A's button turns green ("Talking"), and A's rider tile
      shows the talking icon on B and C. Silence sends nothing (the button returns to "Mic live").
- [ ] Two people talk at once; both are heard mixed.
- [ ] Push-to-talk mode: only audio while the button is held is sent.
- [ ] Mute from the notification on a locked phone; unmute again. Add the **Hopline mic** tile to
      Quick Settings and mute/unmute from it; the notification follows.
- [ ] Push-to-talk mode on a locked phone: the notification's Talk button transmits until
      Stop talking is pressed.
- [ ] Bluetooth headset/helmet unit: connect it before and during a ride. The strip shows
      `audio: bluetooth` and audio moves to it. Disconnect it and audio returns to the speaker.

**Alerts and music**
- [ ] A sends each signal from *Send a signal*. B and C hear "A: regroup" and so on, see it on screen
      and feel a vibration. A sees "Sent …" and hears nothing back.
- [ ] Turn off *Spoken alerts* on B (ride settings): B chimes instead of speaking.
- [ ] Play music on B (Spotify, YouTube Music…) during the ride: it dips while A talks or an alert
      is spoken and comes back after. Note whether the music also moves to the helmet, gets quieter
      overall or stops: this varies by phone and headset.
- [ ] Turn on *Helmet button* on B, then press the headset's play/pause (or call) button: B mutes in
      voice mode (falling tone) and unmutes (rising tone), or talks in push-to-talk mode. Note the
      headset model either way. Start a music app afterwards: it takes the button back.

**Audio controls and battery**
- [ ] On B, tap A in the rider list: lower A's volume, then *Mute for me*. B no longer hears A, the
      tile says "muted for you", and a third talker C is still heard. A hears nothing different.
- [ ] Voice mode outdoors, at riding speed if possible: set *Voice sensitivity* so speech opens the
      mic but wind does not; note the setting and whether it held.
- [ ] Turn on *Noise reduction* on A with the engine running or in wind. B compares A's voice with
      it off and on. Repeat with a Bluetooth headset on A; if the settings say the phone cannot
      record at 48 kHz, note the phone and headset.
- [ ] One hour with *Battery saver* on A and off on B, otherwise the same: compare
      `drain_pct_per_hour` in the battery logs.
- [ ] After leaving a ride, the home screen shows *Last ride* with the riders heard; check it
      against the ride.

**Private talk and removing a rider (four phones A, B, C, D, all 0.6.0)**
- [ ] On A, tap C, *Talk only to C*. A's banner says only C hears. C hears A and sees "Talking to
      you privately"; B and D hear nothing from A. *Talk to all* returns to the group.
- [ ] Put B between A and C (A–B–C chain): private talk from A still reaches C through B.
- [ ] On A, remove D. The dialog names nobody else. Within about 10 s D's ride ends with "A rider
      removed you"; A, B and C still hear each other; A's QR now shows a new code and Rejoin
      works with it. D's old QR no longer connects.
- [ ] With D out of range, remove C: the dialog names D as cut off; afterwards D needs the new QR.
- [ ] A 0.5.0 phone in the group is named as "Hopline older than 0.6.0" in the dialog and is cut
      off by any removal.

**Location and help (outdoors)**
- [ ] Turn on *Share my location* on A and B (ride settings) and allow precise location. Once both
      have a GPS fix, each shows the other's distance and an arrow. Walk apart: the distance grows.
      Turn and face each other: the arrow points ahead.
- [ ] Lock A's screen for 5 minutes while walking: B still sees A's distance update. On Xiaomi,
      repeat with *Battery saver → No restrictions* set for Hopline and note which setting keeps
      positions updating (see LIMITS.md).
- [ ] On A: *Send a signal* → hold *Hold to call riders for help*. B hears "A needs help, … metres to
      the …", sees a red banner and a heads-up notification. A taps *I'm OK*: B hears "A is OK"
      and the banner goes.
- [ ] Turn on *Crash alert* on A, then drop A onto a cushion from about a metre and leave it still.
      Within ~15 s a 30 s countdown starts and is spoken; cancel it with *I'm OK* (screen,
      notification or helmet button). Repeat and let it run out: B gets the help call.
- [ ] Ride normally for 30 minutes with *Crash alert* on. Note any false countdowns.

**Relay (needs space)**
- [ ] Walk A and C apart until they lose each other, with B halfway. A and C should show each other
      as *2 hops* and still hear each other through B.
- [ ] B leaves the ride: within ~10 s A and C show "Rider lost" (red banner, haptic) for each other
      and for B. B rejoins: "… is back" and the relay resumes.

**Resilience**
- [ ] Lock all screens for 10 minutes while talking now and then; voice keeps working.
- [ ] Turn Bluetooth off and on again on B; it reconnects by itself.
- [ ] Set C's clock 10 minutes ahead manually: A and B show the clock warning and C drops out.
      Restore automatic time and C rejoins.

**Measurements**
- [ ] Clap test with 0, 1 and 2 relays; compare with `estimated_mouth_to_ear_ms`.
- [ ] One hour ride (or walk) with the screen off; note `drain_pct_per_hour` on each phone.
- [ ] Note the bitrate on the ride strip at the edge of range (16 → 8 kbps when loss is high).

Report the Android version, phone model and log files with any failure.
