package app.morphe.extension.newx.misc;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;

import app.morphe.extension.crimera.settings.CustomScreenFragment;
import app.morphe.extension.crimera.settings.SettingsUi;
import app.morphe.extension.newx.settings.NewXSettingsActivity;
import app.morphe.extension.newx.ui.Theme;
import app.morphe.extension.shared.StringRef;

/** One auto-like switch per logged-in account. */
@SuppressWarnings("deprecation")
public final class AutoLikeAccountsFragment extends CustomScreenFragment {
    @Override
    public View onCreateView(
            LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState
    ) {
        Context context = getActivity();
        ScrollView scroll = new ScrollView(context);
        scroll.setBackgroundColor(SettingsUi.backgroundColor(context));

        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content, new ViewGroup.LayoutParams(-1, -2));

        TextView summary = SettingsUi.summaryText(context);
        summary.setText(StringRef.str("piko_newx_inline_download_auto_like_accounts_summary"));
        int horizontal = Theme.dpToPx(context, 24f);
        int vertical = Theme.dpToPx(context, 16f);
        summary.setPadding(horizontal, vertical, horizontal, vertical);
        content.addView(summary, new LinearLayout.LayoutParams(-1, -2));

        AutoLikeDownloads.accounts(context).forEach((id, username) -> {
            SettingsUi.SwitchRow row = SettingsUi.switchRow(
                    context, "@" + username, null, AutoLikeDownloads.isEnabled(id));
            row.setOnCheckedChangeListener(checked -> AutoLikeDownloads.setEnabled(id, checked));
            content.addView(row, new LinearLayout.LayoutParams(-1, -2));
        });
        return scroll;
    }

    @Override
    public void onResume() {
        super.onResume();
        Activity activity = getActivity();
        if (activity instanceof NewXSettingsActivity settingsActivity) {
            settingsActivity.setPageTitle(StringRef.str("piko_newx_inline_download_auto_like_accounts_title"));
        }
    }
}
