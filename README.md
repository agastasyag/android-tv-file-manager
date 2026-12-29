# File Manager for Android TV

A small, fast file manager built for the TV remote. Plain Android views, no web views, no ads, no tracking, and an APK of about 400 KB.

**[Download the latest APK](https://github.com/agastasyag/android-tv-file-manager/releases/latest/download/FileManager.apk)** · Android 12 or later (Android TV / Google TV)

## Features

- **Browse** internal storage and USB drives, in a list or a grid, sorted by name, size, date or type, with hidden files on or off. A bar shows how full each drive is.
- **Copy, move, rename, delete and make folders.** Multi-select, a progress bar for long jobs, and a **Trash**, so deleted files can be restored until you empty it.
- **Search** by name in the current folder and its subfolders.
- **Open with** any installed app that can handle the file (VLC, a video player, a PDF viewer…), plus a built-in image viewer.
- **Receive from phone:** scan a QR code on the TV and send files from your phone's browser over your home Wi-Fi. No app is needed on the phone, and nothing goes through the internet.
- **Install APKs** straight from a USB drive or from files you sent from your phone. Apps installed this way are listed under **Installed from here**, so you can uninstall them later in one place.

Everything works with the D-pad: OK opens, Menu (or a long press on OK) shows actions for a file, and Back goes up a folder.

## Install

The app isn't on the Play Store, so you sideload it once.

**With the Downloader app** (easiest, no computer needed):

1. On the TV, install **Downloader** from the Play Store.
2. Allow it to install apps: Settings › Apps › Security & restrictions › Unknown sources › Downloader (the exact path differs a little between TVs).
3. In Downloader, enter this address and install when asked:
   `https://github.com/agastasyag/android-tv-file-manager/releases/latest/download/FileManager.apk`

**With ADB from a computer** (needs [network debugging](https://developer.android.com/tools/adb#wireless) turned on in the TV's Developer options):

```sh
adb connect <tv-ip>:5555
adb install FileManager.apk
```

### Allow access to all files

To see and change everything in storage, the app needs **All files access**. On first launch it shows a button that opens the right settings screen. **Google TV has no such screen**, so grant it once from a computer instead:

```sh
adb shell appops set --uid app.tvfiles MANAGE_EXTERNAL_STORAGE allow
```

Without it the app still opens, but most folders show as unreadable.

### Allow installing APKs (optional)

The first time you install an APK from the app, it asks you to allow **Install unknown apps** for File Manager, and Android shows its own confirmation for every app you install.

## Privacy

- The app has no analytics and makes no internet connections.
- **Receive from phone** runs a small web server only while that screen is open. It stops when you leave it, or after 10 minutes with no uploads. It only answers devices on your local network, every phone has to sign in with the QR code or the 6-digit PIN shown on the TV, and **New PIN** signs out every phone at once.

## Uninstall

1. Empty the Trash first (sidebar › Trash › Empty trash). Deleted files wait in a hidden `.tvfiles-trash` folder at the top of each drive, and uninstalling does not remove them.
2. Settings › Apps › See all apps › File Manager › Uninstall, or `adb uninstall app.tvfiles`.

Apps you installed through File Manager stay installed.

## Build it yourself

You need JDK 17 and the Android SDK (API 34).

```sh
./gradlew assembleRelease
```

The APK is written to `app/build/outputs/apk/release/`. Without a `keystore.properties` file in the project root, the release build is signed with your debug key. To sign with your own key, create that file (it is ignored by git):

```properties
storeFile=/path/to/release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

The code is Java, uses only two AndroidX libraries (`recyclerview` and `core`), and includes its own small HTTP server and QR code generator.

## License

[MIT](LICENSE)
