package net.osmand.router;

import net.osmand.binary.RouteDataObject;
import net.osmand.util.MapUtils;

import java.util.ArrayList;
import java.util.List;

public class TurnSeverityComputer {

	public enum Direction {
		LEFT, RIGHT, STRAIGHT
	}

	public enum SpecialLabel {
		NONE, SQUARE, HAIRPIN, CREST, DIP
	}

	public enum Curvature {
		NONE, TIGHTENS, OPENS
	}

	public static class TurnSeverity {
		public final int severity;
		public final Direction direction;
		public final float netBearingChange;
		public final SpecialLabel specialLabel;
		public final Curvature curvature;
		public final int profileIndex;
		public final float distanceFromStart;
		public final float apexDistanceFromStart;

		public TurnSeverity(int severity, Direction direction, float netBearingChange,
		                    SpecialLabel specialLabel, Curvature curvature, int profileIndex,
		                    float distanceFromStart, float apexDistanceFromStart) {
			this.severity = severity;
			this.direction = direction;
			this.netBearingChange = netBearingChange;
			this.specialLabel = specialLabel;
			this.curvature = curvature;
			this.profileIndex = profileIndex;
			this.distanceFromStart = distanceFromStart;
			this.apexDistanceFromStart = apexDistanceFromStart;
		}

		public String toRallyString() {
			if (direction == Direction.STRAIGHT) {
				return "straight";
			}
			String dirStr = direction == Direction.LEFT ? "left" : "right";
			StringBuilder sb = new StringBuilder();
			sb.append(dirStr).append(" ").append(severity);
			if (specialLabel == SpecialLabel.SQUARE) {
				sb.append(" square");
			} else if (specialLabel == SpecialLabel.HAIRPIN) {
				sb.append(" hairpin");
			} else if (specialLabel == SpecialLabel.CREST) {
				sb.append(" over crest");
			} else if (specialLabel == SpecialLabel.DIP) {
				sb.append(" into dip");
			}
			if (curvature == Curvature.TIGHTENS) {
				sb.append(" tightens");
			} else if (curvature == Curvature.OPENS) {
				sb.append(" opens");
			}
			return sb.toString();
		}

		@Override
		public String toString() {
			return "TurnSeverity{severity=" + severity
					+ ", direction=" + direction
					+ ", netBearingChange=" + netBearingChange
					+ ", specialLabel=" + specialLabel
					+ ", curvature=" + curvature
					+ ", profileIndex=" + profileIndex
					+ ", distanceFromStart=" + distanceFromStart
					+ ", apexDistanceFromStart=" + apexDistanceFromStart + "}";
		}
	}

	public static class CompoundTurn {
		public final TurnSeverity primaryTurn;
		public final TurnSeverity secondaryTurn;
		public final String connector;

		public CompoundTurn(TurnSeverity primary, TurnSeverity secondary, String connector) {
			this.primaryTurn = primary;
			this.secondaryTurn = secondary;
			this.connector = connector;
		}

		public String toRallyString() {
			if (secondaryTurn == null) {
				return primaryTurn.toRallyString();
			}
			return primaryTurn.toRallyString() + " " + connector + " " + secondaryTurn.toRallyString();
		}
	}

	public static class CurvaturePoint {
		public final int segIndex;
		public final int pointInSeg;
		public final float distanceFromStart;
		public final float bearing;
		public final float rawBearingDelta;
		public float smoothBearingDelta;

		public CurvaturePoint(int segIndex, int pointInSeg, float distanceFromStart,
		                      float bearing, float rawBearingDelta) {
			this.segIndex = segIndex;
			this.pointInSeg = pointInSeg;
			this.distanceFromStart = distanceFromStart;
			this.bearing = bearing;
			this.rawBearingDelta = rawBearingDelta;
			this.smoothBearingDelta = rawBearingDelta;
		}
	}

	private static final float[] SEVERITY_THRESHOLDS = {15, 35, 65, 100, 140, 180};
	private static final float MIN_BEARING_DELTA = 10;
	private static final float SPEED_NORM = 8.0f;
	private static final float REFERENCE_SPEED = 13.9f;

	private float compoundDistClose = 15f;
	private float compoundDistFar = 60f;
	private int smoothWindowSize = 5;

	public TurnSeverityComputer() {
	}

	public TurnSeverityComputer setCompoundDistClose(float meters) {
		this.compoundDistClose = meters;
		return this;
	}

	public TurnSeverityComputer setCompoundDistFar(float meters) {
		this.compoundDistFar = meters;
		return this;
	}

	public TurnSeverityComputer setSmoothWindowSize(int size) {
		this.smoothWindowSize = size;
		return this;
	}

	public List<CurvaturePoint> computeCurvatureProfile(List<RouteSegmentResult> segments) {
		List<CurvaturePoint> profile = new ArrayList<>();
		if (segments == null || segments.isEmpty()) {
			return profile;
		}
		float totalDist = 0;
		float prevBearing = Float.NaN;
		for (int segIdx = 0; segIdx < segments.size(); segIdx++) {
			RouteSegmentResult seg = segments.get(segIdx);
			RouteDataObject obj = seg.getObject();
			boolean forward = seg.getStartPointIndex() < seg.getEndPointIndex();
			int startIdx = forward ? seg.getStartPointIndex() : seg.getEndPointIndex();
			int endIdx = forward ? seg.getEndPointIndex() : seg.getStartPointIndex();
			int step = forward ? 1 : -1;
			for (int pIdx = startIdx; forward ? pIdx <= endIdx : pIdx >= endIdx; pIdx += step) {
				float dist = (pIdx == startIdx) ? 0 :
						(float) MapUtils.squareRootDist31(
								obj.getPoint31XTile(pIdx - step),
								obj.getPoint31YTile(pIdx - step),
								obj.getPoint31XTile(pIdx),
								obj.getPoint31YTile(pIdx));
				totalDist += dist;
				double bearingRad = obj.directionRoute(pIdx, forward, 10);
				float bearingDeg = (float) (bearingRad / Math.PI * 180);
				float delta = 0;
				if (!Float.isNaN(prevBearing)) {
					delta = (float) Math.toDegrees(
							MapUtils.alignAngleDifference(Math.toRadians(bearingDeg - prevBearing)));
				}
				profile.add(new CurvaturePoint(segIdx, pIdx, totalDist, bearingDeg, delta));
				prevBearing = bearingDeg;
			}
		}

		smoothProfile(profile, smoothWindowSize);

		return profile;
	}

	private void smoothProfile(List<CurvaturePoint> profile, int windowSize) {
		if (windowSize <= 1 || profile.size() < windowSize) {
			for (CurvaturePoint cp : profile) {
				cp.smoothBearingDelta = cp.rawBearingDelta;
			}
			return;
		}
		int half = windowSize / 2;
		float[] smoothed = new float[profile.size()];
		for (int i = 0; i < profile.size(); i++) {
			int start = Math.max(0, i - half);
			int end = Math.min(profile.size() - 1, i + half);
			float sum = 0;
			int count = 0;
			for (int j = start; j <= end; j++) {
				sum += profile.get(j).rawBearingDelta;
				count++;
			}
			smoothed[i] = sum / count;
		}
		for (int i = 0; i < profile.size(); i++) {
			profile.get(i).smoothBearingDelta = smoothed[i];
		}
	}

	public List<TurnSeverity> detectTurns(List<CurvaturePoint> profile) {
		return detectTurns(profile, REFERENCE_SPEED);
	}

	public List<TurnSeverity> detectTurns(List<CurvaturePoint> profile, float currentSpeed) {
		List<TurnSeverity> result = new ArrayList<>();
		if (profile == null || profile.size() < 2) return result;

		float minBearingDelta = Math.max(MIN_BEARING_DELTA, severityThreshold(1, currentSpeed));
		float maxTurnDistance = Math.max(80f, currentSpeed * 6f);

		boolean inTurn = false;
		float turnStartDist = 0;
		float cumBearing = 0;
		float maxAbsBearingRate = 0;
		float entryBearingRate = 0;
		float recentBearingRate = 0;
		int turnStartIdx = 0;
		int apexIdx = 0;
		float maxCumAbsBearing = 0;

		for (int i = 1; i < profile.size(); i++) {
			CurvaturePoint cp = profile.get(i);
			float delta = cp.smoothBearingDelta;
			float absDelta = Math.abs(delta);

			if (!inTurn) {
				if (absDelta >= minBearingDelta) {
					inTurn = true;
					turnStartDist = cp.distanceFromStart;
					cumBearing = delta;
					maxAbsBearingRate = absDelta;
					entryBearingRate = absDelta;
					recentBearingRate = absDelta;
					turnStartIdx = i;
					apexIdx = i;
					maxCumAbsBearing = Math.abs(cumBearing);
				}
			} else {
				float distFromTurnStart = cp.distanceFromStart - turnStartDist;
				boolean signFlip = Math.signum(delta) != Math.signum(cumBearing) && absDelta > minBearingDelta * 0.3f;
				boolean belowThreshold = absDelta < minBearingDelta * 0.5f;
				boolean tooLong = distFromTurnStart > maxTurnDistance;

				if (signFlip || belowThreshold || tooLong) {
					emitTurn(result, cumBearing, entryBearingRate, recentBearingRate,
							cp.distanceFromStart - turnStartDist, currentSpeed, turnStartIdx,
							turnStartDist, apexIdx, profile);

					inTurn = false;
					cumBearing = 0;
					maxAbsBearingRate = 0;

					if (absDelta >= minBearingDelta) {
						inTurn = true;
						turnStartDist = cp.distanceFromStart;
						cumBearing = delta;
						maxAbsBearingRate = absDelta;
						entryBearingRate = absDelta;
						recentBearingRate = absDelta;
						turnStartIdx = i;
						apexIdx = i;
						maxCumAbsBearing = Math.abs(cumBearing);
					}
				} else {
					cumBearing += delta;
					if (absDelta > maxAbsBearingRate) {
						maxAbsBearingRate = absDelta;
					}
					recentBearingRate = absDelta;
					float cumAbs = Math.abs(cumBearing);
					if (cumAbs > maxCumAbsBearing) {
						maxCumAbsBearing = cumAbs;
						apexIdx = i;
					}
				}
			}
		}

		if (inTurn) {
			float netChange = cumBearing;
			float exitRate = recentBearingRate;
			float entryRate = entryBearingRate;
			Curvature curvature = Curvature.NONE;
			if (entryRate > 0 && exitRate > 0) {
				float rateRatio = exitRate / entryRate;
				if (rateRatio > 1.3f) curvature = Curvature.TIGHTENS;
				else if (rateRatio < 0.7f) curvature = Curvature.OPENS;
			}
			Direction dir = netChange > 0 ? Direction.LEFT : Direction.RIGHT;
			float effectiveChange = Math.abs(netChange);
			int severity = classifySeverityRuntime(effectiveChange, currentSpeed);
			SpecialLabel special = classifySpecial(netChange);
			if (severity > 0) {
				CurvaturePoint startCp = profile.get(turnStartIdx);
				CurvaturePoint apexCp = profile.get(apexIdx);
				result.add(new TurnSeverity(severity, dir, netChange, special, curvature,
						turnStartIdx, startCp.distanceFromStart, apexCp.distanceFromStart));
			}
		}

		return result;
	}

	private void emitTurn(List<TurnSeverity> result, float cumBearing, float entryBearingRate,
	                      float recentBearingRate, float distTraversed, float currentSpeed,
	                      int turnStartIdx, float turnStartDist, int apexIdx,
	                      List<CurvaturePoint> profile) {
		float netChange = cumBearing;
		Curvature curvature = Curvature.NONE;
		if (distTraversed > 5 && entryBearingRate > 0 && recentBearingRate > 0) {
			float rateRatio = recentBearingRate / entryBearingRate;
			if (rateRatio > 1.3f) {
				curvature = Curvature.TIGHTENS;
			} else if (rateRatio < 0.7f) {
				curvature = Curvature.OPENS;
			}
		}

		Direction dir = netChange > 0 ? Direction.LEFT : Direction.RIGHT;
		float effectiveChange = Math.abs(netChange);
		int severity = classifySeverityRuntime(effectiveChange, currentSpeed);
		SpecialLabel special = classifySpecial(netChange);

		if (severity > 0) {
			CurvaturePoint startCp = profile.get(turnStartIdx);
			CurvaturePoint apexCp = profile.get(apexIdx);
			result.add(new TurnSeverity(severity, dir, netChange, special, curvature,
					turnStartIdx, startCp.distanceFromStart, apexCp.distanceFromStart));
		}
	}

	public List<CompoundTurn> buildCompoundTurns(List<TurnSeverity> severities) {
		List<CompoundTurn> result = new ArrayList<>();
		if (severities == null || severities.isEmpty()) {
			return result;
		}
		int i = 0;
		while (i < severities.size()) {
			TurnSeverity primary = severities.get(i);
			if (primary.direction == Direction.STRAIGHT) {
				result.add(new CompoundTurn(primary, null, null));
				i++;
				continue;
			}
			if (i + 1 < severities.size()) {
				TurnSeverity next = severities.get(i + 1);
				if (next.direction != Direction.STRAIGHT) {
					float distBetween = next.apexDistanceFromStart - primary.apexDistanceFromStart;
					if (distBetween <= compoundDistClose && distBetween > 0) {
						result.add(new CompoundTurn(primary, next, "into"));
						i += 2;
						continue;
					} else if (distBetween <= compoundDistFar) {
						result.add(new CompoundTurn(primary, next, "and"));
						i += 2;
						continue;
					}
				}
			}
			result.add(new CompoundTurn(primary, null, null));
			i++;
		}
		return result;
	}

	private float speedFactor(float speed) {
		return Math.min(1.0f, SPEED_NORM / Math.max(speed, 1.4f));
	}

	private float severityThreshold(int severity, float speed) {
		float sf = speedFactor(speed);
		if (severity < 1 || severity > SEVERITY_THRESHOLDS.length) {
			return SEVERITY_THRESHOLDS[0] * sf;
		}
		return SEVERITY_THRESHOLDS[severity - 1] * sf;
	}

	private int classifySeverityRuntime(float angleDegrees, float speed) {
		float sf = speedFactor(speed);
		for (int i = 0; i < SEVERITY_THRESHOLDS.length; i++) {
			if (angleDegrees < SEVERITY_THRESHOLDS[i] * sf) {
				return i + 1;
			}
		}
		return SEVERITY_THRESHOLDS.length;
	}

	static int classifySeverity(float angleDegrees) {
		for (int i = 0; i < SEVERITY_THRESHOLDS.length; i++) {
			if (angleDegrees < SEVERITY_THRESHOLDS[i]) {
				return i + 1;
			}
		}
		return SEVERITY_THRESHOLDS.length;
	}

	static SpecialLabel classifySpecial(float netBearingChange) {
		float absChange = Math.abs(netBearingChange);
		if (absChange >= 75 && absChange <= 105) {
			return SpecialLabel.SQUARE;
		}
		if (absChange >= 150) {
			return SpecialLabel.HAIRPIN;
		}
		return SpecialLabel.NONE;
	}

	static SpecialLabel detectElevationHazard(List<RouteSegmentResult> segments, int turnIndex) {
		if (turnIndex >= segments.size()) {
			return SpecialLabel.NONE;
		}
		RouteSegmentResult prev = segments.get(turnIndex - 1);
		RouteSegmentResult current = segments.get(turnIndex);
		float[] prevHeights = prev.getHeightValues();
		float[] currentHeights = current.getHeightValues();
		if (prevHeights == null || prevHeights.length < 4 || currentHeights == null || currentHeights.length < 4) {
			return SpecialLabel.NONE;
		}
		float prevElev = prevHeights[prevHeights.length - 1];
		float approachDist = 0;
		float maxHeight = Float.MIN_VALUE;
		boolean rising = false;
		for (int i = prevHeights.length - 1; i >= 2; i -= 2) {
			float dist = prevHeights[i - 2];
			float h = prevHeights[i - 1];
			if (h > maxHeight) maxHeight = h;
			if (prevElev > h && !rising) rising = true;
			approachDist += dist;
			if (approachDist > 150) break;
		}
		float crestDrop = maxHeight - prevElev;
		if (rising && crestDrop > 5 && crestDrop < 50 && prevElev < maxHeight) {
			return SpecialLabel.CREST;
		}
		if (currentHeights.length >= 4) {
			float entryElev = currentHeights[1];
			float dropFromPrev = prevElev - entryElev;
			if (dropFromPrev > 10) {
				float exitElev = currentHeights[currentHeights.length - 1];
				if (exitElev > entryElev) {
					return SpecialLabel.DIP;
				}
			}
		}
		return SpecialLabel.NONE;
	}
}