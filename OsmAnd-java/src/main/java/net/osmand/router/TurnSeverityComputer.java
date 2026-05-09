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

	public static class TurnSeverity {
		public final int severity;
		public final Direction direction;
		public final float netBearingChange;
		public final SpecialLabel specialLabel;
		public final int routeSegmentIndex;

		public TurnSeverity(int severity, Direction direction, float netBearingChange,
		                    SpecialLabel specialLabel, int routeSegmentIndex) {
			this.severity = severity;
			this.direction = direction;
			this.netBearingChange = netBearingChange;
			this.specialLabel = specialLabel;
			this.routeSegmentIndex = routeSegmentIndex;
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
			return sb.toString();
		}

		@Override
		public String toString() {
			return "TurnSeverity{severity=" + severity
					+ ", direction=" + direction
					+ ", netBearingChange=" + netBearingChange
					+ ", specialLabel=" + specialLabel
					+ ", routeSegmentIndex=" + routeSegmentIndex + "}";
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

	private static final float[] SEVERITY_THRESHOLDS = {5, 15, 30, 60, 90, 120};
	private static final int MIN_SEVERITY_ANGLE = 5;

	private float windowDistanceApproach = 80;
	private float windowDistanceExit = 40;
	private float compoundThresholdClose = 60;
	private float compoundThresholdFar = 150;

	public TurnSeverityComputer() {
	}

	public TurnSeverityComputer setWindowDistanceApproach(float meters) {
		this.windowDistanceApproach = meters;
		return this;
	}

	public TurnSeverityComputer setWindowDistanceExit(float meters) {
		this.windowDistanceExit = meters;
		return this;
	}

	public TurnSeverityComputer setCompoundThresholdClose(float meters) {
		this.compoundThresholdClose = meters;
		return this;
	}

	public TurnSeverityComputer setCompoundThresholdFar(float meters) {
		this.compoundThresholdFar = meters;
		return this;
	}

	public TurnSeverityComputer setSpeedProfile(float defaultSpeedMps) {
		if (defaultSpeedMps > 20) {
			windowDistanceApproach = 100;
			windowDistanceExit = 50;
		} else if (defaultSpeedMps > 10) {
			windowDistanceApproach = 80;
			windowDistanceExit = 40;
		} else if (defaultSpeedMps > 3) {
			windowDistanceApproach = 50;
			windowDistanceExit = 25;
		} else {
			windowDistanceApproach = 30;
			windowDistanceExit = 15;
		}
		return this;
	}

	public List<TurnSeverity> computeSeverityProfile(List<RouteSegmentResult> segments) {
		List<TurnSeverity> result = new ArrayList<>();
		if (segments == null || segments.isEmpty()) {
			return result;
		}
		for (int i = 1; i < segments.size(); i++) {
			TurnType tt = segments.get(i).getTurnType();
			if (tt == null || tt.getValue() == TurnType.C || tt.isRoundAbout()) {
				continue;
			}
			float approachBearing = computeApproachBearing(segments, i);
			float exitBearing = computeExitBearing(segments, i);
			float netBearingChange = (float) Math.toDegrees(
					MapUtils.alignAngleDifference(Math.toRadians(exitBearing - approachBearing)));
			if (Math.abs(netBearingChange) < MIN_SEVERITY_ANGLE) {
				continue;
			}
			float cumulativeBearingChange = computeCumulativeBearingChange(segments, i);
			float effectiveChange = Math.max(Math.abs(netBearingChange),
					Math.abs(cumulativeBearingChange));
			int severity = classifySeverity(effectiveChange);
			Direction direction;
			if (netBearingChange > MIN_SEVERITY_ANGLE) {
				direction = Direction.LEFT;
			} else if (netBearingChange < -MIN_SEVERITY_ANGLE) {
				direction = Direction.RIGHT;
			} else {
				direction = Direction.STRAIGHT;
			}
			SpecialLabel specialLabel = classifySpecial(netBearingChange);
			SpecialLabel elevationLabel = detectElevationHazard(segments, i);
			if (elevationLabel != SpecialLabel.NONE) {
				specialLabel = elevationLabel;
			}
			result.add(new TurnSeverity(severity, direction, netBearingChange,
					specialLabel, i));
		}
		return result;
	}

	public List<CompoundTurn> buildCompoundTurns(List<TurnSeverity> severities,
	                                              List<RouteSegmentResult> segments) {
		List<CompoundTurn> result = new ArrayList<>();
		if (severities == null || severities.isEmpty()) {
			return result;
		}
		int i = 0;
		while (i < severities.size()) {
			TurnSeverity primary = severities.get(i);
			if (primary.direction == Direction.STRAIGHT) {
				i++;
				continue;
			}
			TurnSeverity secondary = null;
			String connector = null;
			if (i + 1 < severities.size()) {
				TurnSeverity next = severities.get(i + 1);
				if (next.direction != Direction.STRAIGHT) {
					float distToNext = computeDistanceBetweenTurns(segments, primary.routeSegmentIndex,
							next.routeSegmentIndex);
					if (distToNext <= compoundThresholdClose) {
						connector = "into";
						secondary = next;
					} else if (distToNext <= compoundThresholdFar) {
						connector = "and";
						secondary = next;
					}
				}
			}
			result.add(new CompoundTurn(primary, secondary, connector));
			if (secondary != null) {
				i += 2;
			} else {
				i++;
			}
		}
		return result;
	}

	float computeApproachBearing(List<RouteSegmentResult> segments, int turnIndex) {
		RouteSegmentResult prev = segments.get(turnIndex - 1);
		RouteSegmentResult current = segments.get(turnIndex);
		float dist = Math.min(prev.getDistance(), windowDistanceApproach);
		return prev.getBearingEnd(prev.getEndPointIndex(), dist);
	}

	float computeExitBearing(List<RouteSegmentResult> segments, int turnIndex) {
		RouteSegmentResult current = segments.get(turnIndex);
		float dist = Math.min(current.getDistance(), windowDistanceExit);
		return current.getBearingBegin(current.getStartPointIndex(), dist);
	}

	float computeCumulativeBearingChange(List<RouteSegmentResult> segments, int turnIndex) {
		RouteSegmentResult prev = segments.get(turnIndex - 1);
		RouteSegmentResult current = segments.get(turnIndex);
		RouteDataObject prevObj = prev.getObject();
		RouteDataObject currentObj = current.getObject();
		boolean prevPlus = prev.getStartPointIndex() < prev.getEndPointIndex();
		boolean currentPlus = current.getStartPointIndex() < current.getEndPointIndex();
		float totalBearingChange = 0;
		float windowSize = windowDistanceApproach;
		float approachBearing = computeApproachBearing(segments, turnIndex);
		float prevBearing = approachBearing;
		float distCovered = 0;
		int prevIdx = prev.getEndPointIndex();
		int step = prevPlus ? -1 : 1;
		int limit = prevPlus ? prev.getStartPointIndex() : prev.getStartPointIndex();
		for (int p = prevIdx; distCovered < windowSize; p += step) {
			if (prevPlus ? p < limit : p > limit) break;
			if (p < 0 || p >= prevObj.getPointsLength() - 1) break;
			double bearing = prevObj.directionRoute(p, prevPlus, 5);
			bearing = (float) (bearing / Math.PI * 180);
			if (prevBearing != approachBearing) {
				float diff = (float) MapUtils.alignAngleDifference(
						Math.toRadians(bearing - prevBearing));
				totalBearingChange += diff;
			}
			prevBearing = (float) bearing;
			int nextP = p + step;
			if (nextP >= 0 && nextP < prevObj.getPointsLength()) {
				distCovered += MapUtils.squareRootDist31(
						prevObj.getPoint31XTile(p), prevObj.getPoint31YTile(p),
						prevObj.getPoint31XTile(nextP), prevObj.getPoint31YTile(nextP));
			} else {
				break;
			}
		}
		return (float) Math.toDegrees(totalBearingChange);
	}

	float computeDistanceBetweenTurns(List<RouteSegmentResult> segments,
	                                    int fromIndex, int toIndex) {
		float dist = 0;
		for (int i = fromIndex; i < toIndex && i < segments.size(); i++) {
			dist += segments.get(i).getDistance();
		}
		return dist;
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
		if (absChange >= 80 && absChange <= 100) {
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
		float prevDist = prevHeights.length >= 2 ? prevHeights[prevHeights.length - 2] : 0;
		float approachDist = 0;
		float approachStartElev = Float.MIN_VALUE;
		float maxHeight = Float.MIN_VALUE;
		boolean rising = false;
		for (int i = prevHeights.length - 1; i >= 2; i -= 2) {
			float dist = prevHeights[i - 2];
			float h = prevHeights[i - 1];
			if (approachStartElev == Float.MIN_VALUE) {
				approachStartElev = h;
			}
			if (h > maxHeight) {
				maxHeight = h;
			}
			if (prevElev > h && !rising) {
				rising = true;
			}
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