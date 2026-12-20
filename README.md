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
- Says which files it cannot search: scans without text, files with a
  password, damaged ones.

It recognises no text itself. The PDFs need a text layer, as scanning apps
with OCR write it.

Needs Android 15 or later, where the system can read the text of a PDF.

## What is not protected

The text of all documents lies unencrypted in the app's private storage,
left out of backups. Whoever can use the unlocked device can search it.

## Build

    ./gradlew :core:test :app:assembleDebug

## License

GPL-3.0-or-later, see `LICENSE`. `PdfWriter.java` and `GlyphlessFont.java`
in `samples/` come from MakeACopy and are under the Apache License 2.0;
they are not part of the app.
