# Moving vehicles on the map: a proposal for the front end

How to animate every train, tram and boat with the backend API (`/api/v1`). The backend sends
**keyframes**: where a vehicle leaves, where it arrives, when, and along which path. The front
end owns the **clock** and works out every position between them, 60 times a second. There is no
"where is vehicle X now" endpoint, and there doesn't need to be: positions follow from the
keyframes with a little arithmetic.

```
 backend (a few requests per minute)              front end (every frame)
 ───────────────────────────────────              ───────────────────────────────
 /stations   once     ─┐                          t = clock.serviceSeconds()
 /days       once      ├─> caches ──────────────> for each leg moving at t:
 /movements  per 15 min│                            share of time  f = (t - departS) / (arriveS - departS)
 /paths      new ids   ┘                            share of way   d = motion(f)
                                                     position      = point at d × length along the path
```

## 1. The data

| Request | When | What the animation uses |
|---|---|---|
| `GET /days` | At start | The dates with data. Pick one; locally there's only `2026-11-20` |
| `GET /stations` | Once, cached | `id → location`, to park a vehicle at a station between two legs |
| `GET /movements?date&from&to` | Per time window | The legs to animate (below) |
| `GET /paths?ids=…` | For ids not seen yet, cached forever | The geometry of each path segment |

### One movement = one leg between two stops

```json
{
  "trip": { "date": "2026-11-20", "id": "85:11:712:001" },
  "displayName": "IC 712",
  "vehicleType": "TRAIN",
  "pathIds": [1, 2],
  "fromStation": { "id": "8503000", "name": "Zürich HB" },
  "toStation":   { "id": "8507000", "name": "Bern" },
  "departS": 34390,
  "arriveS": 37840,
  "motion": "SMOOTH",
  "delayS": 70,
  "estimated": false
}
```

| Field | Meaning for the animation |
|---|---|
| `trip` | Which vehicle. Legs with the same `trip` are the same vehicle, one after the other |
| `departS`, `arriveS` | **Service seconds**: seconds since local midnight of `trip.date`. May go past 86,400 (24:00) for trips after midnight. The vehicle moves strictly between them |
| `pathIds` | The path, in order. Join the segments' coordinates; **empty means a straight line** between the two stations |
| `motion` | The curve from time to distance: `SMOOTH` (speeds up and slows down) or `LINEAR` (constant speed). Use exactly the formulas in section 3, the backend uses the same |
| `fromStation`, `toStation` | Where it is before `departS` and after `arriveS` |
| `delayS` | Seconds late leaving `fromStation` (negative: early); `null` when nothing was measured. For colour or labels, not for the position: the times are already the real ones |
| `estimated` | The **path** is a guess (a straight line, or a segment marked estimated). Draw it differently if you like; the times are not affected |
| `vehicleType`, `displayName` | Icon or model, and label (`IC 712`, `4`, `Train 35970`) |

Facts worth knowing:

- **The times are the real ones** (`ACTUAL`): measured where available, otherwise the plan.
  Cancelled trips and stops are already left out.
- **Legs only cover moving.** While a vehicle waits at a station, from the `arriveS` of one leg
  to the `departS` of the next leg of the same trip, there is no movement: keep it at the station
  (section 4).
- **Stations passed without stopping don't split a leg.** `pathIds` then has several segments,
  e.g. `[1, 2]` for Zürich → Aarau → Bern.
- **Segments always point the right way.** A segment goes from its `fromStation` to its
  `toStation`, and the backend only puts it in a leg going that way. Never reverse coordinates.
- **Coordinates are `[longitude, latitude, heightM]`.** Height is 0 when unknown (phase 1 paths):
  clamp those to the terrain instead of drawing them at sea level.
- **Legs that take 0 seconds are left out** (nothing to animate).

### A window returns every leg moving at some moment inside it

`/movements?from=08:00&to=08:15` returns every leg with `departS < 08:15` and `arriveS > 08:00`.
A leg that crosses the boundary comes back in **both** neighbouring windows, so de-duplicate by
`trip.date + trip.id + departS`. The window can be at most 3 hours, but keep it short: one hour
of all of Switzerland without buses is about 23,000 legs and 8 MB.

## 2. The clock

The front end owns time. The backend never knows "now"; it only answers "what moves between
`from` and `to`".

```ts
/** Playback time in service seconds of one day: pausable, seekable, any speed. */
class PlaybackClock {
  private baseS: number            // service seconds at the last (re)start
  private baseMs = performance.now()
  speed = 1                        // 60 = one minute per second
  paused = false

  constructor(startS: number) { this.baseS = startS }

  serviceSeconds(): number {
    if (this.paused) return this.baseS
    return this.baseS + ((performance.now() - this.baseMs) / 1000) * this.speed
  }
  seek(seconds: number) { this.baseS = seconds; this.baseMs = performance.now() }
  setSpeed(speed: number) { this.seek(this.serviceSeconds()); this.speed = speed }
}
```

To start at a wall-clock time, use `clockToMinutes("08:00") * 60` from `src/lib/api/time.ts`.
"Live" (today, now) is `(Date.now() - localMidnight) / 1000`; it is off by an hour only on the
two daylight-saving days.

## 3. The position on a leg

Three steps, the same as the backend's `Leg.pointAt`:

```ts
const MOTION: Record<MotionProfile, (f: number) => number> = {
  LINEAR: (f) => f,
  SMOOTH: (f) => f * f * (3 - 2 * f),     // smoothstep: half the time is half the way
}

function positionOnLeg(leg: PreparedLeg, t: number): Coordinate {
  const duration = leg.arriveS - leg.departS                 // > 0, zero-time legs never arrive
  const timeShare = clamp((t - leg.departS) / duration, 0, 1)
  const wayShare = MOTION[leg.motion](timeShare)
  return leg.path.pointAt(wayShare * leg.path.lengthM)
}
```

`leg.path` is the joined geometry, prepared **once** when the leg arrives, not every frame:

```ts
/** A polyline with the distance from its start to every point, so pointAt is a binary search. */
class Polyline {
  readonly lengthM: number
  private readonly cumulativeM: number[]

  constructor(readonly points: Coordinate[]) {                // [lon, lat, h]
    this.cumulativeM = [0]
    for (let i = 1; i < points.length; i++) {
      this.cumulativeM.push(this.cumulativeM[i - 1] + distanceMetres(points[i - 1], points[i]))
    }
    this.lengthM = this.cumulativeM.at(-1) ?? 0
  }

  static join(segments: Coordinate[][]): Polyline {          // a shared joint is kept once
    const points: Coordinate[] = []
    for (const segment of segments) {
      const first = points.length > 0 && samePoint(points.at(-1)!, segment[0]) ? 1 : 0
      points.push(...segment.slice(first))
    }
    return new Polyline(points)
  }

  static straight(from: Location, to: Location): Polyline {
    return new Polyline([toCoordinate(from), toCoordinate(to)])
  }

  pointAt(distanceM: number): Coordinate {
    if (distanceM <= 0 || this.points.length === 1) return this.points[0]
    if (distanceM >= this.lengthM) return this.points.at(-1)!
    const end = firstIndexAbove(this.cumulativeM, distanceM)  // binary search
    const start = end - 1
    const share = (distanceM - this.cumulativeM[start]) / (this.cumulativeM[end] - this.cumulativeM[start])
    return interpolate(this.points[start], this.points[end], share)   // lon, lat and h linearly
  }
}
```

`distanceMetres` already exists in `src/lib/osm/path.ts`. Linear interpolation of longitude and
latitude is accurate enough between the closely spaced points of a path.

## 4. One vehicle across its legs

Group the legs by trip. At time `t` a trip is in exactly one of four states:

| `t` is… | The vehicle | Draw at |
|---|---|---|
| Before its first known `departS` | Not started (or its earlier legs are in a window not loaded yet) | Hidden, or at `fromStation` if the leg is in view |
| Inside a leg (`departS < t < arriveS`) | Moving | `positionOnLeg(leg, t)` |
| Between two legs (`arriveS` of one ≤ `t` ≤ `departS` of the next) | Waiting at a station | The station's location |
| After its last `arriveS` | Arrived | Hidden after a few seconds |

```ts
type VehicleTrack = { key: string; label: string; type: VehicleType; legs: PreparedLeg[] }  // legs by departS

function positionOf(track: VehicleTrack, t: number, stations: Map<string, Station>) {
  const i = lastIndexWhere(track.legs, (leg) => leg.departS < t)   // binary search
  if (i < 0) return undefined                                       // not started
  const leg = track.legs[i]
  if (t < leg.arriveS) return positionOnLeg(leg, t)                 // moving
  const next = track.legs[i + 1]
  if (next && t <= next.departS) return stations.get(leg.toStation.id)?.location   // waiting
  return t - leg.arriveS < 5 ? stations.get(leg.toStation.id)?.location : undefined  // arrived
}
```

## 5. Loading windows ahead of the clock

```ts
const WINDOW_S = 15 * 60

class MovementFeed {
  private loadedUntil: number
  private loading?: Promise<void>
  readonly tracks = new Map<string, VehicleTrack>()     // trip key → track
  private seenLegs = new Set<string>()                  // trip key + departS

  /** Call every frame; it loads at most one window at a time. */
  keepAhead(t: number, speed: number) {
    const lookaheadS = Math.max(WINDOW_S / 2, speed * 20)   // 20 s of real time ahead
    if (!this.loading && t + lookaheadS > this.loadedUntil) {
      this.loading = this.load(this.loadedUntil, this.loadedUntil + WINDOW_S)
        .finally(() => (this.loading = undefined))
    }
  }

  private async load(fromS: number, toS: number) {
    const movements = await listMovements({ date, from: toClockText(fromS), to: toClockText(toS) })
    const newPathIds = movements.flatMap((m) => m.pathIds).filter((id) => !pathCache.has(id))
    await loadPaths(newPathIds)                          // /paths in batches of 200, cached
    for (const movement of movements) this.add(movement) // de-duplicate, prepare the polyline
    this.loadedUntil = toS
  }
}
```

- `toClockText(s)` is `minutesToClock(Math.floor(s / 60))` from `time.ts` (it goes past `24:00`
  on purpose, like the API).
- **Seek** (the user jumps in time): clear `tracks` and `seenLegs`, set `loadedUntil` to the new
  time rounded down to the window, and load. Legs that started before the window still arrive,
  because a window returns every leg moving inside it.
- **Forget** tracks whose last `arriveS` is more than a few minutes behind the clock, so memory
  stays flat over a long session.
- Cache the paths by id for the whole session: they don't change.

## 6. Drawing in Cesium

Thousands of vehicles at once: use **one** `PointPrimitiveCollection` (or `BillboardCollection`
for icons) on `viewer.scene.primitives`, not one `Entity` per vehicle, and move the primitives in a
single `preRender` callback.

```ts
const points = viewer.scene.primitives.add(new PointPrimitiveCollection())
const drawn = new Map<string, PointPrimitive>()

viewer.scene.preRender.addEventListener(() => {
  const t = clock.serviceSeconds()
  feed.keepAhead(t, clock.speed)
  for (const track of feed.tracks.values()) {
    const at = positionOf(track, t, stations)
    let point = drawn.get(track.key)
    if (!at) { if (point) point.show = false; continue }
    point ??= addPoint(points, track)                       // colour by vehicleType
    point.show = true
    point.position = Cartesian3.fromDegrees(at[0], at[1], at[2], undefined, point.position)
  }
})
```

- **Heights:** when a path has height 0 (unknown), sample the terrain or set the point's
  `heightReference` to clamp it to the ground. Real heights come with the phase 2 paths.
- **Only what's visible:** later, skip tracks outside the camera's rectangle before computing
  their position. A `bbox` filter on `/movements` is the backend's half of this (section 8).
- **Clicks:** `scene.pick` returns the primitive; keep `primitive.id = track.key` to find the trip
  and show its `displayName`, `delayS` and stations in the drawer.

## 7. Where this fits in `d101_web`

| File | Content |
|---|---|
| `src/lib/playback/clock.ts` | `PlaybackClock` |
| `src/lib/playback/polyline.ts` | `Polyline`, `MOTION`, `positionOnLeg` |
| `src/lib/playback/feed.ts` | `MovementFeed`: windows, de-duplication, path cache, tracks |
| `src/lib/playback/vehicles.ts` | `positionOf`, the four states |
| `src/components/vehicles-layer.tsx` | The Cesium collection and the `preRender` loop, given the viewer from `swiss-map.tsx` |
| `src/lib/api/*` | Already there: `listMovements`, `listPaths` (batched), `loadStations`, `time.ts` |

A first version in this order, each step visible on the map:

1. **One fixed window, no clock:** load 08:00–08:15, draw each vehicle at the middle of its leg.
2. **The clock and `positionOnLeg`:** vehicles move.
3. **Waiting at stations:** the four states.
4. **`MovementFeed`:** play for an hour without gaps; seek.
5. **Speed control and the drawer on click.**

`polyline.ts` and `vehicles.ts` are pure functions: test them with Vitest without a map
(e.g. at `departS` the position is the first point, at the middle of a `SMOOTH` leg it is half the
length, between two legs it is the station).

## 8. Open questions for the front end

1. **Filters.** Do you want the backend to filter `/movements` by `vehicleTypes` and by `bbox`
   (only legs that touch the visible map)? Both shrink the responses a lot; tell us which first.
2. **Window size.** Is 15 minutes right for your playback speeds? We can raise or lower the 3-hour
   limit.
3. **Live vs replay.** The data is a past day. Do you want "now" on the clock of that day, or a
   free replay with a start time and speed?
4. **Waiting at stations.** Should a vehicle that has arrived disappear at once, or stay a moment?
5. **Anything missing** from a movement that you need for the drawer or the icons (platform, line
   colour, operator)?
