# Rally Copilot Plugin

## Overview

The Rally Copilot plugin adds rally-style turn severity announcements to OsmAnd's navigation system. Instead of (or alongside) the standard "turn left" / "turn slightly right" voice prompts, it announces turns using a numeric severity scale — for example, **"left 4"** or **"right 2 into left 6 over crest"** — providing much richer information about turn sharpness, especially valuable for rural and curvy-road driving.

The feature runs **alongside** standard turn announcements (not replacing them) and can be quickly toggled on/off via a HUD button, making it easy to suppress in city driving and enable on rural roads.

---

## High-Level Description

### Severity Scale

Turns are graded on a **1–6 scale** based on cumulative bearing change computed from route geometry:

| Severity | Bearing Change | Example |
|----------|---------------|---------|
| 1 | 5–15° | Gentle bend, almost straight |
| 2 | 15–30° | Mild corner |
| 3 | 30–60° | Moderate turn |
| 4 | 60–90° | Standard turn |
| 5 | 90–120° | Sharp turn |
| 6 | >120° | Very sharp / hairpin |

Two special labels override the numeric severity when applicable:

- **Square** — close to exactly 90° (80–100° bearing change)
- **Hairpin** — extreme direction reversal (>150°)

### Elevation Hazards

When route elevation data is available, the system can detect:

- **Crest** — elevation rises then drops within ~100m of the turn (visibility concern over the top)
- **Dip** — sharp elevation drop entering the turn

### Compound Turns

Two turns close together are announced as a single compound instruction:

- **"into"** connector — for turns within the *close* threshold (default 60m): `"left 6 into right 2"`
- **"and"** connector — for turns within the *far* threshold (default 150m): `"left 4 and right 1"`

Both thresholds are user-configurable.

### Announcement Example

Full compound prompt: `"left 4 over crest into right 2"`

- Direction: left
- Severity: 4
- Elevation hazard: crest
- Connector: into (close compound)
- Second direction: right
- Second severity: 2

### User-Configurable Settings

| Setting | Default | Description |
|---------|---------|-------------|
| Rally Copilot Enabled | `false` | Master toggle (must be explicitly enabled) |
| Compound Turns | `true` | Enable linked turn announcements |
| Compound Close Threshold | `0.5s` | Time below which two turns use "into" |
| Compound Far Threshold | `2.0s` | Time below which two turns use "and" |
| Elevation Warnings | `true` | Enable crest/dip warnings |

### Quick Toggle

A map HUD QuickAction button allows one-tap toggle of rally prompts — suppress in the city, enable on rural roads.

---

## Implementation Details

### Architecture

```
┌─────────────────────────────────────────────────────────────────┐
│                    RallyCopilotPlugin                            │
│  - Preferences (enabled, compound thresholds, elevation, etc.)   │
│  - Hooks: updateLocation(), newRouteIsCalculated()              │
│  - QuickAction: ToggleRallyCopilotAction                        │
│                                                                  │
│  ┌──────────────────────────────────────────────────────────┐   │
│  │               RallyCopilotAnnouncer                       │   │
│  │  - Pre-computes severity profile on route calculation    │   │
│  │  - On location update, checks TURN_NOW timing           │   │
│  │  - Builds CommandBuilder calls → plays via VoiceRouter   │   │
│  └──────────────────────────────────────────────────────────┘   │
└─────────────────────────────────────────────────────────────────┘

┌─────────────────────────────────────────────────────────────────┐
│                  TurnSeverityComputer (pure Java)                │
│  - Sliding-window bearing computation from RouteSegmentResult   │
│  - Severity grading (1–6 scale)                                  │
│  - Special labels (square, hairpin, crest, dip)                 │
│  - Compound turn detection                                       │
│  - Speed-adaptive window sizing                                  │
└─────────────────────────────────────────────────────────────────┘

┌─────────────────────────────────────────────────────────────────┐
│                  Voice System Integration                        │
│  - CommandBuilder.rallyTurn() / rallyTurn(compound)             │
│  - JsCommandBuilder: JS function call or TTS fallback            │
│  - VoiceRouter.buildStreetName() (new public accessor)          │
│  - en_tts.js: rally_turn() and rally_compound() functions       │
└─────────────────────────────────────────────────────────────────┘
```

### File Listing

#### New Files

| File | Location | Purpose |
|------|----------|---------|
| `TurnSeverityComputer.java` | `OsmAnd-java/.../router/` | Pure-Java severity computation engine |
| `RallyCopilotPlugin.java` | `OsmAnd/.../plugins/rallycopilot/` | Plugin registration, preferences, lifecycle hooks |
| `RallyCopilotAnnouncer.java` | `OsmAnd/.../plugins/rallycopilot/` | Navigation announcement logic |
| `ToggleRallyCopilotAction.java` | `OsmAnd/.../plugins/rallycopilot/actions/` | Quick-action toggle button |

#### Modified Files

| File | Change |
|------|--------|
| `CommandBuilder.java` | Added `C_RALLY_TURN`, `C_RALLY_COMPOUND` constants; two `rallyTurn()` abstract methods |
| `JsCommandBuilder.java` | Implemented `rallyTurn()` with JS function lookup and TTS string fallback |
| `VoiceRouter.java` | Added public `buildStreetName()` wrapping private `getSpeakableStreetName()` |
| `AnnounceTimeDistances.java` | Added `getDefaultSpeed()` getter |
| `PluginsHelper.java` | Registered `RallyCopilotPlugin` in `initPlugins()`; added import |
| `strings.xml` | Added rally copilot UI strings |
| `en_tts.js` | Added `rally_turn()` and `rally_compound()` JS voice functions |

---

### TurnSeverityComputer — Algorithm (v2 — Curvature Profile)

Location: `OsmAnd-java/src/main/java/net/osmand/router/TurnSeverityComputer.java`

#### Pre-computation: Curvature Profile

On route calculation, `computeCurvatureProfile()` walks every point in every `RouteSegmentResult`, computing:
- **Bearing** at each point using `RouteDataObject.directionRoute(point, forward, 5m)`
- **Bearing delta** (change from previous point) in degrees, normalized to [-180, 180]
- **Cumulative distance** from route start
- **Sliding window smoothing** (window size 5): each point's `smoothBearingDelta` is the average of its neighbors' `rawBearingDelta`, reducing route geometry noise

This produces a `List<CurvaturePoint>` with bearing, raw delta, and smooth delta at each route geometry point, stored for runtime use.

#### Pre-computation: Turn Detection

On route calculation, `detectTurns(profile)` runs **once** with a reference speed of ~50 km/h (13.9 m/s). This produces a stable turn list that doesn't shift as speed changes:
1. Computes severity thresholds with `speedFactor = min(1.0, 8.0 / max(13.9, 1.4)) ≈ 0.58`
2. Walks the **smoothed** curvature profile looking for contiguous stretches where `|smoothBearingDelta|` exceeds the minimum threshold
3. Turn ends when smooth bearing delta drops below 50% of minimum threshold, reverses direction (with delta > 30% of minimum), or the turn exceeds `max(80m, 13.9 × 6 ≈ 83m)`
4. For each turn, stores `distanceFromStart` (turn start) and `apexDistanceFromStart` (point of maximum cumulative bearing change) — the apex is used for announcement timing
5. Severity thresholds: `{15, 35, 65, 100, 140, 180}`° with reference speed factor ≈ 0.58

#### Speed-Adaptive Severity Thresholds

The reference speed produces stable turn detections. At runtime, the same thresholds apply since the turn list is fixed:

```java
float speedFactor = min(1.0, 8.0 / max(speed, 1.4));
// Reference speed (13.9 m/s ≈ 50 km/h): speedFactor ≈ 0.58
// → effective thresholds: {8.7, 20, 38, 58, 81, 104}°
```

Minimum bearing delta for turn detection: `max(10°, severityThreshold(1, speed))`. Maximum turn length: `max(80m, speed × 6)`.

#### Compound Turn Detection

`buildCompoundTurns(severities)` uses **distance-based** thresholds (not speed-dependent time):
- **"into"** connector: apex-to-apex distance < `compoundDistClose` (default 15m)
- **"and"** connector: apex-to-apex distance < `compoundDistFar` (default 60m)

These are now fixed distances, not time-normalized. "Into" is for tightly linked chicanes/S-curves, "and" is for sequential turns.

---

### RallyCopilotAnnouncer — Announcement Logic

Location: `OsmAnd/src/net/osmand/plus/plugins/rallycopilot/RallyCopilotAnnouncer.java`

The announcer is **fully independent** from OsmAnd's turn-by-turn directions. It uses the curvature profile to detect turns from route geometry, not from `RouteDirectionInfo` intersections.

#### Route Calculation Hook

`onRouteCalculated(boolean newRoute)`:
- Clears previous state (curvature profile, severity profile, compound turns, route length, last announced apex distance)
- Gets `RouteCalculationResult.getOriginalRoute()` (the list of `RouteSegmentResult`)
- Runs `TurnSeverityComputer.computeCurvatureProfile()` with sliding window smoothing
- Runs `TurnSeverityComputer.detectTurns()` **once** with reference speed (13.9 m/s ≈ 50 km/h) for stable results
- Runs `TurnSeverityComputer.buildCompoundTurns()` if compound turns enabled
- Logs all detected turns with severity, apex distance, and net bearing change
- Caches total route distance from the profile

#### Location Update Hook

`updateLocation(Location location)`:
- Checks preconditions: route is calculated, following mode, player exists, turn list available
- Computes distance from route start using `RouteCalculationResult.getDistanceFromStart()` scaled to curvature profile coordinates
- Walks the severity profile to find the **next turn ahead** within the **lookahead window** (max 50m or 8s×speed)
- Skips turns that have already been announced (tracked by `Set<Integer> announcedProfileIndices`) — this prevents compound turn secondaries from being re-announced separately
- Skips turns whose apex is more than `2s×speed` behind current position (prevents stale announcements when position lags)
- Announces when `distToApex <= max(12m, currentSpeed × 1.5s)` — rally-specific timing with ~1.5 seconds of lead at speed, minimum 12m tolerance for positioning error

#### Lookahead Window

The announcer only searches for turns within `max(50m, currentSpeed × 8s)` ahead. At 50 km/h this is ~110m, at 100 km/h it's ~220m. This prevents announcing turns far in the future and keeps the system responsive.

#### Distance Computation

The announcer uses `RouteCalculationResult.getDistanceFromStart()` (meters traveled from route start) and scales it to the curvature profile's coordinate system:
```
profileDistFromStart = (routeDistFromStart / routeTotalLength) × profileTotalLength
```
This converts the route's distance metric to the profile's distance metric, which is based on `MapUtils.squareRootDist31()` (slightly different from route location distances).

#### Voice Output

`announceRallyTurn()`:
- Gets a `CommandBuilder` from `CommandPlayer.newCommandBuilder()`
- Uses an empty `StreetName` (rally notation doesn't include street names)
- For compound turns, calls `builder.rallyTurn(direction, severity, specialLabel, dist, connector, direction2, severity2, specialLabel2, streetName)`
- For single turns, calls `builder.rallyTurn(direction, severity, specialLabel, dist, streetName)`
- Calls `builder.play()` to dispatch to the TTS/media player

#### Default Voice Suppression

When rally copilot is enabled, default turn-by-turn announcements are suppressed:
- `RallyCopilotPlugin.suppressDefaultTurnAnnouncements()` returns `RALLY_COPILOT_ENABLED`
- `PluginsHelper.shouldSuppressDefaultTurnAnnouncements()` checks all enabled plugins
- `VoiceRouter.updateStatus()` wraps all turn-specific prompts (TURN_NOW, TURN_IN, PREPARE, LONG_PREPARE) with `!suppressTurns` guards
- State machine transitions (`nextStatusAfter`) still advance, so the voice router state doesn't get stuck
- Non-turn announcements (arrival, off-route, speed, continue) are preserved

#### Rally-Specific Announcement Timing

Rally copilot uses its own timing instead of OsmAnd's standard `AnnounceTimeDistances`:
- **Lead distance**: `max(12m, currentSpeed × 1.5s)`
- At 30 km/h (8.3 m/s): announces at 12m (1.4s before) — minimum tolerance dominates
- At 100 km/h (27.8 m/s): announces at 42m (1.5s before)
- At walking speed (1.4 m/s): announces at 12m (8.6s before) — rally notes need GPS tolerance at very low speed

This is significantly shorter than OsmAnd's standard timing (~5s lead at highway speed) and more appropriate for rally-style callouts.

---

### Voice System Integration

#### CommandBuilder Extensions

Two new abstract methods on `CommandBuilder`:

```java
// Single turn
public abstract CommandBuilder rallyTurn(String direction, int severity, String specialLabel,
                                          double dist, StreetName streetName);

// Compound turn
public abstract CommandBuilder rallyTurn(String direction, int severity, String specialLabel,
                                          double dist, String connector, String direction2,
                                          int severity2, String specialLabel2,
                                          StreetName streetName);
```

#### JsCommandBuilder — Three-Tier Fallback

1. **Full JS**: If `rally_compound` / `rally_turn` JS functions exist in the voice provider, call them with structured parameters
2. **Partial JS**: If only `rally_turn` exists, chain two `rally_turn` calls with `then()` connector
3. **TTS fallback**: If no JS functions exist, generate plain English strings: `"left 4"`, `"left 4 into right 2 over crest"`

This ensures the feature works with **any** voice provider — new ones can add dedicated JS functions for localized pronunciation, while existing providers gracefully degrade to TTS spelling.

#### Voice Provider JS Functions

Added to `resources/voice/en/en_tts.js`:

```javascript
function rally_turn(direction, severity, specialLabel, dist, streetName) {
    // "left 4, over crest" or "in 200 meters, left 4"
    var label = direction + " " + severity;
    if (specialLabel == "square") label = direction + " square";
    if (specialLabel == "hairpin") label = direction + " hairpin";
    if (specialLabel == "crest") label += ", over crest";
    if (specialLabel == "dip") label += ", into dip";
    if (dist > 0) return dictionary["in"] + " " + distance(dist) + ", " + label + turn_street(streetName);
    return label + turn_street(streetName);
}

function rally_compound(direction, severity, specialLabel, dist, connector,
                        direction2, severity2, specialLabel2, streetName) {
    // "left 4 into right 2" or "in 200 meters, left 4 into right 2 over crest"
    // ...builds compound string using both labels and connector
}
```

#### Pre-Recorded Audio Support (Future)

The fallback mechanism makes it straightforward to create a dedicated `rally-en` voice provider directory with pre-recorded `.ogg` files for each severity number ("1" through "6"), direction ("left", "right"), special labels ("square", "hairpin", "crest", "dip"), and connectors ("into", "and"). The `isJsCommandExists()` check in `JsCommandBuilder` provides a clean point for this extension.

---

### Plugin Architecture

#### RallyCopilotPlugin

Extends `OsmandPlugin` with:

- **Preferences** (all profile-dependent via `.makeProfile()`):
  - `RALLY_COPILOT_ENABLED` — BooleanPreference, default false
  - `RALLY_COPILOT_COMPOUND_TURNS` — BooleanPreference, default true
  - `RALLY_COPILOT_COMPOUND_THRESHOLD_CLOSE` — FloatPreference, default 15m (distance between apexes for "into")
  - `RALLY_COPILOT_COMPOUND_THRESHOLD_FAR` — FloatPreference, default 60m (distance between apexes for "and")
  - `RALLY_COPILOT_ELEVATION_WARNINGS` — BooleanPreference, default true
  - `RALLY_COPILOT_ANNOUNCE_TIMING` — StringPreference, default "alongside"

- **Lifecycle hooks**:
  - `updateLocation(Location)` → delegates to `RallyCopilotAnnouncer.updateLocation()`
  - `newRouteIsCalculated(boolean)` → delegates to `RallyCopilotAnnouncer.onRouteCalculated()`
  - `suppressDefaultTurnAnnouncements()` → returns `RALLY_COPILOT_ENABLED` (suppresses VoiceRouter turn prompts when rally copilot is active)

- **QuickAction**: `ToggleRallyCopilotAction` with `TYPE` category `NAVIGATION`
  - `execute()` toggles `RALLY_COPILOT_ENABLED` preference
  - `isActionWithSlash()` returns true when enabled (shows slash overlay on button)

#### Registration

Added to `PluginsHelper.initPlugins()`:
```java
allPlugins.add(new RallyCopilotPlugin(app));
```

---

### Data Flow

```
Route calculated
    │
    ▼
RallyCopilotPlugin.newRouteIsCalculated()
    │
    ▼
RallyCopilotAnnouncer.onRouteCalculated()
    │
    ▼
TurnSeverityComputer.computeCurvatureProfile(routeSegments)
    │  └── For each route geometry point:
    │      ├── Bearing from RouteDataObject.directionRoute()
    │      ├── Bearing delta (change from previous point)
    │      ├── Cumulative distance from route start
    │      └── Sliding window smoothing (window=5)
    │
    ▼
[Curvature profile cached]

Location update
    │
    ▼
RallyCopilotPlugin.updateLocation(location)
    │
    ▼
RallyCopilotAnnouncer.updateLocation(location)
    │
    ├── Check: route calculated? following? player exists? enabled?
    ├── Run detectTurns(curvatureProfile, currentSpeed) → severity list
    ├── Optionally buildCompoundTurns(severities, currentSpeed)
    ├── Compute distanceFromStart (scaled from route to profile coords)
    ├── Find next turn ahead in severity profile
    ├── Skip if already announced (lastAnnouncedIndex)
    ├── Check AnnounceTimeDistances.STATE_TURN_NOW timing
    │
    ▼ (when imminent)
    CommandBuilder.rallyTurn(...) / rallyTurn(compound)
    │
    ▼
    JsCommandBuilder.addCommand()
    │
    ├── JS function exists → call rally_turn()/rally_compound() → TTS string
    └── No JS function → fallback plain English string
    │
    ▼
    CommandPlayer.playCommands() → TTS engine / media player
```

---

### Known Issues (Current State)

- **First turn at very low speed may not announce**: When approaching the first turn at walking speed, the `STATE_TURN_NOW` threshold may be too small. The standard VoiceRouter has similar behavior. May need a dedicated "first turn" announcement or lower threshold.
- **Distance computation approximation**: `computeDistanceFromStart()` scales route distance to curvature profile distance using a ratio. Minor discrepancies between route location distances and segment distances could cause the announcer to announce turns slightly early or late.
- **Severity scale may need calibration**: The thresholds `{15, 35, 65, 100, 140, 180}` at reference speed are best guesses. "Road shifts" (slight lateral offsets where the road realigns) may register as severity 3-4 left-right pairs instead of being ignored. May need a minimum curve length or more aggressive smoothing for very short bearing changes.
- **Simulator lag**: The OsmAnd trip simulator decelerates into turns and can lag on position updates, causing announcements to fire late or at reduced speed. This affects `getDistanceFromStart()` and `currentSpeed`. Real-world use should be more accurate.
- **Compound turn "into" relatively rare**: Even at 15m threshold, most S-curves have more than 15m between apexes. This may be fine — in rally, "into" should be reserved for truly tight chicanes.

---

### TODOs

#### DONE - Revert the default state of rally copilot to off (false)
Completed: `RALLY_COPILOT_ENABLED` now defaults to `false`.

#### DONE - Fix no name showing when adding it as action to a button.
Completed: Added `nameActionRes` to `ToggleRallyCopilotAction`.

#### DONE - Fix the announcements timing and computation.
Completed: Rewrote from static route-calculation-time approach to runtime curvature-profile approach. The curvature profile is pre-computed from route geometry, then turns are detected at runtime with speed-adaptive thresholds. This fixes de-sync issues and enables non-intersection curve detection.

#### DONE - ADD Opens / Tightens announcements after the severity.
Completed: Implemented in `TurnSeverityComputer` using bearing rate comparison at entry vs exit (ratio > 1.3 = tightens, < 0.7 = opens).

#### DONE - Rally voice supersedes default turn announcements
Completed: When rally copilot is enabled, default turn-by-turn announcements (turn now, turn in, turn after, prepare turn) are suppressed via `PluginsHelper.shouldSuppressDefaultTurnAnnouncements()` → `RallyCopilotPlugin.suppressDefaultTurnAnnouncements()`. Other announcements (arrival, off-route, speed, continue) are preserved. The VoiceRouter state machine still advances normally.

#### DONE - Make announcer independent of OsmAnd turn directions
Completed: The announcer no longer uses `NextDirectionInfo` or `RouteDirectionInfo` matching. Instead, it walks the curvature profile from the user's current position to find the next detected turn. This means curves that aren't intersections are properly detected and announced.

#### DONE - Add smoothing and max turn length to fix severity always being 5-6
Completed: Added sliding window smoothing (window=5) on the curvature profile to reduce noise, and maximum turn length (80m min, 6× speed scaling) to prevent long gentle curves from merging into one huge turn.

#### DONE - Fix timing, stability, and compound turn issues
Completed: Multiple fixes:
- **Severity profile computed once at route calc time** with reference speed (13.9 m/s ≈ 50 km/h), not recomputed every location update. This makes `lastAnnouncedApexDist` meaningful across updates.
- **Apex-based timing**: Uses `apexDistanceFromStart` (point of maximum bearing change) for announcement timing instead of turn start distance. The driver hears "left 4" at the apex of the turn, not at the start.
- **Lookahead cap**: Only searches for turns within max(50m, speed×8s) ahead. Prevents announcing turns 1km+ away.
- **Distance-based deduplication**: Uses `lastAnnouncedApexDist` (float distance) instead of `lastAnnouncedIndex` (unstable list index).
- **Compound thresholds changed to distance-based**: "into" = <15m, "and" = <60m between apexes. Previous time-based thresholds were too tight (0.5s at 8m/s = 4m).
- **Compound thresholds use apex distances**: `next.apexDistanceFromStart - primary.apexDistanceFromStart` instead of arbitrary profile point distances.

#### TODO - Create dedicated settings fragment (`RallyCopilotSettingsFragment`)
- Allow configuration of severity thresholds, compound turn timing, opens/tightens sensitivity, etc.

#### TODO - Add early/preparation announcements
- Currently only announces at STATE_TURN_NOW. Add STATE_TURN_IN and STATE_PREPARE_TURN timing for early warnings before severe turns (pace notes mode).

---

### Future Enhancements

- **Pre-recorded audio pack**: Create a dedicated `rally-en-tts` voice provider with `.ogg` files for each severity number, direction, and special label for better-sounding prompts
- **Pace notes mode**: Add "approaching" and "prepare" announcements in addition to TURN_NOW (early warning before a severe turn using STATE_PREPARE_TURN timing)
- **HUD widget**: Display upcoming turn severity on-screen (severity number + direction icon)
- **Configuration UI**: Full settings fragment (`RallyCopilotSettingsFragment`) with sliders for thresholds and severity scale selection
- **Additional voice providers**: Add `rally_turn()`/`rally_compound()` to other language `_tts.js` files
- **Severity calibration**: Per-mode threshold adjustment (different thresholds for motorcycle vs. car vs. bicycle)
- **GPX export**: Write severity annotations to GPX track files for post-drive analysis