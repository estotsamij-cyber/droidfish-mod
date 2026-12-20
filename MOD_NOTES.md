# DroidFish mod

Fork of DroidFish (GPL) with small changes:

1. Search speed is shown as `kN/s` / `MN/s` instead of `nps:2527k`.
2. The "select engine" dialog can enter sub-folders of `DroidFish/uci` (with a `..` entry to go back),
   and hides README/AUTHORS/*.txt/*.nnue files from the list.
3. Installs next to the original app: applicationId `org.petero.droidfish.mod`, name "DroidFish Mod".
   Books, engines and tablebases in `/sdcard/DroidFish` are shared; app settings are separate.

Build: Actions -> "Build APK" -> Run workflow, then download the artifact `DroidFish-mod-apk`.
Upstream: https://github.com/peterosterlund2/droidfish
