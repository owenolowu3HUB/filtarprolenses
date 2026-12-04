# FilTarPro + FilTarView (by filmtarget)

Two apps in one repo.

- **FilTarPro** (`app/`): pro Camera2 filmmaking camera. Flat/Log, focus assist, LUT looks, aspect-ratio frame with bars, level meter, rack focus, gamepad, monitor extender.
- **FilTarView** (`view/`): install on a second phone/tablet. Shows FilTarPro's live view and controls it remotely (touch or PS4/PS5 controller).

FilTarPro also has an optional **Sony a6400 USB monitor** in Settings → Mirrorless Camera. It uses Android USB Host/PTP: connect the phone and camera with a data-capable OTG/USB cable, then set the a6400's USB Connection to **PC Remote**. In that screen, the phone displays the camera's USB live view, taps set the AF point, and the controls adjust exposure and other settings the camera reports. If FilTarView is connected, the USB live view is forwarded to it too. The a6400 PTP live-view stream is camera-generated JPEG preview, so its frame rate and resolution are limited by the camera's USB preview mode; it is not an HDMI capture feed.

## Build
Push to GitHub; Actions (`.github/workflows/build-apk.yml`) builds both. Download artifacts `FilTarPro-apk` and `FilTarView-apk`.
These are debug builds signed with the build machine's key. If Android refuses to install over your old copy, uninstall the old app first.

## 2.0.37
- **Digital lens.** New LENS MM button on the main screen (phone camera). Pick a focal length (for example 35mm, 50mm, 85mm) and the app crops to it with the camera's own zoom. The app works out, from the sensor's real pixel width and the size of the picture being saved, how far it can crop before the picture would have to be enlarged. Choices beyond that are dimmed, the pill shows a star, and BEST shows the longest clean lens. Phones with a telephoto lens extend the clean range from where the telephoto takes over. Lower the video resolution to unlock longer clean lenses.
- **Recording time left.** Under the timer: how much video fits in the space left on the phone or the external card, for example PHONE 3h25m. While recording it switches to the measured rate. Tap it for the free space, the rate, and the time at each video size. Cards of 32 GB or less (FAT32) stop a clip at 4 GB, and the app says so.

## 2.0.36
- **FILTAR NATURAL** LUT: a neutral, modern grade. Greys stay exactly grey (no blue in shadows or highlights), soft highlight roll-off, and skin tones at every depth are held on the skin line without extra saturation. Reads whichever profile is selected, like FILTAR LOG.
- New logos and launcher icons for FilTarPro and FilTarView (adaptive icon with a themed monochrome version).

## 2.0.35
- **LUT on the main screen.** New LUT button next to ISO / SHUTTER / WB. Tap it and a strip of looks appears along the bottom edge; the picture stays fully visible and updates as you tap.
- **Recording mode picker** (Standard, Flat, Log-like, 8-bit Log, 10-bit HDR) now uses the same bottom strip instead of a dialog that covers the picture. Open it from Settings → Profile.
- **Aperture** shown on the main screen. On the Sony it can also be changed from the strip.
- **New LUTs:** FILTAR LOG (grades whichever profile is selected), plus Sony S-Log3 and S-Log2, Nikon N-Log, RED Log3G10, Canon C-Log, Panasonic V-Log, ARRI LogC3 and Fujifilm F-Log to Rec.709. The camera-log LUTs are close approximations built from published curves, for monitoring footage really shot in that log.
- **H.265.** Settings → FORMAT → Video codec: H.265 (default), Auto or H.264 only. The Sony phone proxy follows it.
- App name is now FilTarPro (and FilTarView).

## 2.0.34
- **External card.** Settings → VIDEO STORAGE → Save videos to: Phone storage or External card. When a memory card or USB drive is plugged into the phone's USB-C port the app offers to use it; you pick a folder on it once. Applies to phone-camera videos and to Sony proxy videos. While the Sony camera is connected, a USB-C hub is needed to have camera and card on one port. Card videos are opened with the Files app, not the in-app gallery.
- **Light meter in Sony mode.** Tap METER, then tap the live view: spot reading, suggested ISO / shutter / aperture, and a grain reading. Long-press METER to choose where Sony recordings go.
- **Grain reader.** Settings → NOISE CHECK, and a noise line in the meter. Reads grain from the live preview (two frames when the scene is still) and suggests the settings that bring it below visible. Grain can be reduced a lot but never fully removed.
- Open gate is not unlockable from an app on the a6400.

## 2.0.33
- **Camera movie format from the phone:** Sony mode -> Settings -> MIRRORLESS CAMERA -> SONY MOVIE FORMAT (4K / HD). Shows the camera's File Format, Record Setting and live-view quality **if the camera offers them over USB**. Only values the camera lists are sent, and each change is read back. Not yet confirmed on an a6400.
- Names marked **(unconfirmed)** (file formats, all 4K settings, 100p) are expected, not proven. Check with a short test clip on the card. "Copy camera report" copies the camera's raw property list for troubleshooting.
- Sony lists a6400 4K at 24p / 25p / 30p only (no 4K50 or 4K60). 24p needs NTSC.
- **Phone video size:** 1080p (default), 720p, or As received. 1080p and 720p are enlarged from the USB live view: more pixels, not more real detail. Falls back to a smaller size if the phone's encoder refuses. High quality is up to 16 Mbps (about 120 MB/min at 1080p); Small is about half.

## 2.0.32
- **Record on the phone with the Sony lens:** in Sony mode, the button where METER was (also Settings -> MIRRORLESS CAMERA -> "Record and capture to") chooses **Camera card** (default), **Phone storage**, or **Both**. REC and the photo button follow that choice.
- **Phone files are proxies:** they are made from the camera's small USB live view (the picture size being recorded is shown on screen), not from the sensor's full-quality movie. H.264 MP4, 8-bit, in Movies/FilTarPro as FilTarPro_SONY_PROXY_*. Quality: High (about 75 MB/min) or Small (about 40 MB/min) at full picture size.
- **Sound** comes from the phone or a connected microphone, not the camera.
- Files follow the on-screen aspect frame. Options: save the FilTarPro look into the file (may lower the live-view frame rate), and turn files upside down for an inverted camera. FLIP only changes the screen.
- Leaving the FilTarPro screen ends and saves the phone recording. It also stops if the camera disconnects, the live view stalls, or storage runs low. A card recording is controlled separately and may keep running.
- Recording starts require 500 MB free; it stops below 200 MB.
- Not yet tested on a device.

## 2.0.31
- **Sony lens calibration:** FilTarPro (Sony mode) -> Settings -> MIRRORLESS CAMERA -> SONY LENS CALIBRATION. It measures the lens through the live view and, once saved, FOCUS -> SYNC NEAR / SYNC FAR turns the slider into a focus-position control. The camera reports no focus position, so accuracy is estimated, not guaranteed. Slide fully to either end to re-sync. Sync again after autofocus or turning the focus ring. Calibrate per lens and zoom setting. Tested only against a simulated lens.
- **Autofocus after manual focus:** a tap (and AF PRESS / AF HOLD) switches the camera back to Continuous AF. The tap half-press is held longer.
- **Focus delay:** focus commands no longer get overtaken by live-view requests on the USB link.

## 2.0.30
- **Aspect ratio:** photos and video are saved cropped to the selected frame. Video that needs cropping goes through a GPU crop stage and is 8-bit (Full frame keeps 10-bit HDR). The ratio is locked while recording. RAW stays uncropped.
- **Photo exposure:** the shot reuses the preview's exposure; looks that only exist on the monitor are added to the saved JPEG.
- **Tap:** focuses and follows in auto focus, with no mark. **Hold 2 s:** saves mark A/B/C. **Focus slider:** SET 1-4 manual marks. **Hold 3 s** on a mark or its button to remove it.
- **Sony a6400:** ISO / shutter / aperture / EV are stepped like a dial and read back; WB; focus NEAR/FAR; card REC button in the Sony monitor window; TRACKING SETUP (focus mode, focus area, tracking method including App follow).

## Connect
1. In FilTarPro tap **MON** (top centre): note the address and PIN. Optionally switch Bluetooth link on.
2. Open FilTarView, pick the discovered device (or type address + PIN), Connect.
3. Wi-Fi/hotspot: both devices on the same network. Bluetooth: pair in Android settings first (slower, smaller picture).
