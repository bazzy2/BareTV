# BareTV

**A clean, ad-free, 60fps Android TV & Google TV launcher that privately learns your daily routine on-device.**

![BareTV Preview](docs/preview.svg)

---

## Why BareTV?

Stock Android TV home screens are bloated with ads, sponsored rows, and background telemetry. **BareTV** strips everything back to the essentials — a calm, spacious, 60fps interface with an on-device habit engine that adapts to how you actually watch TV.

### Key Features

- **100% On-Device Habit & Transition Engine (`HabitEngine`):**
  - Privately learns which app you open most during **Morning, Afternoon, Evening, and Night**.
  - Learns directed app-to-app transitions (Markov chain — e.g., exiting a streaming app at night and switching to YouTube) and offers a calm, one-click transition prompt (at most once per time slot, never intrusive).
  - **Zero cloud, zero telemetry, zero accounts.** All habit data stays strictly on your device and can be reset in one click.
- **Minimalist 16:9 Squircle UI:**
  - True mathematical superellipse (`|x/a|^n + |y/b|^n = 1`) 16:9 cards — no gray glass clutter, no thick borders.
  - Resolution-independent vector banners for popular streaming apps + crisp high-res fallback icons.
  - Dynamic 500ms ambient background crossfade derived from the focused app's dominant color.
  - Physics-based `SpringAnimation` focus with subtle specular lighting and soft depth shadows.
- **Cinematic Welcome & Transition Flows:**
  - Pure black greeting on TV wake/boot with gently drifting white micro-particles and synthesized organic ambient & water-glide audio cues (can be toggled on/off in Preferences).
- **Automatic Zero-Login YouTube Channel Discovery (`YouTubeMediaListener`):**
  - Uses Android's `MediaSessionManager` on-device (no Google sign-in, no API key) to learn which YouTube channels you watch most and automatically tracks their regular (non-Shorts) uploads with local Watched/Unwatched state.
  - Also supports manually adding any YouTube `@handle` in Preferences.
- **Bilingual (EN / TR):** Automatically adapts to English or Turkish system language.

---

## Installation (ADB)

1. Download the latest `BareTV-v1.0.0.apk` from [Releases](https://github.com/bazzy2/BareTV/releases).
2. Enable **Developer Options → USB / Network Debugging** on your Android TV device.
3. Install via ADB:

```bash
adb connect <TV_IP>:5555
adb install -r BareTV-v1.0.0.apk
```

4. *(Optional)* Set BareTV as your default Home launcher without uninstalling your stock launcher:

```bash
adb shell cmd package set-home-activity com.bazzy.baretv/.MainActivity
```

To revert at any time:
```bash
adb shell cmd package set-home-activity <your.previous.launcher/.MainActivity>
```

---

## Privacy

BareTV requests `INTERNET` solely to fetch public YouTube RSS feeds if you manually add channels in Preferences. Your app launch counts, transition habits, name, and watch history are stored exclusively in local `SharedPreferences` and are never sent anywhere.

## License

MIT License — © 2026 [Barış Kıymetli](https://bariskiymetli.com)
