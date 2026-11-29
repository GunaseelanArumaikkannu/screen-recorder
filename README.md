# Screen Recorder

An Android screen recorder in Kotlin and Jetpack Compose. It needs Android 10 or later.

## What it does

- Records the screen to MP4 (H.264 video, AAC sound), saved to `Movies/ScreenRecorder`, so the videos show in the Gallery.
- Records sound from the microphone, the phone's own sound, both mixed together, or none.
- Pause and resume. The paused part is cut out of the video.
- Pause and Stop from the notification, or from a floating button over other apps. It shrinks to a faint dot while recording (tap it for the controls) and remembers where you dragged it.
- Settings: resolution (480p, 720p, 1080p, full screen), 30 or 60 fps, and quality (Auto, or 4, 8 or 16 Mbps).
- A list of your recordings that you can play, share or delete.

## Limits that come from Android

- Android asks "Start recording?" every time. No app can skip that prompt. From Android 14 you can pick one app or the whole screen.
- Apps that block screenshots (banking apps, Netflix and similar) record as black.
- The phone's own sound: Android only lets apps capture media, game and "unknown" sound. Notification, ringtone and alarm sounds, calls, and apps that block capture are left out. The microphone picks notification sounds up from the speaker.
- The floating button shows up in the video too (as a small dot). Recording "A single app" leaves it out.
- Rotating the phone while recording keeps the starting shape; the picture gets black bars.

## Build

On the Windows laptop, with JDK 24 (Gradle 8.14 doesn't run on Java 25):

```powershell
$env:JAVA_HOME = "C:\Users\subha\.jdks\corretto-24.0.1"
.\gradlew testDebugUnitTest assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`. `assembleRelease` makes a smaller APK, signed with the debug key for now.

`local.properties` (not committed) points to the Android SDK: `sdk.dir=D\:\\AndroidSetup`.

## Code map

| File | What it does |
| --- | --- |
| `record/ScreenRecorder.kt` | The recording engine: virtual display → frame renderer → H.264 encoder, sound sources → mixer → AAC encoder, both into the MP4 |
| `record/FrameRenderer.kt` | Hands the encoder a steady frame rate (OpenGL), so a still screen doesn't leave gaps; draws nothing while paused |
| `record/AudioMixer.kt` | Lines the microphone and the phone's sound up on one timeline and adds them together |
| `record/PauseClock.kt` | Cuts paused stretches out of the timeline |
| `record/SafeMuxer.kt` | The MP4 writer, shared by the video and sound threads |
| `record/RecorderService.kt` | The foreground service: permission token, notification, floating button, saving |
| `overlay/FloatingControls.kt` | The floating time / pause / stop button |
| `data/Recordings.kt` | Creates, lists and deletes the videos in MediaStore |
| `ui/` | The home screen (record button and recordings) and the settings screen |
| `tools/mp4-check.mjs` | `node tools/mp4-check.mjs file.mp4`: track lengths, frame rate, key frames and gaps in a recording |

To see what a recording did on a phone: `adb logcat -s ScreenRecorder RecorderService`. It shows the video settings, why the recording stopped, and how much sound each source gave, with its loudest level.
