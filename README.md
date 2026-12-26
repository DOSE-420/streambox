# StreamBox Audio

Stream your Windows PC's audio to an Android phone over Wi-Fi.

```
Windows PC                                   Android phone
 WASAPI loopback ─ Opus (10 ms) ─ UDP ───────▶ jitter buffer ─ Opus decode ─ AudioTrack
 tray app  ◀──── TCP control (hello, ping) ───▶ foreground service (screen off OK)
 broadcast beacon ───────────────────────────▶ device list (auto discovery)
```

## Get the apps (pick one)

**A. No installs: let GitHub build them for you (about 5 minutes)**
1. Create a free GitHub account and a new empty repository.
2. Upload the contents of this folder: on the repository page click **Add file > Upload files** and drag everything in
   (the project is only 39 files, under GitHub's 100-file limit per upload). If the hidden `.github` folder did not come along,
   click **Add file > Create new file**, type `.github/workflows/build.yml` as the name and paste in the contents of that file.
   Prefer not to use the browser? Install GitHub Desktop, add this folder as a repository, and Publish: it has no file limit.
3. Open the repository's **Actions** tab, then the latest **Build StreamBox Audio** run.
4. Download the two files under **Artifacts**: `StreamBoxAudio.apk` (phone) and `StreamBoxAudio.exe` (PC).
   Re-run any time with **Run workflow**. Tag a version like `v1.0` to get them on the Releases page.

**B. Build on your own PC**
- Windows exe: install the .NET 8 SDK, double-click `build-windows.bat` -> `dist\StreamBoxAudio.exe`
- Android apk: open the `android` folder in Android Studio and press Run, or run `build-android.bat`
  (needs JDK 17 + Android SDK) -> `dist\StreamBoxAudio.apk`

**Install:** copy `StreamBoxAudio.apk` to your phone and open it (allow "install unknown apps" when asked).
Run `StreamBoxAudio.exe` on the PC (allow it through Windows Firewall), open the phone app, tap your PC.
Windows may show a SmartScreen warning because the exe is unsigned: More info -> Run anyway.

---

## Developing: Windows app (`windows/`)

Requirements: Windows 10/11, [.NET 8 SDK](https://dotnet.microsoft.com/download).

```
cd windows
dotnet run                                   # try it
dotnet publish -c Release -r win-x64 --self-contained false   # build the exe
```

- Allow it through Windows Firewall when prompted (TCP 5005, UDP 5003 in, UDP out).
- It lives in the system tray. Closing the window keeps it running; use the tray menu to exit.
- Options: name shown on the phone, audio quality (96 / 128 / 192 kbps), start with Windows.

## Developing: Android app (`android/`)

Requirements: Android Studio (Koala or newer), phone with Android 8.0+.

1. Android Studio → **Open** → select the `android` folder, let Gradle sync.
2. Run on your phone (USB debugging) or **Build → Build APK(s)**.
3. Open the app, allow notifications, tap your PC in the list.

The phone and PC must be on the same Wi-Fi. If the PC isn't listed (guest Wi-Fi or a router that
blocks broadcast), type the PC's IP address (shown in the Windows app) and tap Connect.

## Latency and quality

| What | How |
|---|---|
| Capture | Event-driven WASAPI loopback, 20 ms buffer, data delivered every ~10 ms (stock loopback polls every ~50 ms) |
| Priority | Pro-Audio thread scheduling, above-normal process priority, no Windows power throttling in the tray |
| Codec | Opus CELT low-delay, 10 ms frames, complexity 10, up to **256 kbps** (near-transparent). **Lossless** mode sends raw 16-bit PCM |
| Receive buffer | Measures Wi-Fi jitter continuously and runs the smallest buffer that stays glitch-free (10 ms floor in "Lowest latency") |
| Playback | AudioTrack in low-latency mode, hardware-burst-sized buffer that grows only if the phone reports underruns |
| Wi-Fi | Low-latency and high-performance Wi-Fi locks (no radio power saving) |
| Catch-up | After a Wi-Fi stall, the excess buffer is skipped so lag never accumulates |

Realistic end-to-end delay: **about 30-60 ms** on a good 5 GHz network (PC on Ethernet is best). That is about as low as
Wi-Fi audio gets; zero is physically impossible. Bluetooth headphones on the phone add 100-200 ms on their own, so use wired
or USB-C headphones, or the phone speaker.

Watching video on the PC? 30-60 ms is slightly noticeable. Most players (VLC, mpv) let you advance audio by ~40 ms to compensate.

Sample rate (selectable on the phone and in the Windows app): **48 kHz** (default, lowest delay), **44.1 kHz** (CD),
**96 kHz** (hi-res), **24 kHz** and **16 kHz** (low bandwidth). Opus carries 48/24/16 kHz; 44.1 and 96 kHz are always sent lossless
(1.4 and 3.1 Mbps). Most phones run at 48 kHz natively, so other rates may be converted by Android and add a little delay.
Quality and sample rate chosen in the phone app override the Windows app; "Auto" follows the Windows app. Changing either while
streaming reconnects automatically.

Quality choices (Windows app): Maximum Opus 256 kbps (default, recommended: transparent and hides packet loss),
High 192, Standard 128, or Lossless (1.5 Mbps, needs strong 5 GHz Wi-Fi; a lost packet is a tiny dropout since PCM can't be concealed).

Latency setting on the phone: **Lowest** (default, adaptive), **Low**, **Balanced**, **Stable** (for weak Wi-Fi).

## Other features

- Auto discovery (UDP broadcast) plus manual IP entry
- Modern dark UI with vector icons and an animated equalizer on both phone and PC
- Foreground service + wake lock: plays with the screen off; notification with Disconnect
- Volume slider and hardware volume keys; mutes/ducks for calls
- Reconnects automatically (dead link detected in 6 s, retry every 2 s)
- PC capture restarts itself when you change the default speakers

## Tips

- Phone on 5 GHz Wi-Fi, close to the router; PC on Ethernet.
- Hearing crackles? Set phone Latency to Low or Balanced, or Windows quality to Opus.
- The "Buffer / lost / glitches" line in the app shows what the receiver is doing.

## Limits of this version

- No encryption or pairing: anyone on your LAN can connect to the PC. Use it on networks you trust.
- One phone at a time; a new connection replaces the old one.
- Not tested on real hardware. The Android code was compile-checked against the Android API and the jitter buffer
  was unit-tested; the Windows code has not been compiled, so the first CI run may report a small error to fix.
- The Opus codec is the pure-Java/C# Concentus library (vendored under `android/app/src/main/java/org/concentus`, merged into a few files,
  BSD license, see `LICENSE-Concentus.txt`). Swap in native libopus later if you want lower CPU use.

## Protocol (for hacking)

- Discovery: UDP broadcast to port 5003: `STREAMBOX1|<name>|<controlPort>`
- Control: TCP 5005, lines: phone `HELLO|<udpPort>|<deviceName>|<kbps or -1>|<rate or 0>`, PC `OK|<pcName>|<opus or pcm>|<packetSamples>|<sampleRate>`, both `PING` every 2 s
- Audio: UDP to the phone's port: `[uint32 LE sequence][payload]`; payload is an Opus packet (480 samples) or raw PCM16 (240 samples)
