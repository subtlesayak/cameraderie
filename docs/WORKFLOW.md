# Project and shoot workflow

Cameraderie’s product goal is an offline workspace organized around the project you are making. The Library holds original files, capture information, and verification receipts. A project references media from the Library. Within a project, shoots group material by a day, location, sequence, or unit of work.

## Himalayan Diaries

| Shoot | Material |
| --- | --- |
| Day 1 · Departure | Sony a6400 stills, DJI Osmo Action 6 riding footage, an Insta360 X4 clip, and a GPX track. |
| Day 2 · Mountain pass | Sony landscape stills, Action 6 helmet footage, X4 viewpoints, location audio, and notes on selected takes. |

Both shoots belong to one project. You can review the whole trip, open just the mountain-pass shoot, or filter either view by camera, capture time, or format.

## Target workflow

1. **Create a project and its shoots.** Name and order the shoots as the production takes shape. Add notes at project or shoot level.
2. **Import and verify.** Bring in originals from supported camera connections, memory cards, and local folders. Keep exact filenames, capture metadata, and SHA-256 receipts in the Library.
3. **Assign media to shoots.** Use capture time to help find the right material and correct assignments manually when camera clocks differ. Files can stay unassigned while you sort them. Moving an item between shoots changes its project reference and preserves the original file and receipt.
4. **Review and select.** Browse a shoot across camera brands. Keep RAW and JPEG pairs together, and associate video with its proxy, audio, and telemetry where available. Mark selected takes and add notes.
5. **Edit, export, and back up.** Open a verified clip from its shoot, apply the crop, trim, and look, and save a separate export. Keep the result associated with its shoot and source. Back up selected originals and project metadata to user-selected storage and verify the copy.

## Acceptance

- Create **Malaysian Diaries** with **Day 1 · Departure** and **Day 2 · Mountain pass**. Use verified media from the a6400, Action 6, and X4, plus audio, a ride track, and shoot notes.
- Review both shoots offline after restarting the app. Confirm that project and shoot views show the correct media and that filters work across camera brands.
- Reassign a verified original between shoots and confirm that its filename, SHA-256, and Library receipt are unchanged.
- Open a selected take from a shoot, export a separate file, and verify its association with the shoot and original. Check that a verified backup can be read from the selected destination.

## Emulator verification

On an Android 12 emulator, Cameraderie created Malaysian Diaries and both shoots, assigned a verified JPEG and MP4, moved the JPEG to Day 2, and reopened the project offline after a process restart. Independent readback confirmed both original hashes and Library receipts were unchanged. This check used synthetic media.

A follow-up used a saved Sony a6400 JPEG identified by EXIF and an Action 6 MP4 from the wireless test. Cameraderie imported both through the file picker and assigned the JPEG to Day 1 and the MP4 to Day 2. The published APK updated in place and reopened the project offline. The saved copies matched the source SHA-256 values and their Library receipts.

For the linked-export check, a synthetic video was trimmed and exported as a separate H.264 MP4 from **Day 2 · Mountain pass**. After an offline process restart, the shoot listed the export and its original. Independent readback decoded the export, matched its SHA-256 receipt, and confirmed the source file and original receipt were unchanged.

The initial audio, track, and Insta360 file tests used synthetic WAV, GPX, INSV, and INSP fixtures on Android 12. The native test verified the saved bytes, filenames, duplicate detection, and persistence of the shoot assignments after reopening the project database. A separate file-picker run imported WAV, GPX, and INSV together from one folder. Physical X4 card and USB import and 360° playback remain to be verified.

The filter check used the verified Sony a6400 JPEG and DJI Osmo Action 6 MP4 imported through Android’s file picker. The app recorded each camera and capture date from the file. With networking off after a cold restart, the Sony JPEG appeared in Day 1 and the Action 6 clip in Day 2. Combining camera, capture date, format, and shoot in the project showed only the matching clip. The Day 2 shoot and the Library shoot filter also returned that clip. Independent readback confirmed both saved files matched their original bytes and SHA-256 receipts.

The selected-take check upgraded the same Malaysian Diaries project in place. Both camera originals stayed marked after an offline restart. The Sony JPEG moved from Day 1 to Day 2 and back with the same filename, SHA-256, and Library receipt. Day 1 also reopened with a published 828-point GPX track, and Day 2 with a WAV derived from the Action 6 recording. The imported WAV and GPX matched their source files byte for byte. [GPX sample publisher](https://www.360camsters.com/360-cameras/insta360-x4/)

In Day 2, a marked synthetic clip was shortened in the editor and exported as a separate AVC/AAC MP4. **Selected takes only** displayed both the marked clip and its linked export after an offline restart. Independent readback decoded the export, matched its SHA-256 receipt, and verified the exact original receipt and shoot in the export’s metadata.

The three-camera check imported the complete 1,183,762,666-byte X4 INSV through Android’s file picker and added it to **Day 2 · Mountain pass**. Cameraderie read the X4 model and the 21:31:45 camera time on April 15, 2024 from the file’s trailer. Independent SHA-256 readback matched the original after the staging copy was removed and the app restarted offline. Both shoots retained their media and notes. Combining camera, capture date, and INSV filters in Day 2 returned only the X4 original. Physical X4 USB and card-reader mounting remain to be checked. [Original sample publisher](https://360rumors.com/insta360-x4-review/) · [Insta360 trailer reference](https://github.com/exiftool/exiftool/blob/master/lib/Image/ExifTool/QuickTimeStream.pl#L3144) · [Camera clock field](https://github.com/AdrianEddy/telemetry-parser/blob/master/src/insta360/extra_info.rs)

The companion check used a synthetic RAW and two JPEGs through Android’s folder picker. Library grouped the matching RAW and JPEG and showed the other JPEG separately. Opening the group reached the exact RAW, and selection could select just that file. After an offline restart, the shoot displayed one row for the two assigned files, with individual actions for each. Independent readback matched all three saved files and their SHA-256 receipts. A unit fixture checked a DJI WAV linked to its exact video original.

## Desktop interchange verification

OpenTimelineIO 0.18.1 and its FCP XML adapter 1.0.0 read both formats from the Cameraderie package writer on macOS. The test referenced the independently verified Action 6 original at 24000/1001 fps and used a synthetic ride and LUT. Both timelines preserved the 12–84 frame cut, video and audio tracks, and two in-range highlight markers at timeline frames 12 and 53. The archive files and original matched their manifest hashes. A full-length video-only case also passed both parsers. This check covered the compiled writer. [OpenTimelineIO interchange format](https://opentimelineio.readthedocs.io/en/latest/tutorials/otio-file-format-specification.html)

The project timeline check used the same verified Action 6 original and two synthetic clips at 24000/1001, 25, and 50 fps. The compiled writer reopened their saved project cuts before export. OpenTimelineIO read all three clips from both timelines, with four highlight markers, a silent middle segment, and separate relink paths for two clips with the same filename. OTIO preserved the source cut timing and XML rounded clips to the first clip’s frame grid. Independent readback verified every archive member, each source reference, and each clip’s LUT and ride association. [OpenTimelineIO timeline structure](https://opentimelineio.readthedocs.io/en/latest/tutorials/otio-timeline-structure.html)

The proxy check generated a 1280 × 720 H.264 proxy from the verified 4K Action 6 original. FFmpeg decoded the included file, and independent readback matched the presentation timestamps and durations of all 108 video frames. Both the single-cut and selected-takes archives preserved the proxy’s exact bytes and SHA-256. OpenTimelineIO read the proxy as alternate media with the original still active. The XML timeline retained the original link for manual proxy attachment in Resolve. The writer rejected a one-byte change to the stored proxy. The Android 12 test attached the derived proxy through the file picker using a matching `.LRF` filename, then saved both an editor cut and a two-clip shoot. The shoot export used the stored attachment after a cold restart and after the picker source was moved. Both ZIPs unpacked on macOS, where independent checks matched each member’s SHA-256, both timelines’ original references, and the OTIO proxy reference. The app now reopens and checks every ZIP member before publishing. Camera-generated LRF attachment and import into Resolve still need verification.

The GPX overlay export check attached a synthetic elevation track to the verified Action 6 original on Android 12. A saved +0.250 s offset and frames 12–108 at 24000/1001 fps produced identical aligned GPX in the editor and selected-takes ZIPs. Both files passed the GPX 1.1 schema. GPStitch 0.20.1 rendered a transparent 30 fps MOV. The two synthetic elevation changes settled at 0.900 s and 2.700 s against the cut, within the track’s 0.100 s sample interval of their expected 0.8495 s and 2.6495 s. Independent checks matched the original video and ride hashes. A separate native fixture verified a one-second GPS gap stayed between two independently placed GPX parts. The real ride and Resolve composition still need verification. [GPX 1.1 schema](https://www.topografix.com/GPX/1/1/) · [GPStitch overlay workflow](https://github.com/Romancha/GPStitch#overlay-only-mode)

The ride highlight check used a GPX fixture with 66 samples and three imported highlights on Android 12. The saved +0.250 s offset moved the two in-range highlights to 1.350 s and 3.150 s in the editor. The selected-takes package placed them at frames 20 and 64 after applying the saved cut. OpenTimelineIO read those markers from both timeline formats. The original track bytes and package checksums matched. A native upgrade fixture recovered JSON highlights from an older saved attachment before any re-save. It also checked duplicate highlights and the start and end frames of a fractional-rate cut.

DaVinci Resolve 21.2.0 on macOS opened both timelines from that package with the originals added to the Media Pool first. Each timeline showed two video edits, one audio edit, and highlights at frames 20 and 64. The six-second timeline and the H.264 test clip appeared in both. Resolve prompted for source folders when importing the OTIO with automatic source import enabled. The first import showed Media Offline on the Action 6 picture in both timelines. Resolve identified the original as H.265 Main 10 with AAC audio. The XML import also reported that the Action 6 source did not match the timecode extents. The source clip carries an MP4 timecode of `20:04:53:12`. Cameraderie now writes that timecode as the OTIO media range origin and the XML file timecode. The manifest retains the original SHA-256 and the trim offsets from the start of the clip.

A new package exported on Android 12 reopened in Resolve 21.2.0 with the untouched Action 6 picture and audio linked in both formats. The camera clip covers source frames 12–108, followed by the second video, with highlights at timeline frames 20 and 64. The matching H.264 proxy retained the original timecode and its exact packaged bytes. Resolve accepted a link from the camera original to a timecoded H.264 proxy. Independent readback matched both original checksums, the archive hashes, and the aligned GPX. In a separate Resolve test timeline, the transparent GPStitch render covered frames 0–96 above the Action 6 edit. Resolve displayed 135 m at Highlight 1 (frame 20) and 114 m at Highlight 2 (frame 64). The check used the synthetic elevation track from the package. A ride recorded alongside the footage remains to be tested. [Apple MP4 timecode reference](https://developer.apple.com/library/archive/technotes/tn2174/)

See the [user guide](USAGE.md) for workflows available in the app and the [compatibility matrix](COMPATIBILITY.md) for connection and hardware test results.
