package net.osmand.plus.plugins.rallycopilot;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import net.osmand.Location;
import net.osmand.PlatformUtil;
import net.osmand.plus.OsmandApplication;
import net.osmand.plus.R;
import net.osmand.plus.plugins.OsmandPlugin;
import net.osmand.plus.plugins.rallycopilot.actions.ToggleRallyCopilotAction;
import net.osmand.plus.quickaction.QuickActionType;
import net.osmand.plus.settings.backend.ApplicationMode;
import net.osmand.plus.settings.backend.preferences.CommonPreference;
import net.osmand.plus.settings.fragments.SettingsScreenType;

import java.util.Collections;
import java.util.List;

public class RallyCopilotPlugin extends OsmandPlugin {

	public static final String ID = "osmand.rallycopilot";
	private static final String COMPONENT = "net.osmand.rallycopilotPlugin";
	private static final org.apache.commons.logging.Log LOG = PlatformUtil.getLog(RallyCopilotPlugin.class);

	public static final String RALLY_COPILOT_ENABLED_ID = "rally_copilot_enabled";
	public static final String RALLY_COPILOT_COMPOUND_TURNS_ID = "rally_copilot_compound_turns";
	public static final String RALLY_COPILOT_COMPOUND_THRESHOLD_CLOSE_ID = "rally_copilot_compound_threshold_close_m";
	public static final String RALLY_COPILOT_COMPOUND_THRESHOLD_FAR_ID = "rally_copilot_compound_threshold_far_m";
	public static final String RALLY_COPILOT_ELEVATION_WARNINGS_ID = "rally_copilot_elevation_warnings";
	public static final String RALLY_COPILOT_ANNOUNCE_TIMING_ID = "rally_copilot_announce_timing";

	public final CommonPreference<Boolean> RALLY_COPILOT_ENABLED;
	public final CommonPreference<Boolean> RALLY_COPILOT_COMPOUND_TURNS;
	public final CommonPreference<Float> RALLY_COPILOT_COMPOUND_THRESHOLD_CLOSE;
	public final CommonPreference<Float> RALLY_COPILOT_COMPOUND_THRESHOLD_FAR;
	public final CommonPreference<Boolean> RALLY_COPILOT_ELEVATION_WARNINGS;
	public final CommonPreference<String> RALLY_COPILOT_ANNOUNCE_TIMING;

	private RallyCopilotAnnouncer announcer;
	private QuickActionType quickActionType;

	public RallyCopilotPlugin(@NonNull OsmandApplication app) {
		super(app);

		RALLY_COPILOT_ENABLED = registerBooleanPreference(RALLY_COPILOT_ENABLED_ID, false).makeProfile();
		RALLY_COPILOT_COMPOUND_TURNS = registerBooleanPreference(RALLY_COPILOT_COMPOUND_TURNS_ID, true).makeProfile();
		RALLY_COPILOT_COMPOUND_THRESHOLD_CLOSE = registerFloatPreference(RALLY_COPILOT_COMPOUND_THRESHOLD_CLOSE_ID, 15f).makeProfile();
		RALLY_COPILOT_COMPOUND_THRESHOLD_FAR = registerFloatPreference(RALLY_COPILOT_COMPOUND_THRESHOLD_FAR_ID, 60f).makeProfile();
		RALLY_COPILOT_ELEVATION_WARNINGS = registerBooleanPreference(RALLY_COPILOT_ELEVATION_WARNINGS_ID, true).makeProfile();
		RALLY_COPILOT_ANNOUNCE_TIMING = registerStringPreference(RALLY_COPILOT_ANNOUNCE_TIMING_ID, "alongside").makeProfile();

		quickActionType = new QuickActionType(ID.hashCode(),
				"rally_copilot.toggle",
				ToggleRallyCopilotAction.class).
				nameRes(R.string.rally_copilot_toggle).
				iconRes(R.drawable.ic_action_info_dark).
				category(QuickActionType.NAVIGATION);
	}

	@Override
	public String getId() {
		return ID;
	}

	@Override
	public String getName() {
		return app.getString(R.string.plugin_rally_copilot_name);
	}

	@Override
	public CharSequence getDescription(boolean linksEnabled) {
		return app.getString(R.string.plugin_rally_copilot_description);
	}

	@Override
	public String getComponentId1() {
		return COMPONENT;
	}

	@DrawableRes
	@Override
	public int getLogoResourceId() {
		return R.drawable.ic_action_info_dark;
	}

	@Nullable
	@Override
	public SettingsScreenType getSettingsScreenType() {
		return null;
	}

	@Override
	public List<ApplicationMode> getAddedAppModes() {
		return Collections.singletonList(ApplicationMode.CAR);
	}

	@NonNull
	public RallyCopilotAnnouncer getAnnouncer() {
		if (announcer == null) {
			announcer = new RallyCopilotAnnouncer(app, this);
		}
		return announcer;
	}

	@Override
	public void updateLocation(Location location) {
		if (location != null && RALLY_COPILOT_ENABLED.get()) {
			getAnnouncer().updateLocation(location);
		}
	}

	@Override
	public boolean suppressDefaultTurnAnnouncements() {
		return RALLY_COPILOT_ENABLED.get();
	}

	@Override
	public void newRouteIsCalculated(boolean newRoute) {
		LOG.info("RallyCopilot: newRouteIsCalculated(" + newRoute + ") enabled=" + RALLY_COPILOT_ENABLED.get());
		if (RALLY_COPILOT_ENABLED.get()) {
			getAnnouncer().onRouteCalculated(newRoute);
		}
	}

	@Override
	protected List<QuickActionType> getQuickActionTypes() {
		return Collections.singletonList(quickActionType);
	}
}