# ST Pocket

An Android app built around the hatariB core. It emulates the ST, Mega ST, STE, Mega STE, TT and Falcon,
in portrait and landscape, with a drawn keyboard for each machine, a joystick or four-direction pad, a keypad and a mouse.
It needs a 64-bit ARM device with Android 6.0 or newer, and fits phones and tablets.

- **TOS:** EmuTOS is built in. Add your own images with *TOS > Add TOS images* (.img, .rom, .bin, .tos or a ZIP).
  Atari's TOS is not included.
- **Disks:** ST, MSA, DIM, STX, M3U and ZIP. IPF and CTR also need `capsimg.so`, which its licence does not let us
  bundle; add it under *Settings > Picture, sound and touch*.
- **Hard disks:** ACSI, SCSI and IDE images, or a folder as drive C. Each one is either used where it is, for example
  on an SD card, or copied into the app. Write protection is on until you turn it off under *Hard disk*.
- **Settings:** every option of the core is listed under the core's own categories. Each machine keeps its own System,
  Video, Audio and Advanced settings, floppies and hard disk. Touch controls, picture filters, volume and button mapping
  are shared.
- **Falcon speed:** TOS switches the Falcon to 16 MHz while it starts. *Processor speed* on the start page can keep it at
  8 MHz, which takes about half the work and helps when sound stutters.

**Download:** [ST-Pocket-1.3.apk](release/ST-Pocket-1.3.apk)

## Building

You need JDK 17 or newer, make, CMake 3.18 or newer, and the Android SDK with platform 35, build-tools 35.0.0
and NDK 27.2.12479018.

    export ANDROID_HOME=/path/to/sdk
    ./buildcore.sh               # builds the core for 64-bit ARM
    ./gradlew assembleRelease    # app/build/outputs/apk/release/app-release.apk

For other processors, build their core too and name them, for example for an emulator on a PC:

    ./buildcore.sh x86_64
    ./gradlew assembleRelease -Pabis=x86_64

Without a `signing.properties` file the APK is signed with your debug key. To use your own key, create
`signing.properties` in this folder. Git ignores it, and it should stay out of the repository:

    file=release.jks
    password=...
    alias=stpocket

An update only installs over an existing copy when both are signed with the same key.

## Where things are

| Path | What it does |
| --- | --- |
| `app/src/main/cpp/front.c` | Loads the core, draws its picture and passes on sound, input, disks, files and MIDI |
| `app/src/main/java/org/stpocket/Sd.kt` | Reads and writes hard disks that are used where they are, through Android's document provider |
| `app/src/main/java/org/stpocket/` | The app itself |
| `../core/core_android.c` | Extra functions the core exports for the app: drive lights, reset, CPU speed, file dates |
| `tools/genkeys.py` | Makes `KeyLegends.kt` from `../core/core_osk_keyboards.h` |

The app is under the same licence as hatariB, the GNU GPL version 2.
