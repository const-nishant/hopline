# Known limits and risks

## Range, latency and capacity
- **Nearby Connections decides the radio.** `P2P_CLUSTER` starts on Bluetooth and may move to
  Wi-Fi. Bluetooth Classic range on a moving bike is often 10–30 m. Plan on riders staying close,
  with relays filling the gaps.
- **About 3–4 links per phone.** Hopline caps direct links at 4. Larger groups depend on relaying.
- **Latency grows with hops.** Each hop adds radio delay: the first two-phone test over Bluetooth
  measured 115–190 ms round trips, so roughly 60–100 ms one way. The listener's jitter buffer
  adds 60 ms on a steady link and adapts up to 200 ms on a bursty one (the spec asked for
  60–100 ms; Bluetooth hiccups needed more to stop gaps). Four hops can exceed 500 ms. Use the
  clap test in the README to measure it.
- **Hop limit 4.** A rider more than 4 relays away from a speaker does not hear them.
- **At most 3 talkers are mixed** at once; a fourth waits until one stops.
- **No RSSI.** Nearby does not expose signal strength, so the signal bars show how many recent
  heartbeats arrived, and the round-trip time is shown only for direct links.
- **"Fast/medium/slow link" is Nearby's bandwidth rating**, not signal strength. It mostly says
  whether a direct link runs over Wi-Fi (fast) or Bluetooth (slow), and only appears once Nearby
  has rated the link; many links are never rated.

## Audio
- **Bluetooth headsets use SCO/LE audio voice profiles** (8–16 kHz). Some helmet units run their
  own intercom and may refuse the phone's call audio while it is active.
- **Voice activation is unreliable in wind.** Push-to-talk is the safer default on the road.
- **Playback runs at 48 kHz, capture at 16 kHz.** Decoding straight to the speaker's native rate
  lets Android use its low-latency output path (confirmed on the Redmi Note 7S). The voice itself
  is still 16 kHz wideband, so it does not sound any brighter.
- **Noise reduction (RNNoise) costs CPU and is off by default.** It needs 48 kHz capture. On the
  Redmi Note 7S the capture thread went from about 9% to about 35% of one small CPU core while the
  mic was live (it is skipped while muted or while push-to-talk is not held). It has been tested
  with the phone's own microphone only: with a Bluetooth headset the audio reaches it as 8–16 kHz
  call audio, and whether that capture opens at 48 kHz on every phone is untested (if it does not,
  Hopline falls back to 16 kHz without noise reduction and says so in the settings). Its effect on
  real wind noise has not been measured on a ride.
- **RNNoise is pinned by trust on first use.** Xiph publishes no checksum for the RNNoise 0.2
  tarball, so the SHA-256 in the build was taken from the first download. The 0.2 release also
  omits a header (`os_support.h`) its ARM code needs; Hopline supplies a two-macro stand-in that
  matches the later upstream fix.
- **Voice sensitivity is one setting for all conditions.** The slider moves how far above the
  learned background noise speech must be (6–18 dB), and the quietest level that can count as
  speech with it (−56 to −44 dBFS), so it still works when noise reduction leaves near-silence. Too sensitive and wind opens the mic; too
  strict and quiet speech is clipped. Push-to-talk avoids both.
- **Per-rider volume lasts for one ride**, and resets if that rider's phone has to pick a new
  rider id (a rare id clash). It changes only what you hear.
- **Battery saver** forces 8 kbps voice, measures neighbour round trips every 10 s instead of 2 s,
  and slows GPS to every 10 s and the compass to about 5 readings a second. Heartbeats keep their
  2 s pace so other riders' signal bars and lost alerts are unaffected. How much battery it saves
  has not been measured.
- **The ride summary is local.** It counts what this phone heard and sent; audio quality is the
  share of received frames that played without being concealed or dropped.
- **Spoken alerts use the phone's text-to-speech engine** with an English voice. Phones without an
  engine or an English voice chime instead. Alerts can overlap a rider who is talking.
- **Music ducking depends on the other app.** Hopline asks Android for transient "may duck" focus
  while voices or alerts play. Most music apps dip; some pause instead. In call mode some phones
  also route music to the earpiece or helmet at call volume.
- **The helmet button is experimental.** It is a media session, so it only works while Hopline was
  the last app to play media (it plays a moment of silence to claim this when switched on). A music
  app started later takes the button over. Many helmet units send their button as a call-answer
  command over the hands-free profile while the intercom is on; that never reaches the app. Tested
  only with an injected key on the Redmi Note 7S, not a real helmet unit.
- **Mouth-to-ear latency in the logs is an estimate**: local stages measured, radio delay taken as
  half the round trip per hop. It omits the speaker's capture path and headset delay.

## Location and help calls
- **Help calls reach only riders in range.** A help call (manual or from the crash alert) goes to
  Hopline phones within Bluetooth/Wi-Fi range, directly or through other riders' phones. It never
  calls emergency services or anyone outside the ride. A rider who crashes alone and out of range
  reaches **no one**. The call repeats every 10 s, so riders who come back into range still get it.
  It is a helper, not emergency help.
- **The crash alert is untested on real crashes.** It looks for a hit above 4 g followed by about
  10 s of near-stillness, then counts down 30 s. These limits are educated guesses: a dropped phone
  can set it off, and a real crash might not (for example if the phone keeps moving in a sliding
  bag, or the impact is cushioned). It is off by default.
- **Positions are shared with everyone holding the group QR**, every 2 s while sharing is on, and
  are as accurate as the phone's GPS (often 5–20 m; worse in cities and tunnels). Positions older
  than 30 s are not used; a rider's last position stays visible (greyed after a minute).
- **Direction arrows are approximate.** While moving faster than about 10 km/h the arrow follows
  the GPS course; when slower it uses the compass, which a motorcycle's engine and frame can throw
  off by tens of degrees. With no heading at all, a compass point (e.g. "NE") is shown instead.
- **Xiaomi/MIUI may stop GPS while the screen is off.** On a Redmi Note 7S (Android 10), MIUI
  removed Hopline's GPS request about a minute after the screen locked and restored it when the
  screen woke, even though the request ran under a location foreground service; adding Hopline to
  Android's battery whitelist did not prevent it. This was seen indoors without a GPS fix; whether
  MIUI does the same while fixes are arriving, or when MIUI's own *Battery saver → No restrictions*
  is set for Hopline, is untested. Riders then see that phone's position go stale (greyed after a
  minute). Voice and help calls are not affected. Other OEM battery managers may behave similarly.
- **Location needs Precise permission and Location switched on.** Hopline uses the phone's GPS
  directly, not Google's location service, so a first fix can take a minute outdoors.

## Platform
- **Requires Google Play services** (Nearby Connections). Phones without it cannot join.
- **Wi-Fi Aware and BLE Coded PHY are only detected** and shown on the home screen. They are not
  used as transports yet.
- **Aggressive battery managers** (Xiaomi, Samsung, Huawei, Oppo and others) can kill the ride
  service when the screen is off unless the app is exempted. The service does not restart itself
  after being killed. Android 14+ does not allow a background restart of a microphone service.
- **Tested hardware:** one Redmi Note 7S on Android 10, single phone only (service, audio
  pipeline, Opus round trip, UI) and with Bluetooth off, so the radio path was not exercised. Other Android versions were checked against the SDK's API
  levels and permission rules but not run. Multi-phone behaviour has only been tested in the
  simulator.
- **Android 12/12L: choose "Precise" location.** If a rider grants only approximate location, the
  app still starts (Bluetooth discovery uses the Nearby devices permission there), but Nearby may
  be unable to use Wi-Fi links. This was read from the permission rules, not tested.
- **Android 17 target behaviour is not opted in** (targetSdk 36). Moving to targetSdk 37 will need
  the new local-network permission to be checked against Nearby's Wi-Fi paths.
- **Release signing key is a single file.** Losing the keystore or its password means riders must
  uninstall and reinstall to get updates. Keep an offline backup.

- **Every phone in a group must run the same protocol.** 0.2.0 changed the packet format, so it
  cannot talk to 0.1.x. The ride screen shows a warning when it hears a phone on another version.
  From 0.2.0 on, new message types and heartbeat fields are skipped by older phones instead of
  breaking them, but a change to the packet header itself will again need every phone updated.

## Security
- **The QR code is the key.** Anyone who sees or photographs it can listen and talk until a rider
  removes them (which changes the key) or the group is replaced. Group voice has no forward
  secrecy: a recording can be opened by anyone who later gets that key.
- **Removing a rider reaches only riders in range.** The new key goes to every rider this phone
  currently hears who runs 0.6.0 or later, up to 16. Riders out of range at that moment, and phones
  on 0.5.0 or older, are locked out without warning on their side and need the new QR (the ride
  screen shows it). The remover's confirmation names the riders it knows will be cut off. A
  phone that is cut off also stops relaying for the others, which can split a chain.
- **Any rider can remove any rider.** There is no group leader. If two riders change the key at the
  same time, the change from the lower rider id wins on every phone and the other is reissued.
  This works against a rider running the normal app; a rider with a modified app who holds the
  key could announce someone else's public key or fight a removal. Private talk and removal
  protect against outsiders and removed riders, not against such an insider.
- **Private talk is end-to-end only between the two phones.** It uses per-ride P-256 keys that
  never leave memory, so a recording cannot be opened later even with the QR. Other riders still
  see that you are sending (and how much), just not what. Nothing is sent until the other
  rider's key has arrived (up to one heartbeat, 2 s).
- **The group key is stored unencrypted** in the app's private storage for one-tap rejoin
  ("Forget" on the home screen deletes it).
- **Group sessions can be linked.** The 8-byte group tag is advertised over the air so phones can
  find each other; someone recording the radio can tell when the same group meets again, though
  not what is said.
- **Hop counts are not authenticated** (relays must change them). A group member on the path can
  shorten how far a packet travels; an outsider cannot.
- **Clocks must agree within ±5 minutes.** Control messages carry a timestamp to stop replays from
  an earlier ride. A phone with a badly wrong clock is ignored (the ride screen shows a warning).
- **Replay at join.** When a phone first hears a rider, frames up to 64 sequence numbers old can be
  accepted once; after that the replay window is strict.
- **Voice from a new rider can be lost for up to 2 s** until their first heartbeat announces the
  key epoch.
- **Sender-id collisions** (two phones picking the same random 16-bit id: about 1 in 11,000
  rides for a group of 4, 1 in 1,500 for 10) are detected and the phone picks a new id, showing
  a short-lived duplicate rider.
- **Rider distance** shows the hop count of the first copy of a heartbeat to arrive, which is
  usually but not always the shortest path.
