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
| Rally Copilot Enabled | `true` | Master toggle (defaults to on when plugin is enabled) |
| Compound Turns | `true` | Enable linked turn announcements |
| Close Compound Threshold | `60m` | Distance below which two turns use "into" |
| Far Compound Threshold | `150m` | Distance below which two turns use "and" |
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

### TurnSeverityComputer — Algorithm

Location: `OsmAnd-java/src/main/java/net/osmand/router/TurnSeverityComputer.java`

#### Bearing Computation

For each turn point (identified by `RouteSegmentResult.getTurnType()`):

1. **Approach bearing** — computed from the *previous* segment using `RouteSegmentResult.getBearingEnd()` with a configurable window distance (default 80m at high speed, 30m at walking speed)
2. **Exit bearing** — computed from the *current* segment using `RouteSegmentResult.getBearingBegin()` with a shorter window (default 40m at high speed)
3. **Net bearing change** — `MapUtils.alignAngleDifference(exitBearing - approachBearing)`:
   - Positive = left turn
   - Negative = right turn

#### Sliding Window

The `computeCumulativeBearingChange()` method walks backwards from the turn point along the previous segment's point geometry, computing `RouteDataObject.directionRoute()` at each point and accumulating individual bearing deltas. This captures the true road curvature better than a single bearing difference — a chicane (S-curve) might have near-zero net bearing change but high cumulative change.

The effective severity uses `max(|netBearingChange|, |cumulativeBearingChange|)` to capture both net turn severity and road curvature.

#### Speed-Adaptive Window

`setSpeedProfile(float defaultSpeedMps)` adjusts window distances based on the application mode's default speed:

| Default Speed | Approach Window | Exit Window |
|---------------|----------------|-------------|
| >20 m/s (72 km/h) | 100m | 50m |
| 10–20 m/s | 80m | 40m |
| 3–10 m/s | 50m | 25m |
| <3 m/s | 30m | 15m |

#### Elevation Hazard Detection

`detectElevationHazard()` uses `RouteSegmentResult.getHeightValues()` which returns `[dist0, height0, dist1, height1, ...]`:

- **Crest**: Walks backwards from the turn point. If elevation rises then drops by >5m within ~150m, flag as crest.
- **Dip**: If entering elevation is significantly lower than approach elevation (>10m drop) and exiting elevation recovers, flag as dip.

#### Severity Classification

```java
static final float[] SEVERITY_THRESHOLDS = {5, 15, 30, 60, 90, 120};
// Index 0: <5° → severity 1 (straight-ish, skipped by MIN_SEVERITY_ANGLE filter)
// Index 1: 5-15° → severity 1
// Index 2: 15-30° → severity 2
// Index 3: 30-60° → severity 3
// Index 4: 60-90° → severity 4
// Index 5: 90-120° → severity 5
// >120° → severity 6
```

Turns with net bearing change <5° are skipped entirely (effectively straight).

#### Compound Turn Detection

`buildCompoundTurns()` iterates through consecutive severity entries:

- If the next turn is within `compoundThresholdClose` (default 60m), use **"into"** connector
- If within `compoundThresholdFar` (default 150m), use **"and"** connector
- Otherwise, announce independently

The distance between turns is computed by summing `RouteSegmentResult.getDistance()` across intermediate segments.

---

### RallyCopilotAnnouncer — Announcement Logic

Location: `OsmAnd/src/net/osmand/plus/plugins/rallycopilot/RallyCopilotAnnouncer.java`

#### Route Calculation Hook

`onRouteCalculated(boolean newRoute)`:
- Clears previous severity profile
- Gets `RouteCalculationResult.getOriginalRoute()` (the list of `RouteSegmentResult`)
- Runs `TurnSeverityComputer.computeSeverityProfile()` to generate all severities
- Optionally runs `buildCompoundTurns()` if compound turns preference is enabled

#### Location Update Hook

`updateLocation(Location location)`:
- Checks preconditions: route is calculated, following mode, player exists
- Lazy-initializes severity profile if needed
- Gets `NextDirectionInfo` from `RoutingHelper.getNextRouteDirectionInfo()`
- Matches the next turn direction against the pre-computed severity profile
- Uses `AnnounceTimeDistances.isTurnStateActive(speed, dist, STATE_TURN_NOW)` for timing (same threshold as standard announcements)
- Only announces when the turn is imminent (STATE_TURN_NOW) to play alongside the standard "turn now" prompt
- Tracks `lastRoutePointOffset` (via `RouteDirectionInfo.routePointOffset`) to prevent re-announcing the same turn

#### Turn Matching

`findMatchingSeverity()` matches each `RouteDirectionInfo` in the directions list to its corresponding `TurnSeverity` by TurnType value and direction, using a greedy algorithm at route calculation time. The mapping is stored in a `Map<Integer, TurnSeverity>` keyed by `routePointOffset` (a stable index into the route's location list) so that runtime lookups via `NextDirectionInfo` are O(1). This ensures each turn is uniquely identified even when multiple turns share the same TurnType.

#### Voice Output

`announceRallyTurn()`:
- Gets a `CommandBuilder` from `CommandPlayer.newCommandBuilder()`
- Gets `StreetName` from `VoiceRouter.buildStreetName()` (new public accessor)
- For compound turns, calls `builder.rallyTurn(direction, severity, specialLabel, dist, connector, direction2, severity2, specialLabel2, streetName)`
- For single turns, calls `builder.rallyTurn(direction, severity, specialLabel, dist, streetName)`
- Calls `builder.play()` to dispatch to the TTS/media player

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
  - `RALLY_COPILOT_COMPOUND_THRESHOLD_CLOSE` — FloatPreference, default 60m
  - `RALLY_COPILOT_COMPOUND_THRESHOLD_FAR` — FloatPreference, default 150m
  - `RALLY_COPILOT_ELEVATION_WARNINGS` — BooleanPreference, default true
  - `RALLY_COPILOT_ANNOUNCE_TIMING` — StringPreference, default "alongside"

- **Lifecycle hooks**:
  - `updateLocation(Location)` → delegates to `RallyCopilotAnnouncer.updateLocation()`
  - `newRouteIsCalculated(boolean)` → delegates to `RallyCopilotAnnouncer.onRouteCalculated()`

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
TurnSeverityComputer.computeSeverityProfile(routeSegments)
    │  └── For each turn point:
    │      ├── computeApproachBearing(prevSegment, turnIndex)
    │      ├── computeExitBearing(currentSegment, turnIndex)
    │      ├── computeCumulativeBearingChange(prevSegment, turnIndex)
    │      ├── classifySeverity(max(|net|, |cumulative|))
    │      ├── classifySpecial(netBearingChange)
    │      └── detectElevationHazard(segments, turnIndex)
    │
    ▼
[Severity profile cached]

Location update
    │
    ▼
RallyCopilotPlugin.updateLocation(location)
    │
    ▼
RallyCopilotAnnouncer.updateLocation(location)
    │
    ├── Check: route calculated? following? player exists? enabled?
    ├── Get NextDirectionInfo from RoutingHelper
    ├── Match to severity profile entry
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

- **First turn at very low speed may not announce**: When approaching the first turn at walking speed (e.g., starting navigation while stopped), the `STATE_TURN_NOW` threshold may be too small. The standard VoiceRouter has similar behavior. May need a dedicated "first turn" announcement or lower threshold.
- **Turn matching relies on greedy type-matching**: The `buildDirectionMapping()` algorithm greedily matches directions to severities by TurnType value and direction. If two turns have the same type and are close together, the first match wins. This works in practice but could be improved with offset-based matching.
- **`computeCumulativeBearingChange` could be refined**: The sliding window currently only walks the previous segment backwards. For very long approach roads, a multi-segment approach would be more accurate.

---

### TODOs

-

---

### Future Enhancements

- **Pre-recorded audio pack**: Create a dedicated `rally-en-tts` voice provider with `.ogg` files for each severity number, direction, and special label for better-sounding prompts
- **Pace notes mode**: Add "approaching" and "prepare" announcements in addition to TURN_NOW (early warning before a severe turn using STATE_PREPARE_TURN timing)
- **HUD widget**: Display upcoming turn severity on-screen (severity number + direction icon)
- **Configuration UI**: Full settings fragment (`RallyCopilotSettingsFragment`) with sliders for thresholds and severity scale selection
- **Additional voice providers**: Add `rally_turn()`/`rally_compound()` to other language `_tts.js` files
- **Severity calibration**: Per-mode threshold adjustment (different thresholds for motorcycle vs. car vs. bicycle)
- **GPX export**: Write severity annotations to GPX track files for post-drive analysis