# Third-party software and licenses

- AndroidX Media3 / ExoPlayer: Apache License 2.0.
- OkHttp: Apache License 2.0.
- Kotlin and AndroidX dependencies retain their respective licenses.

## Subtitle synchronization engine

The speech meter and subtitle-fitting implementation in:
- `app/src/main/java/com/example/subtitleplayer/SpeechMeter.java`
- `app/src/main/java/com/example/subtitleplayer/SubSync.java`

are adapted from [AnantPlay/android](https://github.com/AnantPlay/android), files `SpeechMeter.java` and `SubSync.java`. The source project is MIT licensed. Its copyright and permission notice are preserved in [LICENSES/ANANTPLAY-MIT.txt](LICENSES/ANANTPLAY-MIT.txt). Package names and public visibility were adjusted for integration; the original algorithm comments are retained.

## Interface inspiration

The dark, rounded, glass-inspired visual direction takes inspiration from the public presentation of [REX Player](https://github.com/mpvRex/REX-Player). No REX Player source code, artwork, icons, or proprietary assets are copied into this project. REX Player is distributed under Apache License 2.0.

This project is independent and is not affiliated with or endorsed by AnantPlay or the REX Player developers.
