# FindAPage

Finds your scanned letters again: an Android app that searches the text
of the PDFs in the folders you choose and opens the right page. Everything
happens on the device.

**State: a first trial.** It works, but nothing has been released.

- Finds parts of words: "rechnung" also finds "Stromrechnung". Capitals,
  accents and "ß"/"ss" make no difference, and words cut at the end of a
  line are put together.
- Finds what is spelt another way: "Meier" offers "Maier" and "Meyer",
  "fersicherung" leads to "Versicherung". Exact hits come first, and words
  in quotes are searched for only as they stand.
- Reads only new and changed files after the first time, and can be
  searched while it still reads.
- Has no network permission and no storage permission. It sees only
  the folders you choose, and changes nothing in them.
- Reads scans without text off their pictures, also pages lying on their
  side or upside down: while the phone is charging, or at once when asked
  to. Latin script only. The text goes into the app's index, the PDFs stay
  as they are.
- Says which files it cannot search: those with a password, damaged ones,
  scans nothing could be read from.

Needs Android 15 or later, where the system can read the text of a PDF.

## On the computer

`desktop/` is an app for macOS, Linux and Windows. It searches folders on
the computer and on connected shares, such as a NAS, and reads the newest
files first. Text is read off pictures while the computer is plugged in,
or at once when asked to.

![FindAPage on a computer: hits for "rechnung" on the left, the page with
the hit marked on the right](docs/desktop.png)

PDFs are opened by separate processes that get no file name, only the
pieces of the file they ask for. They cannot reach the network or the
user's files: on macOS through `sandbox-exec`, on Linux through seccomp
and Landlock, on Windows in an AppContainer. Where the system offers none
of that (an old Linux kernel, Windows as SYSTEM), they run without.

Linux and Windows were tried on ARM only. The Linux packages need a
system like Ubuntu 22.04 or newer, on ARM Ubuntu 24.04 or newer: JavaFX
there needs glibc 2.38.

    scripts/build_ncnn.sh desktop  # once, for this computer; needs cmake
    ./gradlew :desktop:run         # needs JDK 25

Packages, each for the system it is built on:

    ./gradlew :desktop:appImage    # a folder, desktop/build/image
    ./gradlew :desktop:portable    # Linux .tar.gz, Windows .zip, nothing to install
    ./gradlew :desktop:installer   # .dmg, .deb or .msi

## Checking a download

Releases are built and published by GitHub from this repository
(`.github/workflows/release.yml`); only the Android app is signed. Every
release has `SHA256SUMS` and a proof that GitHub built the files from here:

    gh attestation verify <file> --repo egdels/findapage \
        --signer-workflow egdels/findapage/.github/workflows/release.yml --source-ref refs/tags/v<version>
    sha256sum --check --ignore-missing SHA256SUMS        (Windows: certutil -hashfile <file> SHA256)

As the desktop packages are not signed, macOS opens the app only after
"Open Anyway" under System Settings, Privacy & Security, and Windows asks
under "More info".

## What is not protected

The text of all documents lies unencrypted in the app's private storage,
left out of backups. On a computer it lies in the folder for application
data of your user account. Whoever can use the unlocked device can search it.

On the phone the PDFs are read in the app's own process, not in one that
is shut in as on a computer: a hostile file can crash the app or hold up
a scan.

## Build

    git submodule update --init
    scripts/build_ncnn.sh          # needs the NDK and cmake
    ./gradlew :core:test :app:assembleDebug   # needs JDK 21

Without an Android SDK the build leaves the app out, and the desktop app
can be built alone.

## License

GPL-3.0-or-later, see `LICENSE`. `PdfWriter.java` and `GlyphlessFont.java`
in `samples/` come from MakeACopy and are under the Apache License 2.0;
they are not part of the app. The text recognition uses
[NCNN](https://github.com/Tencent/ncnn) (BSD 3-Clause) and models of
[PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR) (Apache License
2.0), see `third_party_licenses/`. The desktop app uses
[PDFium](https://pdfium.googlesource.com/pdfium/) (BSD 3-Clause and others,
built by [pdfium-binaries](https://github.com/bblanchon/pdfium-binaries))
and [JavaFX](https://openjfx.io/) (GPL 2 with Classpath Exception).

`third_party_licenses/README.md` lists every part of others in the apps
with its licence. Both apps show all these texts under "Licenses" (on the
phone in the menu, on the computer under Help), and the desktop packages
carry them as files in `legal/`.
