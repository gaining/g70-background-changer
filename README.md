# G70 Background Changer

Put your own picture behind the home screen of a Genesis G70 with a Gen5W head unit.

It is a package for [NEMESIS](https://github.com/xwtk/hmg_nemesis), the root interface and package manager for these head units. You pick a picture in an app on the car's screen, preview it and tap **Apply**. The files in `/system` are never written, and one button brings the original background back.

> **Use at your own risk.** This changes what a rooted head unit displays, and it has been tested on one car. Only use it while parked. It is not affiliated with Genesis, Hyundai or Kia.

## What it does

- Shows JPG and PNG pictures from a USB drive, and comes with six to choose from.
- Sets the background for page 1 (clock, weather and map), pages 2-3 (the icon grid), or all pages.
- Crops the picture to the 1920x720 screen and darkens it so icons and labels stay readable.
- Can also add the picture as a theme for [ccNC for Gen5W](https://github.com/JacobPantuso/ccnc-gen5w). **This part has not been tested on a car yet.**

## Compatibility

| | |
|---|---|
| Tested on | 2022 Genesis G70, Canadian firmware `IKFL.CAN.0000.V015.012.260507` |
| NEMESIS | Tested with 1.17.4; needs USB Handler 1.17.2 or later |
| Screen | 1920x720 |

Other Gen5W cars may use different launcher files. The patcher checks every image it replaces and refuses to write anything if one is missing or has a different size or format.

## Using it

1. Download `home-background-<version>.zip` from [Releases](https://github.com/gaining/g70-background-changer/releases) and install it with NEMESIS. The head unit may restart by itself during the install.
2. Optional: put your pictures on a USB drive and plug it in.
3. Open **G70 Background Changer** and pick a picture.
4. Choose where it goes and tap **Apply**. Rebuilding the files takes a few minutes.
5. The head unit restarts, and the new background is there when it comes back (about 2 minutes).

**To go back:** choose the pages and tap **Restore stock**. Uninstalling the package and restarting also restores the original background.

**With ccNC:** choose **ccNC home** and apply, then select **My Background** under Settings > Screen Theme > ccNC Theme. No restart is needed.

## Building

You only need this to change the code or the included pictures. You need Linux and:

- a JDK
- Python 3 with Pillow
- the Android SDK with platform 35 and build-tools 35.0.1
- the Android NDK

Then run:

```sh
./build.sh
```

The package is written to `dist/home-background-<version>.zip`.

Options:

- **Default background:** save a landscape picture as `source/background.jpg` to show it until you choose another one. Without it, the build draws a simple dusk sky.
- **Included pictures:** the JPG files in `source/wallpapers/` are listed in the app without a USB drive. Add or remove files there to change them.
- **Default background from elsewhere:** `IMAGE=/path/to/picture.jpg ./build.sh`
- **Brightness and vertical position of the default picture:** `BRIGHTNESS=0.38 FOCUS=0.45 ./build.sh`

The first build creates a signing key in `keystore/`. Keep it private and back it up: Android only accepts an update signed with the same key, so your own build will not install over a release until you uninstall that first. Set `HOMEBG_KS_PASS` before the first build to choose your own password.

## How it works

The stock backgrounds are images inside two system files, `Launcher_WP3.apk` and `framework-res.apk`. NEMESIS LivePatch builds patched copies and mounts them over the originals at boot.

| Path | Purpose |
|---|---|
| `app/` | The app: picture list, preview, cropping and darkening |
| `patcher/bgswap.c` | Replaces images inside an APK and copies everything else byte for byte |
| `package/bin/lp-homebg` | The LivePatch step that chooses which pictures to use |
| `package/bin/hb-apply` | Saves a choice, rebuilds the files, and undoes it if the rebuild fails |
| `package/bin/hb-ccnc` | Writes the ccNC theme |
| `tools/` | Prepares the default background and the app icon |

The package is still called `home.background` internally, so that updates install over older versions.

## Credits

- [NEMESIS](https://github.com/xwtk/hmg_nemesis) by xwtk
- [ccNC for Gen5W](https://github.com/JacobPantuso/ccnc-gen5w) by Jacob Pantuso
- `genesis-g70-track.jpg`: photo by Diabla Media

## License

The code is under the [MIT license](LICENSE). It does not cover the pictures in `source/wallpapers/`: they belong to their owners and are included with permission, so ask the owner before using them elsewhere.
