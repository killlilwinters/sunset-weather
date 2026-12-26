<p align="center">
  <img src="docs/icon.png" width="112" height="112" alt="Spark Weather app icon" />
</p>

<h1 align="center">Spark Weather</h1>

<p align="center">
  A pixel-art recreation of the iOS 27 Weather app for Android, with real Liquid Glass.
</p>

<p align="center">
  <a href="https://github.com/killlilwinters/spark-weather/releases"><img src="https://img.shields.io/badge/Android-13%2B-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 13+" /></a>
  <img src="https://img.shields.io/badge/Kotlin-Compose%20%2B%20AGSL-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin, Jetpack Compose, and AGSL" />
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-5B8DEF?style=flat-square" alt="MIT License" /></a>
</p>

<p align="center">
  <img src="docs/screenshots/pixel-2_5x.png" width="265" alt="Sunny daytime sky over Tokyo with frosted Liquid Glass cards and dock buttons" />
  <img src="docs/screenshots/hero-storm.png" width="265" alt="Thunderstorm sky with a stepped-leader lightning bolt illuminating the clouds" />
  <img src="docs/screenshots/hero-moon.png" width="265" alt="Real-geography 3D pixelated Moon detail sheet with interactive haptic dial" />
</p>

<p align="center"><sub>Sunny sky, thunderstorm bolt (both previewed via Display Lab), and the 3D pixelated Moon sheet.</sub></p>

---

Spark Weather draws everything on one virtual pixel grid—clouds, rain, snow, lightning, the 3D Moon, maps, and refractive glass—with stepped edges and 8×8 Bayer dithering instead of smooth gradients. No accounts, no tracking, and no API keys.

## What's Inside

### Liquid Glass

Cards frost a shared blurred copy of the sky while keeping their titles pinned as they scroll under the header. Floating buttons, menus, capsules, switches, and the hourly selector bubble refract the real scene behind them on the pixel grid, bending text and icons at their rims and lighting up towards your finger.

<p align="center">
  <img src="docs/screenshots/glass-selector.gif" width="480" alt="Animation of dragging the Liquid Glass selector bubble across the hourly forecast icons" />
</p>

<p align="center">
  <img src="docs/screenshots/glass-cards.png" width="280" alt="Scrolled forecast cards over Tokyo with Liquid Glass dock buttons refracting the cards behind them" />
</p>

### Bayer-Dithered Sky & Pixel Size

Every sky uses an 8×8 ordered Bayer matrix over curated colour ramps. In **Settings → Pixel Size**, you can pick how fine or chunky the virtual pixel grid is—from **1×** (2 px) to **4×** (8 px), with **2.5×** (5 px) as the default. Speeds, sway, and spacing stay consistent on screen at every scale.

<p align="center">
  <img src="docs/screenshots/pixel-1x.png" width="265" alt="Tokyo weather screen rendered at 1x pixel size (2 screen pixels per cell)" />
  <img src="docs/screenshots/pixel-2_5x.png" width="265" alt="Tokyo weather screen rendered at the default 2.5x pixel size (5 screen pixels per cell)" />
  <img src="docs/screenshots/pixel-4x.png" width="265" alt="Tokyo weather screen rendered at 4x pixel size (8 screen pixels per cell)" />
</p>

<p align="center"><sub>Same screen at <b>1×</b> (2 px), <b>2.5×</b> (5 px, default), and <b>4×</b> (8 px).</sub></p>

### Weather That Moves Between Cities

Swipe across your saved cities and the sky transforms in stages with your finger: precipitation clears, the sun or moon and ambient light shift, clouds gather or thin out, and the next city's rain or snow begins. You can also move a finger along the dots in the dock to run through your cities, with a light tick for each. When a city's weather changes in place, it transitions through the same stages.

The city list is just as alive: every card shows that city's own sky, with drifting clouds, twinkling stars, falling rain and snow, and flashes of lightning.

In the city list, swipe a card to the left to delete that city, or choose **Edit List** from the `•••` menu to reorder your cities. The cards and their controls move as one.

<p align="center">
  <img src="docs/screenshots/pixel-2_5x.png" width="265" alt="Clear daytime sky with sunlit clouds" />
  <img src="docs/screenshots/city-sunset.png" width="265" alt="Warm sunset sky with low sun and dithered cloud bands" />
  <img src="docs/screenshots/city-night.png" width="265" alt="Clear night sky with dithered stars and moon" />
</p>

<p align="center"><sub>Day, sunset, and clear night skies rendered on the same shader (weather states previewed via Display Lab).</sub></p>

### Storms & Cloud-Scattered Lightning

Thunderstorms mostly flash inside the clouds, with roughly one in five strikes breaking out as a bolt. Each bolt grows downward as a branching stepped leader before the bright return stroke races back up the channel, lighting surrounding cloud layers and nearby glass along with a brief thunder haptic.

<p align="center">
  <img src="docs/screenshots/storm-lightning.gif" width="280" alt="Animation of a branching lightning strike lighting up storm clouds on the pixel grid" />
</p>

<p align="center"><sub>Lightning strike triggered via Display Lab.</sub></p>

### Tilt, Water on the Glass & Frozen Buttons

- **Gravity Effects:** Rain and snow fall along the sideways tilt of your phone. Hold the phone above you with the screen facing down and drops land on the inside of the glass—splashing, pinning until they grow heavy enough to slide, refracting the scene behind them, and tapping lightly through haptics. Snowflakes melt from their tips into small droplets. The cards are glass too: they keep their content dry, and the water runs on behind their frost as a soft blur.
- **Frozen Glass:** When a city is below 0 °C, the glass buttons in its dock ice over. Pull a button firmly past a normal tap to crack the frost for the rest of the session.

<p align="center">
  <img src="docs/screenshots/snow-tilt.png" width="280" alt="Snow falling at an angle with tilted phone pose and accumulating along card tops" />
  <img src="docs/screenshots/rain-glass.png" width="280" alt="Raindrops beading and sliding on the inside of the glass when the phone faces downward" />
</p>

<p align="center">
  <img src="docs/screenshots/frozen-dock.png" width="360" alt="Close-up of frosted Liquid Glass dock buttons iced over below 0 degrees Celsius" />
</p>

<p align="center"><sub>Tilted snow, water beading on the inside of the glass, and frozen dock buttons (poses and freezing temperature previewed via Display Lab).</sub></p>

### Pixelated Weather Map

Tap the map card to morph into a full-screen interactive map rendered from OpenFreeMap vector tiles and Open-Meteo forecast grids. Switch between **Precipitation** (hourly, plus 15-minute resolution where supported), **Temperature**, **Wind** (animated streaks), and **Air Quality**, scrub the timeline, and watch snow twinkle or storm cells flash inside precipitation.

<p align="center">
  <img src="docs/screenshots/weather-map.png" width="280" alt="Full-screen pixelated weather map over Tokyo with Liquid Glass controls and timeline" />
</p>

### 3D Moon & Detail Sheets

- **Moon:** An analytic ray-sphere Moon with real near-side maria, craters, Tycho and Copernicus ejecta rays, and Earthshine, tilted for your location. Spin the haptic dial or pick any date in the calendar to inspect phases, illumination, and rise/set times across the year.
- **Detail sheets:** Tap any metric card—Air Quality, Feels Like / Conditions, Wind, Sun Path, UV Index, Averages (compared against 1970–present ERA5 climate normals), Precipitation, Visibility, Humidity, or Pressure—for hourly charts, day strips, and comparisons.

<p align="center">
  <img src="docs/screenshots/hero-moon.png" width="265" alt="3D pixelated Moon detail sheet with phase dial and lunar data" />
  <img src="docs/screenshots/detail-sheet.png" width="265" alt="Averages detail sheet showing pixelated normal temperature band and monthly summary" />
  <img src="docs/screenshots/detail-sun.png" width="265" alt="Sunrise detail sheet showing pixelated solar elevation curve and daylight times" />
</p>

### Home-Screen Widgets

Three resizable pixel-art home-screen widgets—**Weather · Small**, **Weather · Hourly**, and **Weather · Forecast**—rendered cleanly to bitmaps from your cached forecasts and refreshed in the background.

### Settings & Accessibility

**Languages:** English, Ukrainian, Belarusian, Chinese (Simplified), Czech, Dutch, Estonian, French, German, Italian, Japanese, Kazakh, Korean, Latvian, Lithuanian, Norwegian, Polish, Portuguese, Slovak, Spanish (Spain and Latin America), Swedish and Turkish. Spark follows the phone's language, or the one chosen for it in Android's app settings. Corrections by native speakers are welcome.

Open **Settings** from the city list's `•••` menu to adjust **Easier-to-Read Text** (switches smaller labels from DotGothic16 to Inter while keeping pixelated headings), **Glass Opacity** (from clear to frosted), **Pixel Size** (1×–4×), **Vibrations**, **Frozen Glass**, **Gravity Effects**, and **HDR (Experimental)**.

Spark Weather follows Android's **Remove animations** setting (replacing morphs, stretches, lightning flashes, tilt/water-on-glass, and animated map overlays with calm fades) and includes TalkBack descriptions, roles, state announcements, and 48 dp touch targets across controls and widgets.

<p align="center">
  <img src="docs/screenshots/settings-accessibility.png" width="280" alt="Spark Weather Settings sheet with readability, HDR, vibrations, immersive effects, glass opacity, and pixel size controls" />
</p>

---

## How It Works

- **One virtual pixel grid:** All shaders are written in Android's AGSL (`RuntimeShader`), evaluated at virtual resolution (one fragment per virtual pixel), and enlarged with nearest-neighbour scaling. Plain UI shapes step their corners in whole cells.
- **8×8 Bayer dithering:** Sky gradients, clouds, the 3D Moon, map overlays, and glass lighting are quantised through an 8×8 ordered Bayer matrix into stepped tonal ramps instead of smooth blends.
- **Real-scene Liquid Glass:** Cards sample a compact, shared hardware-blurred copy of the sky so scrolling stays cheap. Floating buttons, menus, capsules, and the lifted selector lens refract the live rendered scene underneath them, with subtle chromatic separation only on lifted lenses.
- **Cloud light scattering:** Sunlight, moonlight, and lightning scatter through clouds using Beer-Lambert optical depth attenuation, Henyey-Greenstein forward scattering, and multi-scattering octaves. For lightning, the scattered light field is computed once per strike on a background thread into a coarse map that the sky shader multiplies by cloud density.
- **Stepped-leader lightning:** Bolts grow procedurally from a seed as branching stepped leaders; each raster cell records leader and return-stroke arrival times so animation only compares against the clock.
- **Drop physics & optics:** Water on the glass runs a fixed-timestep (1/120 s) simulation with contact-line pinning and mass conservation. Refraction, total internal reflection, and Fresnel highlights are solved per virtual cell on the CPU and looked up by a lightweight AGSL pass.
- **HDR (Experimental):** Off by default and available only on phones running Android 15 or newer that offer HDR headroom and wide colour gamut to apps. When enabled, only light sources (sun, moon, stars, lightning), their light in glass and clouds, touched glass, and storm flashes and the brightest snowflakes on the map rise above SDR white; SDR output remains identical. While it is on, **HDR Intensity** sets how far above white that light goes. 100% is the default look, and the slider ends where the phone's display reaches its limit, at 300% at most.

---

## Install

### Download APK

Prebuilt APKs for **Android 13 (API 33) or newer** are published on the [GitHub Releases](https://github.com/killlilwinters/spark-weather/releases) page.

### Build from Source

Requires **JDK 21** and the **Android SDK** (`compileSdk` 37.1, `minSdk` 33).

```bash
git clone https://github.com/killlilwinters/spark-weather.git
cd spark-weather

# Build a debug APK and run unit tests
./gradlew --parallel :app:assembleDebug testDebugUnitTest

# Or build an optimised release APK with Display Lab (signed with your debug key)
./gradlew :app:assembleRelease -PdisplayLab=true
adb install -r app/build/outputs/apk/release/app-release.apk
adb shell cmd package compile -m speed -f com.sparkweather.app
```

---

## Privacy, Data & Credits

### Privacy

Spark Weather has **no accounts, no analytics, no ads, and no API keys**.

- **Location:** Optional coarse location (`ACCESS_COARSE_LOCATION`) is used only if you enable **My Location**. City names are resolved using Android's on-device Geocoder.
- **Open-Meteo:** Requests send only the coordinates of your saved cities (and map lattice points when you open the map) to `api.open-meteo.com`, `air-quality-api.open-meteo.com`, `marine-api.open-meteo.com` (to check for nearby wave forecasts), and `archive-api.open-meteo.com` (when viewing climate Averages), plus search text to `geocoding-api.open-meteo.com` when searching for a city. Forecasts, detail data, climate history, and map grids are cached locally to keep traffic low. Wave forecasts are reused for three hours; an empty marine lookup is cached for a day.
- **OpenFreeMap:** Viewing the map fetches vector tiles by tile coordinates from `tiles.openfreemap.org`, cached locally on disk.
- **On-device:** Sun and moon astronomy is calculated locally; airport search uses a bundled offline table. **Open in Maps** hands coordinates to your maps app only when you tap it.

### Credits

- **[Open-Meteo](https://open-meteo.com/)** — Weather and marine forecasts, air quality (CAMS), ERA5 historical archive, and geocoding (data licensed under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/); free API for non-commercial use).
- **[OpenFreeMap](https://openfreemap.org/)** — Vector map tiles ([MIT](https://github.com/hyperknot/openfreemap/blob/main/LICENSE.md)), using the **[OpenMapTiles](https://www.openmaptiles.org/)** schema (© OpenMapTiles, [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)) and **[OpenStreetMap](https://www.openstreetmap.org/copyright)** data (© OpenStreetMap contributors, [ODbL](https://opendatacommons.org/licenses/odbl/)).
- **[commons-suncalc](https://github.com/shred/commons-suncalc)** — On-device sun and moon astronomy ([Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0)).
- **[OurAirports](https://ourairports.com/data/)** — Bundled airport search dataset (Public Domain).
- **Fonts** (all licensed under the [SIL Open Font License 1.1](https://openfontlicense.org/)): **[DotGothic16](https://github.com/fontworks-fonts/DotGothic16)** (extended for Spark: Cyrillic at Latin width, Latin letters with marks, and Korean and simplified Chinese characters from [GNU Unifont](https://unifoundry.com/unifont/)), **[Inter](https://rsms.me/inter/)**, **[Silkscreen](https://github.com/googlefonts/silkscreen)**, and bundled **[Pixelify Sans](https://github.com/eifetx/Pixelify-Sans)**.

---

Developed by Opus 5.6, Gemini 4 Neon, and Fable 5.2.

## Contributing & License

If you'd like to contribute, read [AGENTS.md](AGENTS.md) first—it explains the pixel-grid rules, Liquid Glass components, and verification checks used across the project.

Released under the [MIT License](LICENSE).

Spark Weather is an independent open-source project and is not affiliated with or endorsed by Apple.
