# Media Player Application Specification

This document describes the functional behavior, subsystem requirements, and integration boundaries for a desktop media application.

It is intentionally technology-agnostic:

- The UI look-and-feel is not prescribed beyond behavioral expectations.
- Concrete library choices are out of scope; only capability requirements are described.
- Language, framework, and packaging choices are left to the implementation team.

The intended use is for an implementation team or agent to build the application in any suitable language, framework, or UI stack.

## 1. Product Summary

The application is a desktop media player focused on:

- Playing local video files with broad codec/container compatibility.
- Streaming torrents directly to playback without waiting for a full download.
- Opening and resolving media URLs, including direct media URLs, playlist URLs, and certain web pages that require extraction.
- Presenting playback inside the main application window rather than in an external player window.
- Exposing playback, torrent, subtitle, and playlist state through a responsive desktop UI.

The application is not merely a file player. It is a combined source-acquisition, media-playback, and session-management application.

## 2. Core User Workflows

The implementation must support these workflows:

1. Open one or more local media files and play them in-app.
2. Open a magnet URI, `.torrent` file, or remote `.torrent` URL and begin playback once enough metadata and data are available.
3. Open a direct HTTP(S) media URL and play it.
4. Open an HLS playlist URL and play it.
5. Open a web page URL that requires stream extraction, resolve it into a playable stream, and play it.
6. Add an external subtitle file to the current item.
7. Navigate between multiple playable items in a playlist or multi-file torrent.
8. Return from playback to a home/library screen and choose another item without restarting the app.

## 3. Input Model

The application must accept these input classes:

- Local file paths.
- Directories are not playable items and must be ignored or rejected gracefully.
- `file:` URLs.
- HTTP and HTTPS URLs.
- Magnet URIs.
- `.torrent` files from disk.
- Remote `.torrent` URLs.
- Playlist files such as `m3u` or `m3u8`.
- Subtitle files such as `srt`, `vtt`, and equivalent common sidecar formats.

The application must accept inputs through at least:

- File picker.
- Drag and drop.
- Open-by-path / open-by-URL from the application shell.
- Operating system “open with application” flow or command-line launch arguments.
- A modal or dialog where the user can paste a URL.

## 4. High-Level Architecture

The application should be decomposed into at least these logical subsystems:

1. App Shell
   Hosts windows, dialogs, menus, file open flows, drag-and-drop, packaging, lifecycle, and process management.
2. Source Acquisition Layer
   Normalizes inputs and converts them into playable items.
3. Playback Layer
   Controls one or more playback engines and exposes a uniform playback state model.
4. Media Inspection Layer
   Extracts metadata such as duration, streams, codecs, track lists, and basic format information.
5. Torrent Engine
   Resolves torrent inputs, monitors torrent status, and exposes byte-stream access for playback.
6. UI State Layer
   Presents playlist state, player state, source status, and menus to the user.

These subsystems may live in separate processes. Heavy network or peer-to-peer work should not run on the UI thread.

## 5. Source Acquisition Requirements

### 5.1 Input Normalization

All incoming items should be normalized into a common internal representation with fields equivalent to:

- `kind`
- `name`
- `path` or `uri`
- `sourceType`
- optional playback hints
- optional subtitle candidates
- optional playlist/session identifiers

The normalization layer must:

- Distinguish local files from URLs.
- Reject or ignore unsupported directory inputs.
- Preserve enough information to reopen or replay a selected item.

### 5.2 Local Media Files

Local media files must become playable items directly.

For local files:

- Playback should begin inside the main application window.
- The playback subsystem must support codecs and containers that narrow or standards-focused media stacks often fail to decode fully.
- Media probing should be attempted when available, but failure to probe must not block playback entirely.

### 5.3 Direct Media URLs

If a URL points directly to a known media resource, it should be treated as playable without page extraction.

Examples include:

- direct video file URLs
- direct audio/video stream URLs
- HLS playlist URLs

The source layer may attach request headers when required by the resolved stream.

### 5.4 Web Page Extraction

If a URL is not itself a direct media URL, the application should be able to delegate to a generic media extraction dependency that can:

- inspect a web page URL
- resolve it into one or more media formats
- choose a preferred format
- return the selected stream URL
- return any required HTTP headers
- return a user-facing title when available

Failure to extract a playable stream should produce a user-facing error instead of a crash.

### 5.5 Playlist Files

Playlist files should be accepted as inputs and expanded into one or more playable items.

At minimum, the application must preserve user-visible ordering and expose the resulting items in the playlist UI.

## 6. Torrent Requirements

Torrent support is a first-class feature, not a plugin-like afterthought.

### 6.1 Accepted Torrent Inputs

The application must support:

- magnet URIs
- `.torrent` files from disk
- remote `.torrent` URLs

### 6.2 Torrent Lifecycle

Opening a torrent should move through observable phases similar to:

- opening
- infohash known
- tracker/DHT discovery
- metadata acquisition
- ready
- downloading/streaming
- complete
- warning
- error

The UI does not need those exact words, but the user must be able to tell what the torrent engine is doing.

### 6.3 Torrent Status Telemetry

The application must expose live torrent status with fields equivalent to:

- overall torrent progress
- active file progress
- download speed
- upload speed
- peer count
- info hash or equivalent session identifier
- active file name
- current phase/message

The home screen and the in-player UI should both be able to display torrent progress while a torrent is opening or playing.

### 6.4 Streamability

A torrent item must become playable before the torrent is fully downloaded, provided the selected playback implementation can read from a partially available source.

An implementation may satisfy this by either:

- exposing torrent-backed files through a local loopback HTTP server with range support, or
- exposing an equivalent random-access byte stream API that the playback engine can consume.

### 6.5 Playable File Selection

For multi-file torrents, the application must:

- identify which files are likely playable video files
- ignore obvious non-video files
- de-prioritize samples, trailers, extras, and similarly named bonus material
- choose a sensible default video automatically
- expose the full list of playable videos so the user can switch among them

A reasonable default heuristic is:

- prefer known video extensions
- prefer longer/larger files
- de-prioritize “sample” and extras-like filenames

### 6.6 Subtitle Discovery in Torrents

The application must inspect torrent contents for subtitle sidecar files and expose them in the subtitle picker.

These sidecar subtitles should:

- appear in the UI even before the playback engine has loaded them as active subtitle tracks
- be loadable on demand
- remain selectable during playback

### 6.7 Process Isolation and Responsiveness

Torrent networking, peer management, and stream serving should run outside the UI thread.

The implementation must avoid:

- UI freezes when opening a torrent
- long pause delays during active torrent playback
- long application hangs during quit while a torrent is active

Application exit must favor prompt shutdown over perfect torrent cleanup.

## 7. Playback Requirements

### 7.1 Same-Window Playback

Playback must render inside the main application window.

Launching an external player window is not an acceptable primary behavior.

### 7.2 Playback Capability Coverage

The playback subsystem must cover these classes of media reliably:

- local files with broad codec and container support
- torrent-backed media presented before full download
- direct network media URLs
- adaptive streaming formats such as HLS

The implementation may use one playback stack or multiple internal playback paths. That choice is an implementation detail. What matters is that the user receives a single coherent in-app playback experience.

### 7.3 Playback Routing

The implementation should route each source type to the playback path best suited to it.

Required outcomes:

- local files must not depend solely on a limited standards-oriented decoding path
- torrent-backed media must play progressively without requiring full download
- direct network streams should play without unnecessary conversion when a compatible direct path exists
- fallback/transcoding behavior, if present at all, should be a recovery mechanism rather than the normal path for local or torrent playback

### 7.4 Required Playback Controls

The playback layer must provide:

- load item
- stop
- play/pause toggle
- absolute and relative seek
- current time
- duration
- mute
- volume control
- fullscreen enter/exit
- end-of-playback state
- track enumeration for audio and subtitles
- track selection for audio and subtitles
- external subtitle attachment

### 7.5 Continuous State Updates

The playback layer must provide live playback state updates while media is playing.

At minimum:

- current time and duration must update continuously
- the progress bar must update continuously
- playback state must not only refresh on pause
- track menus must reflect currently selected audio and subtitle tracks

Polling is acceptable if event callbacks are insufficient, provided the UI remains responsive.

### 7.6 Power Management

While media is actively playing, the application should prevent the operating system from sleeping the display or suspending playback unnecessarily.

This prevention must be released when playback stops or is paused for a nontrivial interval, according to platform conventions.

## 8. Playlist and Session Requirements

The application maintains an in-memory session playlist.

### 8.1 Playlist Population

The playlist should accept:

- multiple files opened together
- items expanded from playlist files
- items expanded from a torrent containing multiple playable videos

### 8.2 Playlist Behavior

The application must let the user:

- view the current playlist
- identify the active item
- switch to another item
- return to a home or chooser screen and pick a new item

When playback is driven by a native embedded player, playlist selection must still be possible through an in-app UI path.

## 9. Subtitle and Audio Track Requirements

### 9.1 Audio Tracks

If the active media contains multiple audio tracks, the application must:

- list them
- show which one is active
- allow switching among them during playback

### 9.2 Subtitle Tracks

The application must support:

- embedded subtitle tracks
- externally loaded subtitle files
- subtitle sidecars discovered inside torrent contents
- an explicit “off” state

Subtitles must remain user-selectable while playback is running.

### 9.3 External Subtitle Files

The user must be able to:

- browse for a subtitle file
- attach it to the current playback item
- optionally select it immediately

At minimum, common text subtitle formats should be supported.

## 10. UI Behavior Requirements

This specification is UI-framework agnostic, but the behavior below is required.

### 10.1 Home Screen

There must be a non-playing state or home screen that allows the user to:

- open files
- open a URL
- see current playlist entries
- see torrent acquisition status while a torrent is being prepared
- return from active playback to choose another item

### 10.2 Overlay Controls

Playback controls should behave as overlay chrome rather than reserving layout space that shrinks the video.

Required behaviors:

- the video surface should fill the available window area
- controls and title chrome should overlay on top of the video
- showing controls should not cause the video to resize
- hiding controls should not cause a relayout jump

### 10.3 Auto-Hide Chrome

During playback, the application should hide transient chrome after a short period of no interaction.

Required behavior:

- controls and titlebar chrome fade away after user inactivity
- the mouse cursor also hides when chrome hides
- any interaction reveals the chrome again
- menus or overlays should prevent auto-hide while they are open

The exact timeout is implementation-defined, but it should feel quick enough for video playback rather than general desktop browsing.

### 10.4 Timeline Behavior

The playback timeline must:

- show current progress
- permit seeking when media is seekable
- display a visible playhead/thumb even when not hovered
- show buffered/cached progress when meaningful

For torrent playback, buffered progress should reflect current-file availability rather than only the playback framework's transient buffer state.

### 10.5 Fullscreen Behavior

The application must support fullscreen mode, and:

- a dedicated control must toggle fullscreen
- pressing `Escape` must exit fullscreen
- the playback surface must remain in-app in fullscreen rather than detaching into a separate window

### 10.6 File and URL Dialogs

The open-file dialog should default to a broad media filter rather than a torrent-only filter.

The open-URL modal should comfortably handle long pasted URLs or magnet links without feeling cramped.

## 11. Error Handling

The application must fail gracefully.

Required principles:

- source resolution errors produce user-facing messages
- missing optional dependencies do not crash the application shell
- probing failures do not necessarily block playback
- extraction failures do not crash the application
- torrent failures expose a phase/error message rather than silently stalling forever

## 12. Performance and Responsiveness

The application should feel responsive under normal desktop use.

Targets:

- play/pause should feel near-immediate
- seeking should feel interactive
- quitting during torrent playback should not hang the UI
- status updates should be frequent enough for the UI to look live

Heavy work such as torrent networking, media probing, format extraction, and media preparation should not block the main UI thread.

## 13. Generic Dependency Requirements

The implementation will likely need technologies with the following capabilities.

### 13.1 Desktop App Shell

A desktop framework or toolkit that provides:

- cross-platform windows
- custom or hidden native titlebar support
- file dialogs
- drag and drop
- modal dialogs
- keyboard event handling
- fullscreen control
- process spawning or worker/utility processes
- packaging into a native desktop application

### 13.2 Broad-Codec Playback Capability

A media playback technology, or combination of technologies, that provides:

- broad container and codec support
- embeddable rendering into an application-owned window or view
- same-window fullscreen support
- programmatic play/pause/seek/volume/mute
- current time and duration access
- enumeration and selection of audio tracks
- enumeration and selection of subtitle tracks
- loading of external subtitle files
- event callbacks or pollable status snapshots

### 13.3 Streaming Media Capability

A streaming-capable media layer that provides:

- playback of direct network media URLs
- HLS or adaptive stream support, either natively or through an auxiliary library
- integration with the application's UI and control layer

### 13.4 Torrent Engine

A torrent-capable dependency that provides:

- magnet URI support
- `.torrent` file support
- tracker and DHT support
- peer discovery
- progressive download or piece availability reporting
- file listing after metadata acquisition
- access to individual files inside the torrent
- byte-range or random-access serving suitable for playback
- runtime statistics such as peers and transfer speeds

### 13.5 Media Inspection Dependency

A media inspection capability that can:

- inspect local or remote media
- report duration, streams, codecs, and related metadata

This may be an embedded library or an external tool.

### 13.6 Web Stream Extraction Dependency

An optional but important dependency that can:

- resolve certain web page URLs into playable media stream URLs
- return request headers when needed
- return a preferred format and title

### 13.7 Optional Media Preparation Dependency

An optional media-preparation capability may be used for last-resort fallback flows such as:

- extracting an audio-only fallback stream
- generating a temporary compatibility copy

This capability is optional and should not define the core architecture.

## 14. Suggested Logical Interfaces

The exact API shape is implementation-defined, but a clean design should expose contracts similar to the following.

### 14.1 Source Item

```json
{
  "kind": "file | url | stream",
  "name": "display name",
  "path": "optional local path",
  "uri": "optional URL",
  "sourceType": "local | direct-url | extracted-url | torrent | playlist-entry",
  "streamSessionId": "optional torrent session id",
  "streamIndex": 0,
  "subtitleCandidates": [
    { "name": "English", "sourceUrl": "..." }
  ]
}
```

### 14.2 Torrent Status

```json
{
  "kind": "torrent",
  "phase": "opening | metadata | ready | downloading | complete | warning | error",
  "message": "user-facing status",
  "sessionId": "opaque id",
  "name": "torrent name",
  "currentFileName": "active file",
  "progress": 0.42,
  "currentFileProgress": 0.17,
  "downloadSpeed": 123456,
  "uploadSpeed": 23456,
  "peers": 12,
  "infoHash": "optional"
}
```

### 14.3 Playback State

```json
{
  "active": true,
  "currentTime": 153.2,
  "duration": 3600.0,
  "paused": false,
  "muted": false,
  "volume": 80,
  "seekable": true,
  "fullscreen": false,
  "ended": false,
  "audioTracks": [],
  "subtitleTracks": []
}
```

## 15. Non-Goals for This Specification

The following are not required by this document unless separately specified:

- exact UI styling
- branding and visual identity details
- specific icons or artwork
- casting features
- proprietary streaming protocols outside standard URL and torrent flows
- user accounts, cloud sync, analytics, or ad systems

## 16. Implementation Guidance

When implementing this specification:

- treat this document as a behavioral specification only
- define internal APIs around the subsystem boundaries described above
- select dependencies based on capability and operational fit
- validate the implementation through runtime behavior and user workflows
- keep UI and engine layers loosely coupled so the application can be implemented in different stacks

An implementation that satisfies this specification should be portable across different languages and UI technologies without changing the product requirements.
