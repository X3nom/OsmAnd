package net.osmand.plus.plugins.rallycopilot.actions;

import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import net.osmand.plus.OsmandApplication;
import net.osmand.plus.R;
import net.osmand.plus.activities.MapActivity;
import net.osmand.plus.plugins.rallycopilot.RallyCopilotPlugin;
import net.osmand.plus.plugins.PluginsHelper;
import net.osmand.plus.quickaction.QuickAction;
import net.osmand.plus.quickaction.QuickActionType;
import net.osmand.plus.utils.UiUtilities;

public class ToggleRallyCopilotAction extends QuickAction {

	public ToggleRallyCopilotAction() {
		super(TYPE);
	}

	public ToggleRallyCopilotAction(QuickAction quickAction) {
		super(quickAction);
	}

	public static final QuickActionType TYPE = new QuickActionType(
			"rally_copilot.toggle".hashCode(),
			"rally_copilot.toggle",
			ToggleRallyCopilotAction.class)
			.nameRes(R.string.plugin_rally_copilot_name)
			.nameActionRes(R.string.quick_action_verb_turn_on_off)
			.iconRes(R.drawable.ic_action_info_dark)
			.category(QuickActionType.NAVIGATION);

	@Override
	public void execute(@NonNull MapActivity mapActivity, @Nullable Bundle params) {
		RallyCopilotPlugin plugin = PluginsHelper.getPlugin(RallyCopilotPlugin.class);
		if (plugin != null) {
			plugin.RALLY_COPILOT_ENABLED.set(!plugin.RALLY_COPILOT_ENABLED.get());
		}
	}

	@Override
	public void drawUI(@NonNull ViewGroup parent, @NonNull MapActivity mapActivity, boolean nightMode) {
		View view = UiUtilities.inflate(parent.getContext(), nightMode,
				R.layout.quick_action_with_text, parent, false);
		((TextView) view.findViewById(R.id.text)).setText(
				R.string.rally_copilot_toggle_description);
		parent.addView(view);
	}

	@Override
	public String getActionText(@NonNull OsmandApplication app) {
		String nameRes = app.getString(R.string.rally_copilot_toggle);
		String actionName = isActionWithSlash(app)
				? app.getString(R.string.shared_string_disable)
				: app.getString(R.string.shared_string_enable);
		return app.getString(R.string.ltr_or_rtl_combine_via_dash, actionName, nameRes);
	}

	@Override
	public boolean isActionWithSlash(@NonNull OsmandApplication app) {
		RallyCopilotPlugin plugin = PluginsHelper.getPlugin(RallyCopilotPlugin.class);
		return plugin != null && plugin.RALLY_COPILOT_ENABLED.get();
	}
}