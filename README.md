# Vaibhav Custom YouTube Patches

Custom [Morphe](https://morphe.software) patch bundle containing **only** two focused YouTube patches:

1. **Sleep timer beside quality** — Relocates the Morphe Sleep Timer button from the top video player controls bar to the bottom overlay bar, immediately to the left of the quality (`FHD`) icon.
2. **Shorts speed play** — Adds Instagram Reels-style speed play to the YouTube Shorts player. Press and hold on the left or right edge (28% width, between 10% and 85% height) to temporarily play at 2× speed (or your configured tap-and-hold speed if > 1×) with a floating pill indicator and haptic feedback. Release to restore your previous speed without changing saved defaults.

## Add to Morphe Manager

Click the button below or manually add this repository URL in Morphe Manager:
`https://github.com/awesome-vaibhav-07/morphe-custom-youtube-patches`

<a href="https://morphe.software/add-source?github=awesome-vaibhav-07/morphe-custom-youtube-patches">
  <img src=".github/assets/add-to-morphe.svg" alt="Add to Morphe" height="48">
</a>

## Patches

<!-- PATCHES_START -->
> **[v1.1.4](https://github.com/awesome-vaibhav-07/morphe-custom-youtube-patches/releases/tag/v1.1.4)**&nbsp;&nbsp;&middot;&nbsp;&nbsp;`main`&nbsp;&nbsp;&middot;&nbsp;&nbsp;**2 patches** across **0 apps**&nbsp;&nbsp;&middot;&nbsp;&nbsp;[Full details](PATCHES.md)

| # | App | Patches | Version | Package |
|---|---|---|---|---|
| 1 | [**Universal**](PATCHES.md#universal) | 2 | — | — |
<!-- PATCHES_END -->

## How it works (from DEX analysis)

- **`Sleep timer beside quality`** hooks `PlayerButtonsLayout.load()` and calls `layout.move(PlayerButton.SLEEP_TIMER, false, PlayerButton.VIDEO_QUALITY)` before returning. Because `PlayerOverlayButton` places bottom-row buttons right-to-left starting next to the fullscreen button, this puts the moon icon right beside the `FHD` badge.
- **`Shorts speed play`** hooks `ShortsPlayerState.setOpen(boolean)` and wraps the active `Activity` window callback while Shorts are open. Long-pressing either edge (~280 ms without moving past `touchSlop`) saves the current playback speed, sets `RememberPlaybackSpeedPatch.speedmasterActive = true`, applies `VideoInformation.setShortsPlaybackSpeed(2.0f)`, cancels the underlying tap, and shows a floating translucent pill. Releasing or closing Shorts restores the previous speed.

## Building locally

Requires JDK 17+ and Android SDK:

```bash
./gradlew buildAndroid
```

The compiled patch bundle is generated at `patches/build/libs/patches-*.mpp`.

## Compatibility note

These two patches hook into Morphe's existing YouTube extension classes (`PlayerButtonsLayout`, `PlayerButton`, `ShortsPlayerState`, `VideoInformation`, `RememberPlaybackSpeedPatch`, `CustomPlaybackSpeedPatch`, and `Utils`) discovered in the analyzed `classes12.dex` and `classes14.dex` files. Apply them on top of a Morphe-patched YouTube APK (or alongside the base Morphe YouTube patches).

## License

Licensed under the [GNU General Public License v3.0](LICENSE).
