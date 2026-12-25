# ForeverCast

Lightweight universal DLNA / UPnP casting Android application written in **Kotlin** and **Jetpack Compose**, specifically designed for the **Forever Premium X** satellite receiver with **MPEG-TS (`video/mp2t`)** streaming as its highest priority.

## Features Implemented

### 1. DLNA Receiver Discovery (`dlna/`)
- **SSDP multicast discovery** (`239.255.255.250:1900`) with `WifiManager.MulticastLock`, sending repeated `M-SEARCH` bursts for `MediaRenderer:1`, `AVTransport:1`, `dial:1`, and `ssdp:all`.
- **UPnP XML parser** (`UpnpXmlParser`) — XXE-safe pure-JVM parser supporting nested `<deviceList>/<device>` nodes, `URLBase` resolution, `AVTransport`, `RenderingControl`, and `ConnectionManager` endpoints.
- Displays receiver **friendly name**, **IP address**, **model**, **Forever / STB match badge**, **MPEG-TS advertised badge**, and **DIAL badge** when present.
- **Manual IP / description URL fallback** probing common satellite-receiver UPnP ports if your router blocks multicast.
- **Live connection check**, easy **Connect / Disconnect**, saved receiver persistence, and **auto-reconnect** via `ConnectivityManager.NetworkCallback` (tries saved description URL first, then SSDP lookup by UDN if DHCP IP changes).

### 2. MPEG-TS Priority Engine (`streaming/`)
- **Hard M3U8 guard**: `DlnaControlClient.setAvTransportUri()` explicitly blocks sending `.m3u8` / `mpegurl` playlists directly to the receiver.
- **Direct MPEG-TS streaming**: Local `.ts` / `.m2ts` / `.mts` files and remote `.ts` URLs are served as `video/mp2t` with HTTP `Range` (`206 Partial Content`), `Accept-Ranges: bytes`, `transferMode.dlna.org: Streaming`, and `contentFeatures.dlna.org` DLNA headers.
- **HTTPS-to-HTTP LAN proxy**: Older receiver firmwares often fail on modern TLS/SNI — remote HTTPS streams are proxied cleanly over plain local HTTP (`http://<phone-ip>:<port>/stream/<token>.ts`).
- **HLS → Continuous MPEG-TS Remuxer** (`HlsPlaylistParser` + `HlsToMpegTsRemuxer`):
  - Parses master playlists (`#EXT-X-STREAM-INF`) and exposes a **real quality selection UI** sorted by H.264/AAC compatibility, resolution, and bitrate.
  - Handles VOD (`#EXT-X-ENDLIST`) and live sliding-window media playlists continuously.
  - Strips leading ID3v2 / garbage bytes and verifies 188-byte `0x47` MPEG-TS sync alignment per segment.
  - Explicitly rejects **encrypted / DRM HLS** (`#EXT-X-KEY` with method ≠ `NONE`) and **fMP4 / CMAF HLS** (`#EXT-X-MAP`, `.m4s`) with clear errors — no DRM bypass.
- **Local MP4 → MPEG-TS Remuxer** (`Mp4ToMpegTsRemuxer`):
  - Lightweight pure-Kotlin ISO-BMFF remuxer (zero native FFmpeg bloat) for H.264 (`avc1`/`avc3`) + AAC (`mp4a`).
  - Emits valid 188-byte MPEG-TS packets with PAT (`0x0000`), PMT (`0x1000`), exact MPEG-2 CRC32, Annex-B AUD/SPS/PPS H.264 PES (`0x0100`), PCR, and ADTS-wrapped AAC PES (`0x0101`).
  - Optional Direct MP4 fallback mode when needed; unsupported containers (`MKV`, `WebM`, `AVI`, `FLV`) and non-H.264 video codecs report clear errors.
- **Foreground service** (`StreamingService`) acquires a `WifiLock` and `PARTIAL_WAKE_LOCK` only while actively casting so streams survive screen-off.
- **Raw HTTP response** (`Connection: close` without chunked transfer framing) for live/remuxed TS streams to avoid chunked-encoding bugs common in embedded STB HTTP clients.

### 3. Playback Controls
- Full **Play**, **Pause**, **Stop**, and **Seek** (`REL_TIME` / `HH:MM:SS` for seekable streams).
- Live polling of `GetTransportInfo` and `GetPositionInfo` every 1.5s while connected.
- Optional **Volume** and **Mute** control when the receiver exposes `RenderingControl`.
- Clear, human-readable UPnP/DLNA fault code mapping (e.g., 701, 704, 710, 711, 714, 716).
- In-app **AndroidX Media3 / ExoPlayer preview** on the Cast Videos tab for quick stream verification before casting.

### 4. YouTube Support (`youtube/`)
- Dedicated **YouTube** tab with URL / 11-character ID parser (`watch?v=`, `youtu.be/`, `shorts/`, `live/`, `embed/`).
- One-tap launch in the **official YouTube app** (or browser fallback).
- Integrated **official Google Cast SDK** (`CastOptionsProvider` with Default Media Receiver App ID `CC1AD845` + `MediaRouteButton`).
- Real **DIAL `/YouTube` capability probe** (`DialChecker`) against the connected DLNA receiver's `Application-URL` (if advertised).
- **No DRM bypass, no stream scraping, and no simulated casting.**

## Tech Stack
- Kotlin `2.0.21`
- Android Jetpack Compose (Material 3 dark theme, BOM `2024.12.01`)
- AndroidX Media3 / ExoPlayer `1.5.1` (`exoplayer`, `exoplayer-hls`, `ui`)
- Official Google Cast SDK (`play-services-cast-framework` `22.0.0`, `mediarouter` `1.7.0`)
- Pure-Kotlin SSDP, UPnP/SOAP 1.1, HTTP/1.1 streaming server, HLS remuxer, and H.264/AAC MP4→MPEG-TS remuxer
- `minSdk 24` (Android 7.0+) • `targetSdk 35` • `compileSdk 35`

## Build & Test

Open `/home/antigravity/ForeverCast` in **Android Studio**, or run from the command line:

```bash
./gradlew testDebugUnitTest assembleDebug
```

### Verification Summary
- **Debug APK**: `app/build/outputs/apk/debug/app-debug.apk` (23 MB)
- **SHA-256**: `4d9feacd3424a2327bedd1037fb559328242ec35934f20b5f6c855413ce2b02e`
- **Unit Tests (`./gradlew testDebugUnitTest`)**: **17 / 17 passed** (0 failures, 0 skipped)
  - `UpnpXmlParserTest` (5 tests)
  - `HlsPlaylistParserTest` (4 tests)
  - `MpegTsAnalyzerTest` (4 tests)
  - `Mp4ToMpegTsRemuxerTest` (1 test — verifies valid synthetic H.264/AAC MP4 → 188-byte MPEG-TS with valid PAT/PMT CRCs, Annex-B AUD, and ADTS sync)
  - `LocalMediaServerTest` (1 test — verifies `/health`, `video/mp2t`, DLNA headers, `206 Partial Content`, `HEAD`, `404`)
  - `YouTubeUrlParserTest` (2 tests)

## Installation Instructions

### Option 1: Install via ADB (recommended)
1. Enable **Developer Options** and **USB Debugging** on your Android phone.
2. Connect your phone via USB and verify it appears with `adb devices`.
3. Install the debug APK:
   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

### Option 2: Sideload directly on Android
1. Copy `app/build/outputs/apk/debug/app-debug.apk` to your phone (USB transfer, Drive, etc.).
2. Tap the APK file in your phone's file manager.
3. Allow **Install unknown apps** for the file manager if prompted, then tap **Install**.

## First-Time Testing Checklist (Forever Premium X)
1. Connect both your **Android phone** and **Forever Premium X** to the **same Wi-Fi network** (avoid guest Wi-Fi / AP isolation).
2. Enable **DLNA / DMR** in the Forever Premium X network/media settings.
3. Open **ForeverCast** → **Receivers** tab → tap **Scan** (or use **IP** to probe your receiver's IP directly).
4. Tap **Connect** and confirm the status shows **Connected** (and whether `video/mp2t` was advertised).
5. Go to **Cast** tab:
   - First test a **local `.ts` file** (direct `video/mp2t` with Seek).
   - Next test a **local H.264/AAC `.mp4` file** with **MP4 → MPEG-TS Remux** selected.
   - Then test an **unencrypted HLS `.m3u8` URL** containing MPEG-TS segments (pick a quality variant if multiple are listed).
6. Use the **Home** tab **Playback Controls** to verify **Play**, **Pause**, **Stop**, and **Seek** (seek applies to direct seekable `.ts` / `.mp4` streams).
7. On the **YouTube** tab, check whether your receiver advertises DIAL (`Check Receiver DIAL Support`) or use the official **Cast** button if a Google Cast TV/Chromecast is on the same Wi-Fi.

## Known Limitations
- **Physical receiver validation**: Automated verification in this environment covers compilation, APK packaging, and JVM unit/HTTP integration tests. End-to-end SSDP and hardware decoder playback must be tested on your physical Wi-Fi network with the Forever Premium X receiver.
- **No DRM bypass**: Encrypted HLS streams (`AES-128` / `SAMPLE-AES`) and YouTube protected streams cannot be extracted or sent via DLNA.
- **Seek on live remuxed streams**: Live HLS and on-the-fly MP4→MPEG-TS remuxing stream sequentially with `DLNA.ORG_OP=00`; receiver-side seeking works best on direct seekable `.ts` (or direct `.mp4` fallback) files.
- **MP4 remux codec scope**: Pure-Kotlin remuxing supports standard (non-fragmented) H.264 (`avc1`/`avc3`) + AAC (`mp4a`) MP4 files. HEVC/VP9/AV1/MKV/AVI/FLV are rejected honestly with a clear error.
