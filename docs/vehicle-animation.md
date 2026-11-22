# Moving a train on the map: the API, step by step

How the front end gets a vehicle moving with the backend API (`/api/v1`), following one real train
through the real responses: **IC 712 St. Gallen → Zürich HB** on 20 Nov 2026, from the local copy
of the data group's database (`docker compose up -d`, `./mvnw spring-boot:run`).

The backend never sends "where is the train now". It sends **keyframes**: where a vehicle leaves,
where it arrives, when, and along which path. The front end owns the **clock** and works out the
position in between on every frame.

```
start         /days  ──>  /stations                          (once)
per 15 min    /movements?date&from&to  ──>  /paths?ids=<new ids only>
per frame     clock → time share → motion curve → point on the path → move the dot   (no network)
```

## 1. `GET /api/v1/days`: which days have data

Fetched once, at start.

```json
{"dates": ["2026-11-20"]}
```

**Use:** choose the day to play, here `2026-11-20`. Don't assume "today": the data is past days
(locally only this one).

## 2. `GET /api/v1/stations`: every station

Fetched once at start and kept in memory (2,233 stations locally, about 280 KB).

```json
[
  { "id": "8503000", "name": "Zürich HB",
    "location": { "longitude": 8.5402123491, "latitude": 47.37817667422, "heightM": 407.7 } },
  { "id": "8506302", "name": "St. Gallen",
    "location": { "longitude": 9.36989666272, "latitude": 47.4231789499, "heightM": 669.6 } }
]
```

**Use:** a `Map<id, location>`. Needed to place a vehicle **while it waits at a station**, between
two legs, and to draw the stations.

`heightM` is the station's official elevation (atlas Service Points, `stations.elevation`). The
paths in step 4 take their heights from it too. The database stores it as a 4-byte float, so it
comes out as `669.5999755859375` for 669.6 m: round it if you show it.

## 3. `GET /api/v1/movements?date=2026-11-20&from=08:00&to=08:15`: what moves in this window

Fetched for every 15 minutes of playback, ahead of the clock. This window returns 6,369 legs; the
IC 712's is:

```json
{
  "trip": { "date": "2026-11-20", "id": "ch:1:sjyid:100001:712-001" },
  "displayName": "IC 712",
  "vehicleType": "TRAIN",
  "pathIds": [7868, 7756, 7754, 7752, 7746, 7457, 3447, 3419],
  "fromStation": { "id": "8506302", "name": "St. Gallen" },
  "toStation":   { "id": "8503000", "name": "Zürich HB" },
  "departS": 29220,
  "arriveS": 33720,
  "motion": "SMOOTH",
  "delayS": null,
  "estimated": true
}
```

**Use:**

| Field | Meaning |
|---|---|
| `trip` | Which vehicle. All its legs share it |
| `departS`, `arriveS` | **Service seconds**, seconds since local midnight of `trip.date`: it leaves St. Gallen at 29220 (08:07) and reaches Zürich at 33720 (09:22). Can go past 86,400 (24:00) for trips after midnight |
| `pathIds` | The route: 8 segments **in order**. It passes 7 stations without stopping, so it is still one leg. Empty means a straight line between the two stations |
| `motion` | The speed curve: `SMOOTH` (speeds up, brakes) or `LINEAR` (constant speed) |
| `delayS` | Seconds late leaving `fromStation`; `null` when nothing was measured. For colour or labels only: the times are already the real ones |
| `estimated` | The **path** is a guess (straight lines, phase 1). The times are not affected |
| `displayName`, `vehicleType` | Label and icon |

A leg is returned by **every window it is moving in**: this one comes back in the 09:15–09:30
window too. De-duplicate by `trip.id + departS`.

## 4. `GET /api/v1/paths?ids=7868,7756,7754,…`: the shape of the route

Fetched for the path ids not seen before (in batches of up to 200), then cached for the whole
session: paths don't change.

```json
[
  { "id": 7868, "fromStation": "8506302", "toStation": "8506210",
    "network": "RAIL", "estimated": true, "hasTunnel": false,
    "coordinates": [[9.369897, 47.423179, 669.6], [9.253051, 47.411832, 637.9]] },
  { "id": 7756, "fromStation": "8506210", "toStation": "8506209",
    "network": "RAIL", "estimated": true, "hasTunnel": false,
    "coordinates": [[9.253051, 47.411832, 637.9], [9.189786, 47.415189, 610.7]] },
  …
  { "id": 3419, "fromStation": "8503006", "toStation": "8503000",
    "network": "RAIL", "estimated": true, "hasTunnel": false,
    "coordinates": [[8.54414, 47.41153, 441.7], [8.540212, 47.378177, 407.7]] }
]
```

(Heights rounded here; the API sends them as in step 2.) The route goes down from St. Gallen
(669.6 m) through Gossau (637.9 m) and Flawil (610.7 m) to Zürich Oerlikon (441.7 m) and Zürich HB
(407.7 m).

**Use:** join the 8 segments' `coordinates` in the order of `pathIds`, keeping each shared point
once (the end of 7868 is the start of 7756). That is one polyline **from St. Gallen to Zürich
HB**. Measure its length once, keeping the distance from the start to every point.

- Coordinates are `[longitude, latitude, heightM]`. Segments always point in the direction of
  travel: never reverse them.
- **Where the heights come from.** The data group's `path_segments.points` holds
  `[lon, lat]` or `[lon, lat, height]`. Phase 1 paths have no height, so the backend fills it from
  the two stations' elevations: the start station's height at the first point, the end station's
  at the last, and points in between in proportion to how far along they are. A height the data
  does have is sent as it is. Every point always has three numbers.
- **The heights are still a straight line** between two stations: on a hilly route the vehicle
  passes through hills or floats above valleys. Clamp vehicles to the terrain until the phase 2
  paths (real geometry and heights from OpenStreetMap) arrive.

## 5. Every frame: no request, just arithmetic

Say the clock shows **08:30**, which is `t = 30600`:

```
time share   f = (t − departS) / (arriveS − departS) = (30600 − 29220) / 4500 = 0.307
way share    d = f² × (3 − 2f)      (SMOOTH; LINEAR is d = f)          = 0.224
position     the point 22.4 % of the way along the joined polyline → move the dot there
```

The point is found by walking the polyline: the two points whose distances from the start
surround `d × length`, then interpolating longitude, latitude and height between them. On the first
segment, St. Gallen (669.6 m) → Gossau (637.9 m), a train halfway along is at about 653.8 m.

```ts
// runs on every frame (Cesium: viewer.scene.preRender)
const t = clock.serviceSeconds()
for (const leg of legsMovingAt(t)) {                                    // departS < t < arriveS
  const f = (t - leg.departS) / (leg.arriveS - leg.departS)
  const d = leg.motion === "SMOOTH" ? f * f * (3 - 2 * f) : f
  const [lon, lat, h] = leg.path.pointAt(d * leg.path.lengthM)
  dotFor(leg.trip).position = Cartesian3.fromDegrees(lon, lat, h)
}
```

One frame later `t` is a little larger and the dot moves a little further. At 09:22 it reaches
Zürich HB. If the trip has another leg, it **waits at Zürich's location** (from `/stations`) until
that leg's `departS`: legs only cover moving, so without this a vehicle disappears at every stop.

## Checklist

- `/days` and `/stations` once; `/paths` only for new ids, cached.
- `/movements` in 15-minute windows, loaded before the clock gets there; de-duplicate legs.
- Group legs by `trip`: moving inside a leg, at the station between two legs, hidden before the
  first and after the last.
- Use exactly the `SMOOTH` and `LINEAR` formulas above: the backend uses the same.
- Path heights are the stations' heights joined by straight lines: clamp to the terrain until the
  phase 2 paths arrive.
- Many vehicles: one Cesium `PointPrimitiveCollection` (or `BillboardCollection`) and one
  per-frame loop, not one `Entity` per vehicle.
