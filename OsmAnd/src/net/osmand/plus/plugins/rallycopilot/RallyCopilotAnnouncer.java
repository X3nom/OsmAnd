package net.osmand.plus.plugins.rallycopilot;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import net.osmand.Location;
import net.osmand.PlatformUtil;
import net.osmand.plus.OsmandApplication;
import net.osmand.plus.routing.RouteCalculationResult;
import net.osmand.plus.routing.RoutingHelper;
import net.osmand.plus.routing.data.StreetName;
import net.osmand.plus.routing.VoiceRouter;
import net.osmand.plus.voice.CommandBuilder;
import net.osmand.plus.voice.CommandPlayer;
import net.osmand.router.RouteSegmentResult;
import net.osmand.router.TurnSeverityComputer;
import net.osmand.router.TurnSeverityComputer.CompoundTurn;
import net.osmand.router.TurnSeverityComputer.CurvaturePoint;
import net.osmand.router.TurnSeverityComputer.TurnSeverity;

import org.apache.commons.logging.Log;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class RallyCopilotAnnouncer {

	private static final Log LOG = PlatformUtil.getLog(RallyCopilotAnnouncer.class);
	private static final int POSITIONING_TOLERANCE = 12;
	private static final float ANNOUNCE_LEAD_TIME = 1.5f;
	private static final float LOOKAHEAD_TIME = 8.0f;
	private static final float MIN_LOOKAHEAD_DIST = 50f;

	private final OsmandApplication app;
	private final RallyCopilotPlugin plugin;

	private List<CurvaturePoint> curvatureProfile;
	private List<TurnSeverity> severityProfile;
	private List<CompoundTurn> compoundTurns;
	private List<RouteSegmentResult> cachedSegments;
	private float totalRouteDistance;
	private float cachedRouteLen = -1;
	private final Set<Integer> announcedProfileIndices = new HashSet<>();

	public RallyCopilotAnnouncer(@NonNull OsmandApplication app, @NonNull RallyCopilotPlugin plugin) {
		this.app = app;
		this.plugin = plugin;
	}

	public void onRouteCalculated(boolean newRoute) {
		curvatureProfile = null;
		severityProfile = null;
		compoundTurns = null;
		cachedSegments = null;
		totalRouteDistance = 0;
		cachedRouteLen = -1;
		announcedProfileIndices.clear();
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
		curvatureProfile = computer.computeCurvatureProfile(segments);
		if (!curvatureProfile.isEmpty()) {
			totalRouteDistance = curvatureProfile.get(curvatureProfile.size() - 1).distanceFromStart;
		}

		severityProfile = computer.detectTurns(curvatureProfile);
		if (!severityProfile.isEmpty() && plugin.RALLY_COPILOT_COMPOUND_TURNS.get()) {
			compoundTurns = computer.buildCompoundTurns(severityProfile);
		} else {
			compoundTurns = null;
		}

		LOG.info("RallyCopilot: computed profile with " + curvatureProfile.size()
				+ " points, " + severityProfile.size() + " turns detected, total distance="
				+ String.format("%.0f", totalRouteDistance));
		for (TurnSeverity ts : severityProfile) {
			LOG.info("  " + ts.toRallyString() + " @ apex=" + String.format("%.0f", ts.apexDistanceFromStart)
					+ "m (start " + String.format("%.0f", ts.distanceFromStart) + "m)"
					+ " bearing=" + String.format("%.1f", ts.netBearingChange));
		}
	}

	public void onRouteRecalculated() {
		onRouteCalculated(true);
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
		if (curvatureProfile == null || curvatureProfile.isEmpty() || severityProfile == null || severityProfile.isEmpty()) {
			onRouteCalculated(true);
			if (curvatureProfile == null || curvatureProfile.isEmpty() || severityProfile == null || severityProfile.isEmpty()) {
				return;
			}
		}

		float currentSpeed = location.hasSpeed() ? location.getSpeed() : app.getSettings().getApplicationMode().getDefaultSpeed();
		float distanceFromStart = computeDistanceFromStart(router);
		if (distanceFromStart < 0) {
			return;
		}

		float lookaheadDist = Math.max(MIN_LOOKAHEAD_DIST, currentSpeed * LOOKAHEAD_TIME);
		float behindTolerance = Math.max(POSITIONING_TOLERANCE, currentSpeed * 2.0f);

		TurnSeverity nextTurn = null;
		float distToApex = 0;
		for (int i = 0; i < severityProfile.size(); i++) {
			TurnSeverity ts = severityProfile.get(i);
			float distToApexCandidate = ts.apexDistanceFromStart - distanceFromStart;
			if (distToApexCandidate > lookaheadDist) {
				break;
			}
			if (distToApexCandidate < -behindTolerance) {
				continue;
			}
			if (ts.direction == TurnSeverityComputer.Direction.STRAIGHT) {
				continue;
			}
			if (announcedProfileIndices.contains(ts.profileIndex)) {
				continue;
			}
			nextTurn = ts;
			distToApex = Math.max(distToApexCandidate, 0);
			break;
		}

		if (nextTurn == null) {
			return;
		}

		float announceLeadDist = Math.max(POSITIONING_TOLERANCE, currentSpeed * ANNOUNCE_LEAD_TIME);
		boolean shouldAnnounce = distToApex <= announceLeadDist;

		LOG.info("RallyCopilot: nextTurn=" + nextTurn.toRallyString()
				+ " distToApex=" + String.format("%.0f", distToApex)
				+ " speed=" + String.format("%.1f", currentSpeed)
				+ " leadDist=" + String.format("%.0f", announceLeadDist)
				+ " distFromStart=" + String.format("%.0f", distanceFromStart)
				+ " shouldAnnounce=" + shouldAnnounce);

		if (shouldAnnounce) {
			announcedProfileIndices.add(nextTurn.profileIndex);
			if (compoundTurns != null) {
				CompoundTurn compound = findCompoundForIndex(nextTurn.profileIndex);
				if (compound != null && compound.secondaryTurn != null) {
					announcedProfileIndices.add(compound.secondaryTurn.profileIndex);
				}
			}
			announceRallyTurn(player, nextTurn, distToApex);
		}
	}

	private float computeDistanceFromStart(@NonNull RoutingHelper router) {
		RouteCalculationResult route = router.getRoute();
		if (curvatureProfile == null || curvatureProfile.isEmpty()) {
			return -1;
		}

		float profileTotal = curvatureProfile.get(curvatureProfile.size() - 1).distanceFromStart;
		if (profileTotal <= 0) {
			return -1;
		}

		List<Location> locations = route.getImmutableAllLocations();
		if (locations == null || locations.isEmpty()) {
			return -1;
		}

		if (cachedRouteLen < 0) {
			float routeLen = 0;
			for (int i = 1; i < locations.size(); i++) {
				routeLen += locations.get(i - 1).distanceTo(locations.get(i));
			}
			cachedRouteLen = routeLen;
		}
		if (cachedRouteLen <= 0) {
			return -1;
		}

		int distFromStartMeters = route.getDistanceFromStart();

		float distFromStart = (distFromStartMeters / cachedRouteLen) * profileTotal;
		if (distFromStart < 0) distFromStart = 0;
		if (distFromStart > profileTotal) distFromStart = profileTotal;
		return distFromStart;
	}

	private void announceRallyTurn(@NonNull CommandPlayer player,
	                                @NonNull TurnSeverity severity, double dist) {
		CommandBuilder builder = player.newCommandBuilder();
		StreetName streetName = new StreetName();

		String directionStr = severity.direction == TurnSeverityComputer.Direction.LEFT ? "left" : "right";

		if (compoundTurns != null) {
			CompoundTurn compound = findCompoundForIndex(severity.profileIndex);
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
	private CompoundTurn findCompoundForIndex(int profileIndex) {
		if (compoundTurns == null) {
			return null;
		}
		for (CompoundTurn ct : compoundTurns) {
			if (ct.primaryTurn.profileIndex == profileIndex) {
				return ct;
			}
		}
		return null;
	}

	@NonNull
	private TurnSeverityComputer createComputer() {
		TurnSeverityComputer computer = new TurnSeverityComputer();
		computer.setCompoundDistClose(plugin.RALLY_COPILOT_COMPOUND_THRESHOLD_CLOSE.get());
		computer.setCompoundDistFar(plugin.RALLY_COPILOT_COMPOUND_THRESHOLD_FAR.get());
		return computer;
	}
}