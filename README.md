# Altimeter

Two steam gauges for the barometer in your Android phone: air pressure on top, altitude below. It sets itself from the
nearest airport weather report, records altitude with the screen off, and plots it.

**Download the APK and read more at [baro.unclemoke.com](https://baro.unclemoke.com).** Needs Android 10 or newer and a
phone with a barometer.

<img src="docs/day.webp" width="200" alt="Barometer and altimeter dials"> <img src="docs/night.webp" width="200" alt="The dials in night colors"> <img src="docs/altitude.webp" width="200" alt="Altitude plot"> <img src="docs/climb.webp" width="200" alt="Climb rate plot">

This is a vibe coding project by [Michael Kelzenberg](http://www.kelzenberg.net), created by Claude Opus 5.6. It works
on my phone, which is the extent of my ambition. Your mileage may vary.

**Not for flying.** It is not a certified instrument, so don't rely on it for navigation or safety.

## Building

Plain Kotlin, Android views and Canvas, with no app libraries. You need JDK 17 or newer and the Android SDK (platform 37).

```
./gradlew testDebugUnitTest assembleDebug
```

The APK lands in `app/build/outputs/apk/debug/`. Release builds are unsigned unless you add your own key in `signing/`
(see `app/build.gradle.kts`).

## Finding your way around

All in `app/src/main/java/org/steamgauge/baro/`:

- `Atmos.kt`: pressure and altitude maths, rolling digits, sunset
- `Metar.kt`, `Sensing.kt`: airport reports, barometer, GPS
- `BaroService.kt`: recording and the floating readout
- `Logs.kt`, `Zoom.kt`, `LogActivity.kt`: log files, climb rate, the plot
- `Painter.kt`, `Gauges.kt`: the dials
- `About.kt`: the info panel and update check

`app/src/androidTest` holds two helpers that run on a phone: `Probe` tries the plot's touch gestures and `Shots` makes the
pictures above from invented data.

## License

[MIT](LICENSE). Airport reports come from [aviationweather.gov](https://aviationweather.gov).
