package net.osmand.plus.plugins.rallycopilot;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import net.osmand.Location;
import net.osmand.PlatformUtil;
import net.osmand.plus.OsmandApplication;
import net.osmand.plus.routing.NextDirectionInfo;
import net.osmand.plus.routing.RouteCalculationResult;
import net.osmand.plus.routing.RouteDirectionInfo;
import net.osmand.plus.routing.RoutingHelper;
import net.osmand.plus.routing.data.AnnounceTimeDistances;
import net.osmand.plus.routing.data.StreetName;
import net.osmand.plus.settings.backend.ApplicationMode;
import net.osmand.plus.routing.VoiceRouter;
import net.osmand.plus.voice.CommandBuilder;
import net.osmand.plus.voice.CommandPlayer;
import net.osmand.router.RouteSegmentResult;
import net.osmand.router.TurnSeverityComputer;
import net.osmand.router.TurnSeverityComputer.CompoundTurn;
import net.osmand.router.TurnSeverityComputer.TurnSeverity;
import net.osmand.router.TurnType;

import org.apache.commons.logging.Log;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class RallyCopilotAnnouncer {

	private static final Log LOG = PlatformUtil.getLog(RallyCopilotAnnouncer.class);

	private final OsmandApplication app;
	private final RallyCopilotPlugin plugin;

	private List<TurnSeverity> severityProfile;
	private List<CompoundTurn> compoundTurns;
	private List<RouteSegmentResult> cachedSegments;
	private Map<Integer, TurnSeverity> directionIndexToSeverity;
	private int lastRoutePointOffset = -1;

	public RallyCopilotAnnouncer(@NonNull OsmandApplication app, @NonNull RallyCopilotPlugin plugin) {
		this.app = app;
		this.plugin = plugin;
	}

	public void onRouteCalculated(boolean newRoute) {
		severityProfile = null;
		compoundTurns = null;
		cachedSegments = null;
		directionIndexToSeverity = null;
		lastRoutePointOffset = -1;
		RoutingHelper router = app.getRoutingHelper();
		if (!router.isRouteCalculated()) {
			LOG.info("RallyCopilot: onRouteCalculated but route not calculated");
			return;
		}
		RouteCalculationResult route = router.getRoute();
		List<RouteSegmentResult> segments = route.getOriginalRoute();
		if (segments == null || segments.isEmpty()) {
			LOG.info("RallyCopilot: onRouteCalculated but no segments");
			return;
		}
		cachedSegments = segments;
		TurnSeverityComputer computer = createComputer();
		severityProfile = computer.computeSeverityProfile(segments);
		LOG.info("RallyCopilot: computed severity profile with " + severityProfile.size() + " turns");
		if (plugin.RALLY_COPILOT_COMPOUND_TURNS.get()) {
			compoundTurns = computer.buildCompoundTurns(severityProfile, segments);
			LOG.info("RallyCopilot: computed " + compoundTurns.size() + " compound turns");
		}
		buildDirectionMapping(route);
	}

	private void buildDirectionMapping(RouteCalculationResult route) {
		directionIndexToSeverity = new HashMap<>();
		List<RouteDirectionInfo> directions = route.getRouteDirections(app);
		if (directions == null || severityProfile == null) {
			return;
		}
		List<TurnSeverity> remaining = new ArrayList<>(severityProfile);
		for (RouteDirectionInfo dirInfo : directions) {
			if (dirInfo.getTurnType() == null || dirInfo.getTurnType().goAhead() || dirInfo.getTurnType().isRoundAbout()) {
				continue;
			}
			int bestIdx = -1;
			int bestScore = 0;
			for (int i = 0; i < remaining.size(); i++) {
				TurnSeverity ts = remaining.get(i);
				if (ts.routeSegmentIndex < 0 || ts.routeSegmentIndex >= cachedSegments.size()) {
					continue;
				}
				RouteSegmentResult seg = cachedSegments.get(ts.routeSegmentIndex);
				if (seg.getTurnType() == null) {
					continue;
				}
				int score = 0;
				if (seg.getTurnType().getValue() == dirInfo.getTurnType().getValue()) {
					score += 2;
				}
				boolean sameDirection = (ts.direction == TurnSeverityComputer.Direction.LEFT
						&& TurnType.isLeftTurn(dirInfo.getTurnType().getValue()))
						|| (ts.direction == TurnSeverityComputer.Direction.RIGHT
						&& TurnType.isRightTurn(dirInfo.getTurnType().getValue()));
				if (sameDirection) {
					score += 1;
				}
				if (score > bestScore) {
					bestScore = score;
					bestIdx = i;
				}
			}
			if (bestIdx >= 0 && bestScore >= 2) {
				directionIndexToSeverity.put(dirInfo.routePointOffset, remaining.get(bestIdx));
				remaining.remove(bestIdx);
			}
		}
		LOG.info("RallyCopilot: mapped " + directionIndexToSeverity.size() + " directions to severities");
	}

	public void updateLocation(@NonNull Location location) {
		RoutingHelper router = app.getRoutingHelper();
		if (!router.isRouteCalculated() || !router.isFollowingMode()) {
			return;
		}
		VoiceRouter voiceRouter = router.getVoiceRouter();
		CommandPlayer player = voiceRouter.getPlayer();
		if (player == null) {
			return;
		}
		if (severityProfile == null || severityProfile.isEmpty()) {
			onRouteCalculated(true);
			if (severityProfile == null || severityProfile.isEmpty()) {
				return;
			}
		}
		ApplicationMode appMode = app.getSettings().getApplicationMode();
		AnnounceTimeDistances atd = new AnnounceTimeDistances(appMode, app);
		float speed = location.hasSpeed() ? location.getSpeed() : atd.getDefaultSpeed();

		NextDirectionInfo nextInfo = router.getNextRouteDirectionInfo(new NextDirectionInfo(), true);
		if (nextInfo == null || nextInfo.directionInfo == null) {
			return;
		}
		RouteDirectionInfo nextDir = nextInfo.directionInfo;
		int offset = nextDir.routePointOffset;
		if (offset <= lastRoutePointOffset) {
			return;
		}
		TurnSeverity severity = directionIndexToSeverity != null
				? directionIndexToSeverity.get(offset) : null;
		if (severity == null || severity.direction == TurnSeverityComputer.Direction.STRAIGHT) {
			return;
		}
		float distToTurn = nextInfo.distanceTo;
		boolean isTurnNow = atd.isTurnStateActive(speed, distToTurn, AnnounceTimeDistances.STATE_TURN_NOW);
		LOG.info("RallyCopilot: offset=" + offset + " dist=" + distToTurn + " speed=" + speed
				+ " severity=" + severity.toRallyString()
				+ " isTurnNow=" + isTurnNow
				+ " lastOffset=" + lastRoutePointOffset);
		if (isTurnNow) {
			announceRallyTurn(player, voiceRouter, severity, nextDir, distToTurn);
			lastRoutePointOffset = offset;
		}
	}

	private void announceRallyTurn(@NonNull CommandPlayer player, @NonNull VoiceRouter voiceRouter,
	                                @NonNull TurnSeverity severity, @NonNull RouteDirectionInfo nextDir,
	                                double dist) {
		CommandBuilder builder = player.newCommandBuilder();
		RouteSegmentResult currentSegment = null;
		if (cachedSegments != null && severity.routeSegmentIndex > 0
				&& severity.routeSegmentIndex < cachedSegments.size()) {
			currentSegment = cachedSegments.get(severity.routeSegmentIndex - 1);
		}
		StreetName streetName = voiceRouter.buildStreetName(currentSegment, nextDir, true);

		String directionStr = severity.direction == TurnSeverityComputer.Direction.LEFT ? "left" : "right";

		if (compoundTurns != null) {
			CompoundTurn compound = findCompoundForIndex(severity.routeSegmentIndex);
			if (compound != null && compound.secondaryTurn != null) {
				String conn = compound.connector != null ? compound.connector : "into";
				String dir2 = compound.secondaryTurn.direction == TurnSeverityComputer.Direction.LEFT ? "left" : "right";
				builder.rallyTurn(directionStr, severity.severity,
						severity.specialLabel.name().toLowerCase(),
						dist, conn, dir2,
						compound.secondaryTurn.severity,
						compound.secondaryTurn.specialLabel.name().toLowerCase(),
						streetName);
				builder.play();
				return;
			}
		}
		builder.rallyTurn(directionStr, severity.severity,
				severity.specialLabel.name().toLowerCase(),
				dist, streetName);
		builder.play();
	}

	@Nullable
	private CompoundTurn findCompoundForIndex(int segmentIndex) {
		if (compoundTurns == null) {
			return null;
		}
		for (CompoundTurn ct : compoundTurns) {
			if (ct.primaryTurn.routeSegmentIndex == segmentIndex) {
				return ct;
			}
		}
		return null;
	}

	@NonNull
	private TurnSeverityComputer createComputer() {
		TurnSeverityComputer computer = new TurnSeverityComputer();
		float defaultSpeed = app.getSettings().getApplicationMode().getDefaultSpeed();
		computer.setSpeedProfile(defaultSpeed);
		computer.setCompoundThresholdClose(plugin.RALLY_COPILOT_COMPOUND_THRESHOLD_CLOSE.get());
		computer.setCompoundThresholdFar(plugin.RALLY_COPILOT_COMPOUND_THRESHOLD_FAR.get());
		return computer;
	}
}