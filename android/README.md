# ST Pocket

An Android app built around the hatariB core. It emulates the ST, Mega ST, STE, Mega STE, TT and Falcon,
in portrait and landscape, with a drawn keyboard for each machine, a joystick or four-direction pad, a keypad and a mouse.
It needs Android 6.0 or newer.

- **TOS:** EmuTOS is built in. Add your own images with *TOS > Add TOS images* (.img, .rom, .bin, .tos or a ZIP).
  Atari's TOS is not included.
- **Disks:** ST, MSA, DIM, STX, M3U and ZIP. IPF and CTR also need `capsimg.so`, which its licence does not let us
  bundle; add it under *Settings > Picture, sound and touch*.
- **Settings:** every option of the core is listed under the core's own categories.

**Download:** [ST-Pocket-1.1.apk](release/ST-Pocket-1.1.apk)

## Building

You need JDK 17 or newer, make, CMake 3.18 or newer, and the Android SDK with platform 35, build-tools 35.0.0
and NDK 27.2.12479018.

    export ANDROID_HOME=/path/to/sdk
    ./buildcore.sh               # builds the core for all four processor types
    ./gradlew assembleRelease    # app/build/outputs/apk/release/app-release.apk

Without a `signing.properties` file the APK is signed with your debug key. To use your own key, create
`signing.properties` in this folder. Git ignores it, and it should stay out of the repository:

    file=release.jks
    password=...
    alias=stpocket

An update only installs over an existing copy when both are signed with the same key.

## Where things are

| Path | What it does |
| --- | --- |
| `app/src/main/cpp/front.c` | Loads the core, draws its picture and passes on sound, input, disks and MIDI |
| `app/src/main/java/org/stpocket/` | The app itself |
| `../core/core_android.c` | Extra functions the core exports for the app: drive lights, reset, CPU speed |
| `tools/genkeys.py` | Makes `KeyLegends.kt` from `../core/core_osk_keyboards.h` |

The app is under the same licence as hatariB, the GNU GPL version 2.
