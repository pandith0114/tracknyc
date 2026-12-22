# ADR 7: Optional 3D train view

**Status:** accepted

## Context
The map was flat dots. We want a view where trains read as vehicles moving through the city.

## Decision
A 2D/3D toggle (2D remains the default and the fallback). Reference look: subwaze.io, a custom
three.js scene. We cannot match its renderer on MapLibre + deck.gl, so we recreate the parts that
carry the look:

- **Cars, not boxes.** Each train is a chain of 8 cars. `src/trains/cars.ts` snaps the train to
  its route's polyline (from `/api/lines`) and walks back along it, so cars bend round curves.
  With no geometry for a route it falls back to one car at the reported position.
- **Models.** `scripts/make-train-glb.mjs` generates `car-head.glb`, `car-mid.glb` and
  `car-tail.glb` (stainless shell, doors, lit windows, wheels; cab face with headlamps, or end face with
  tail lamps) and `car-livery.glb` (stripes, tinted to the line or delay colour). No third-party licence.
  A better model must run along +X with Y up and be one car long.
- **Sound.** While the selected train is drawn moving, `web/public/sounds/subway-ride.mp3` loops, with
  volume and rate following its speed (`src/trains/sound.ts`). If the file is missing, a synthesised
  sound plays instead. The clip's rights are NOT cleared: replace it or get permission before publishing.
  "Train sounds" turns it off.
- **Quiet city.** The 3D view swaps to a light basemap (`LIGHT_STYLE_URL`), extrudes buildings and
  draws the tracks as wide graphite ribbons so the trains carry the colour.
- **Ride along.** Selecting a train in 3D flies to ~80 m at 68° pitch, then the camera chases the
  head car (`follow.ts`, exponential smoothing, frame-rate independent). Drag, wheel, Esc, F or
  the Stop button ends it.
- **Ground level only.** Subway depth is not in the feeds, and positions are already estimates
  (ADR 1), so tunnels are not rendered. Bloom, ambient occlusion and time-of-day lighting need a
  custom renderer and are out of scope.
- **Degradation.** If the models fail to load, or the light style cannot be fetched, the page
  falls back to the 2D layers / current style.
- Chosen with `?view=3d|2d` or the toggle; the choice is remembered in `localStorage`.
  Tests and deep links can select a train with `window.dispatchEvent(new CustomEvent('tracknyc:select-train', {detail: id}))`.
