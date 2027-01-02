> [!IMPORTANT]
> **Moved to [NoirCover-Studio](https://github.com/mountaincastle47/NoirCover-Studio):** This Android repository has been consolidated with the Windows desktop app into a single unified monorepo powered by a shared Rust core (`crates/noircover-core` + Android JNI). Future development and unified releases live at https://github.com/mountaincastle47/NoirCover-Studio.

# NoirCover

A native Android (Kotlin + Jetpack Compose + Material 3) 1:1 black-and-white album cover maker with pixel-exact cropping, unified 360° cardinal-snap rotation, batch processing, and a locked vector Parental Advisory badge.

## Features

- **Pixel-Exact 1:1 Cropping (Even & Odd Safe):** Canonical integer-pixel `IntCropSquare` engine with zero float drift or off-by-one truncation on odd dimensions (e.g., `1001×1001`, `1921×1081`, `777×1333`).
- **Precision Controls:** Drag to pan, corner-anchored 1:1 resize, pinch-to-resize, 3×3 rule-of-thirds grid toggle, monospace coordinate HUD, 4-way D-pad (`1px` / `10px` with press-and-hold repeat), size-preserving **Center**, and distinct **Max** fit.
- **Unified 0°–360° Rotation & Lossless Cardinals:** Continuous wrapping rotation dial with `±1.0°` magnetic snap and haptic ticks at `0°`, `90°`, `180°`, and `270°`, plus `-90°`, `+90°`, `Flip H`, and `Flip V`. Exact cardinal orientations export through the lossless zero-resample `BitmapRegionDecoder` + EXIF dihedral path.
- **Automatic Scene-Aware B&W Engine:** Zero-slider, crop-scoped Rec. 709 luminance pipeline with adaptive auto-levels, bounded midtone gamma, sigmoidal S-curve LUT, and restrained local clarity (`R == G == B`).
- **Locked Vector Parental Advisory Badge:** Bundled SVG (`Parental_Advisory_label.svg`) composited upright after B&W grading and scaling at fixed commercial proportions (`22%` width, `4.5%` bottom-right margins).
- **Universal Input & Batch Queue:** Supports System Photo Picker, External Gallery App selection (configurable in Settings), Storage Access Framework (`OpenDocument` for BMP/DNG/RAW/etc.), `ACTION_SEND` / `ACTION_SEND_MULTIPLE` share-in, and step-by-step guided batch processing with collision-safe filenames.
- **Persistent Export Defaults:** DataStore-backed presets (`Native`, `1400`, `2048`, `3000`, `Custom 256–6000`) and formats (`PNG` lossless default, `JPEG 95%`, `WebP`), saved to `Pictures/AlbumCovers/` via Scoped Storage.

## Requirements

- Android 8.0 Oreo (API 26) or higher (`targetSdk = 35`, `compileSdk = 35`)
- JDK 17–21 for building

## Build & Test

```bash
./gradlew testDebugUnitTest assembleDebug
```

### Signed Release Build

Create a local `keystore.properties` in the project root (ignored by git):

```properties
storeFile=noircover-release.jks
storePassword=YOUR_STORE_PASSWORD
keyAlias=noircover
keyPassword=YOUR_KEY_PASSWORD
```

Then run:

```bash
./gradlew assembleRelease
```

The signed APK is written to `app/build/outputs/apk/release/app-release.apk`.
