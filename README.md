# Cameraderie

**See. Shoot. Save.**

Cameraderie is a brand-agnostic Android media workspace for organizing footage from different cameras around one project. It was separated from **OpenGrip** as a standalone app.

- Work with media from cameras, memory cards, and phone storage through Android’s file picker.
- Keep filenames, capture information, and checksums in an offline library.
- Edit and export separate files on your phone. Share them through Android when you choose.

## Project and shoot workflow

A project brings together the material for one production. Shoots group that material by day, location, or sequence. In **Himalayan Diaries**, **Day 1 · Departure** and **Day 2 · Mountain pass** can each contain Sony photos, DJI footage, Insta360 clips, audio, ride tracks, and notes.

The project workspace is the product goal. It builds on verified imports and the offline library so the same originals can be reviewed, organized, edited, and exported by shoot. [Target workflow and acceptance checks](docs/WORKFLOW.md)

## Features

- [Projects and shoots](docs/USAGE.md#organize-a-project) with ordered shoots, notes, and references to verified Library files.
- [Verified project and shoot backups](docs/USAGE.md#back-up-a-project-or-shoot) with restore from a portable ZIP.
- [Camera connections](docs/COMPATIBILITY.md) for discovery, live view, shooting controls, media browsing, and proxy playback where the adapter supports them.
- [Verified imports](docs/USAGE.md#import-files) to the phone album or a selected folder, with duplicate detection and resumable camera downloads where supported.
- [Trim from Camera Gallery](docs/USAGE.md#start-a-trim-in-camera-gallery) using a supported proxy. Save the draft, download the verified original, and finish the export in the editor.
- [Video editing](docs/USAGE.md#edit-a-video) with in-preview crop, filmstrip trimming, full-resolution frame extraction, `.cube` LUTs, and AVC or 10-bit HEVC export.
- [Resolve interchange](docs/USAGE.md#send-selected-project-takes) for selected project cuts with editable timelines, proxies, LUTs, ride alignment, and source checksums.
- [Ride telemetry](docs/USAGE.md#attach-ride-telemetry) from GPX, CSV, or JSON, aligned by capture time with an adjustable offset and highlight markers.
- [Library relinking](docs/USAGE.md#relink-an-existing-library) for existing files, verified receipts, and eligible download queue entries.

## Prerequisites

Cameraderie requires Android 12 (API 31) or later. File and memory card imports use Android’s storage picker.

Any camera that implements a protocol supported by Cameraderie should work with the corresponding adapter if it meets the adapter’s model and firmware requirements. Available features depend on the commands the camera exposes. [Camera compatibility](docs/COMPATIBILITY.md)

## Camera models

| Camera models | Connection to try | Cameraderie status |
| --- | --- | --- |
| DJI Osmo Action 6 | Bluetooth and local Wi-Fi | Shooting controls, gallery browsing, proxy playback, verified imports, and download resume tested on Galaxy S24 FE. |
| DJI Osmo Action 5 Pro, Action 4, Osmo 360 | DJI R SDK over Bluetooth and USB file transfer where offered | Candidates for model-by-model testing. |
| DJI Osmo Action 3, Osmo Nano | USB file transfer | Candidates for wired transfer testing. |
| Sony α7 III (ILCE-7M3) | USB PC Remote, Sony Wi-Fi media transfer, and USB MTP | USB live view, autofocus, recording start and stop, Wi-Fi JPEG and video proxy imports, and USB MTP 4K video import tested on Galaxy S24 FE. |
| Sony a6400 (ILCE-6400) | Sony media transfer over local Wi-Fi and USB MTP | Wi-Fi QR pairing, saved reconnect, catalogue browsing, and Original, 2M, and VGA JPEG imports tested on Galaxy S24 FE. USB tests pending. |
| Sony a6100 (ILCE-6100), a6600 (ILCE-6600) | Sony media transfer over local Wi-Fi and USB MTP | Candidates for the same media adapter and the general USB path. |
| Nikon Z6III, Z8 | USB MTP/PTP | Candidates for the general USB path. |
| Fujifilm X-T5, Canon EOS R50 | USB PTP or the camera’s photo transfer mode | Candidates for wired transfer testing. |
| GoPro HERO12 Black, HERO13 Black | Open GoPro over Bluetooth and HTTP | Candidates for a separate adapter. |
| Insta360 X4 | Android’s file picker | Import of a native INSV verified on Android 12. Physical USB and card-reader checks are pending. |
| Insta360 X5 | USB file transfer | Candidate for the same storage import workflow. |
| Other cameras | USB PTP/MTP, USB storage, or a memory card | Use the connection mode exposed by the camera and supported by the phone. |

The USB adapter discovers standard PTP/MTP interfaces across camera brands. Wireless browsing and shooting controls depend on each camera’s protocol and capabilities. [Protocol analysis and hardware verification](docs/COMPATIBILITY.md)

## Tested

- **Android.** 55 native checks passed on an Android 12 emulator. The earlier Galaxy S24 FE build passed 39 native checks.
- **Build.** 623 JVM tests passed, and debug and Android test APKs assembled. Release assembly and lint results are in the build record. [Build verification](docs/BUILD.md#verification)
- **Sony α7 III.** On a Galaxy S24 FE running Android 17, Cameraderie connected by Wi-Fi QR, browsed 789 entries, and reconnected from its saved camera entry. Original, 2M, and VGA JPEG imports and a 720p video proxy passed independent saved-file checksum checks over Wi-Fi. USB PC Remote displayed live view and verified autofocus, recording start and stop, and the gallery lock during recording. USB MTP imported a 4K MP4 with the original filename, capture date, and verified checksum. [Hardware test details](docs/COMPATIBILITY.md#sony-α7-iii-hardware-test)

- **Galaxy trim and export.** The same Action 6 D-Log M original produced separate 4K H.264 and 10-bit HEVC Rec.709 MP4s on a Galaxy S24 FE. Its SHA-256 matched before and after both exports. Action 6 live view and Wi-Fi reconnect still need physical testing. [Galaxy test results](docs/COMPATIBILITY.md#galaxy-trim-and-export-tests)
- **DJI Osmo Action 6.** Cameraderie verified Bluetooth shooting controls, the gallery lock during recording, both Wi-Fi storage catalogues, playback of a fresh clip’s proxy, JPEG and 4K original imports, and a paused Wi-Fi download that resumed with a matching checksum. The same D-Log M clip also passed crop, trim, and 10-bit Rec.709 export checks on the Galaxy. [Hardware test details](docs/COMPATIBILITY.md#dji-osmo-action-6-hardware-test) · [Editor test details](docs/COMPATIBILITY.md#action-6-editor-verification)

- **Insta360 X4.** Android’s file picker imported a 1.18 GB native INSV with the original filename and matching SHA-256. Cameraderie identified the model and capture time and reopened the clip’s shoot offline. [Project verification](docs/WORKFLOW.md#emulator-verification)

## Get the app

[Build and install from source](docs/BUILD.md#build-and-install). The Android package name is `app.cameraderie`.

## Usage examples

- **Import from a memory card.** Attach a reader, open **Import from files or a memory card**, then choose the files or source folder and a destination.
- **Edit a clip.** Open a verified video in **Library**, tap **Edit video**, and set the crop and trim. Choose a LUT and output format, then tap **Export MP4**.
- **Save a frame.** Scrub to a position in the video editor and tap **Save full-resolution frame**.
- **Align a ride.** Open **Ride telemetry** from the video editor, select a ride file, then adjust the offset or mark the playhead.

## Documentation

- [User guide](docs/USAGE.md)
- [Project and shoot workflow](docs/WORKFLOW.md)
- [Camera compatibility](docs/COMPATIBILITY.md)
- [Building, testing, and signing](docs/BUILD.md)
- [Contributing camera adapters](docs/CONTRIBUTING.md)

Cameraderie is available under the [Apache License 2.0](LICENSE). See [third-party notices](THIRD_PARTY_NOTICES.md) for upstream terms.
