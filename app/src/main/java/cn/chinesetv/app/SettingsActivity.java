package cn.chinesetv.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.TextView;

import java.io.File;
import java.util.Locale;

public final class SettingsActivity extends Activity {
    static final String EXTRA_SOURCE_CHANGED = "source_changed";
    static final String EXTRA_DISPLAY_MODE_CHANGED = "display_mode_changed";
    static final String EXTRA_QUALITY_CHANGED = "quality_changed";
    private static final int REQUEST_UNKNOWN_APP_SOURCES = 2001;

    private TextView versionBadgeView;
    private TextView sourceValueView;
    private TextView qualityValueView;
    private TextView displayModeValueView;
    private TextView updateStatusView;
    private TextView updateActionView;
    private View sourceItem;
    private View qualityItem;
    private View displayModeItem;
    private View updateItem;

    private PlaylistSource selectedSource;
    private int selectedQuality;
    private int selectedDisplayMode;
    private boolean sourceChanged;
    private boolean qualityChanged;
    private boolean displayModeChanged;
    private boolean checkingUpdate;
    private boolean downloadingUpdate;
    private AppUpdater.ReleaseInfo latestRelease;
    private File pendingInstallApk;
    private AppUpdater.ReleaseInfo pendingInstallRelease;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_settings);

        Button backButton = (Button) findViewById(R.id.settings_back);
        versionBadgeView = (TextView) findViewById(R.id.settings_version_badge);
        sourceValueView = (TextView) findViewById(R.id.setting_source_value);
        qualityValueView = (TextView) findViewById(R.id.setting_quality_value);
        displayModeValueView = (TextView) findViewById(R.id.setting_display_mode_value);
        updateStatusView = (TextView) findViewById(R.id.setting_update_status);
        updateActionView = (TextView) findViewById(R.id.setting_update_action);
        sourceItem = findViewById(R.id.setting_source_item);
        qualityItem = findViewById(R.id.setting_quality_item);
        displayModeItem = findViewById(R.id.setting_display_mode_item);
        updateItem = findViewById(R.id.setting_update_item);

        String versionName = AppUpdater.getCurrentVersionName(this);
        int versionCode = AppUpdater.getCurrentVersionCode(this);
        versionBadgeView.setText(getString(R.string.version_badge, versionName, versionCode));
        updateStatusView.setText(getString(R.string.update_current_version, versionName));

        selectedSource = AppPreferences.getSelectedSource(this);
        selectedQuality = AppPreferences.getVideoQuality(this);
        selectedDisplayMode = AppPreferences.getDisplayMode(this);
        refreshSettingValues();

        backButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                finish();
            }
        });
        sourceItem.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                showSourceDialog();
            }
        });
        qualityItem.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                showQualityDialog();
            }
        });
        displayModeItem.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                showDisplayModeDialog();
            }
        });
        updateItem.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                if (downloadingUpdate) {
                    return;
                }
                if (latestRelease != null && latestRelease.hasUpdate) {
                    showUpdateDialog(latestRelease);
                } else {
                    checkForUpdate();
                }
            }
        });

        sourceItem.requestFocus();
    }

    private void refreshSettingValues() {
        sourceValueView.setText(selectedSource.label);
        String[] qualities = getResources().getStringArray(R.array.video_qualities);
        int qIndex = selectedQuality >= 0 && selectedQuality < qualities.length
                ? selectedQuality : 0;
        qualityValueView.setText(qualities[qIndex]);
        String[] modes = getResources().getStringArray(R.array.display_modes);
        int mIndex = selectedDisplayMode >= 0 && selectedDisplayMode < modes.length
                ? selectedDisplayMode : 0;
        displayModeValueView.setText(modes[mIndex]);
    }

    private void updateResultIntent() {
        Intent data = new Intent();
        data.putExtra(EXTRA_SOURCE_CHANGED, sourceChanged);
        data.putExtra(EXTRA_QUALITY_CHANGED, qualityChanged);
        data.putExtra(EXTRA_DISPLAY_MODE_CHANGED, displayModeChanged);
        setResult(RESULT_OK, data);
    }

    private void showSourceDialog() {
        final String[] labels = PlaylistSource.optionLabels();
        final int selectedIndex = PlaylistSource.indexOf(selectedSource);
        new AlertDialog.Builder(this)
                .setTitle(R.string.source_title)
                .setSingleChoiceItems(labels, selectedIndex, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        PlaylistSource chosen = PlaylistSource.ALL_OPTIONS[which];
                        if (chosen != selectedSource) {
                            selectedSource = chosen;
                            AppPreferences.setSelectedSource(SettingsActivity.this, chosen);
                            sourceChanged = true;
                            updateResultIntent();
                            refreshSettingValues();
                        }
                        dialog.dismiss();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showQualityDialog() {
        final String[] labels = getResources().getStringArray(R.array.video_qualities);
        new AlertDialog.Builder(this)
                .setTitle(R.string.quality_title)
                .setSingleChoiceItems(labels, selectedQuality, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which != selectedQuality) {
                            selectedQuality = which;
                            AppPreferences.setVideoQuality(SettingsActivity.this, which);
                            MiguLiveLoader.clearCache();
                            qualityChanged = true;
                            updateResultIntent();
                            refreshSettingValues();
                        }
                        dialog.dismiss();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showDisplayModeDialog() {
        final String[] labels = getResources().getStringArray(R.array.display_modes);
        new AlertDialog.Builder(this)
                .setTitle(R.string.display_mode_title)
                .setSingleChoiceItems(labels, selectedDisplayMode, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which != selectedDisplayMode) {
                            selectedDisplayMode = which;
                            AppPreferences.setDisplayMode(SettingsActivity.this, which);
                            displayModeChanged = true;
                            updateResultIntent();
                            refreshSettingValues();
                        }
                        dialog.dismiss();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void checkForUpdate() {
        if (checkingUpdate || downloadingUpdate) {
            return;
        }
        checkingUpdate = true;
        final String currentVersion = AppUpdater.getCurrentVersionName(this);
        updateStatusView.setText(R.string.update_checking);
        updateActionView.setText(R.string.update_checking_short);

        new AsyncTask<Void, Void, AppUpdater.ReleaseInfo>() {
            @Override
            protected AppUpdater.ReleaseInfo doInBackground(Void... ignored) {
                try {
                    return AppUpdater.checkForUpdate(currentVersion);
                } catch (Exception e) {
                    return null;
                }
            }

            @Override
            protected void onPostExecute(AppUpdater.ReleaseInfo info) {
                if (isFinishing()) {
                    return;
                }
                checkingUpdate = false;
                if (info == null) {
                    updateStatusView.setText(R.string.update_check_failed);
                    updateActionView.setText(R.string.setting_action_retry);
                    return;
                }
                latestRelease = info;
                if (info.hasUpdate) {
                    updateStatusView.setText(getString(R.string.update_available_status, info.tagName));
                    updateActionView.setText(R.string.setting_action_update);
                    showUpdateDialog(info);
                } else {
                    updateStatusView.setText(getString(R.string.update_latest, currentVersion));
                    updateActionView.setText(R.string.setting_action_check);
                }
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private void showUpdateDialog(final AppUpdater.ReleaseInfo info) {
        StringBuilder message = new StringBuilder();
        message.append(getString(
                R.string.update_dialog_summary,
                AppUpdater.getCurrentVersionName(this),
                info.versionName));
        if (info.apkSizeBytes > 0) {
            message.append('\n').append(getString(
                    R.string.update_dialog_size,
                    formatFileSize(info.apkSizeBytes)));
        }
        if (info.releaseNotes != null && info.releaseNotes.length() > 0) {
            message.append("\n\n").append(info.releaseNotes);
        }

        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.update_dialog_title, info.tagName))
                .setMessage(message.toString())
                .setPositiveButton(R.string.update_download_install, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        startApkDownload(info);
                    }
                })
                .setNeutralButton(R.string.update_open_browser, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        openInBrowser(info.preferredBrowserDownloadUrl());
                    }
                })
                .setNegativeButton(R.string.update_later, null)
                .show();
    }

    private void startApkDownload(final AppUpdater.ReleaseInfo info) {
        if (downloadingUpdate) {
            return;
        }
        downloadingUpdate = true;
        updateStatusView.setText(getString(R.string.update_downloading_start, info.tagName));
        updateActionView.setText(R.string.update_downloading_short);

        new AsyncTask<Void, Integer, File>() {
            @Override
            protected File doInBackground(Void... ignored) {
                try {
                    return AppUpdater.downloadApk(
                            getApplicationContext(),
                            info,
                            new AppUpdater.DownloadProgressListener() {
                                @Override
                                public void onProgress(int percent, long downloadedBytes, long totalBytes) {
                                    publishProgress(percent, (int) (downloadedBytes / 1024L));
                                }
                            });
                } catch (Exception e) {
                    return null;
                }
            }

            @Override
            protected void onProgressUpdate(Integer... values) {
                if (isFinishing() || values == null || values.length < 2) {
                    return;
                }
                int percent = values[0];
                int downloadedKb = values[1];
                if (percent >= 0) {
                    updateStatusView.setText(getString(
                            R.string.update_downloading_percent,
                            info.tagName,
                            percent));
                } else {
                    updateStatusView.setText(getString(
                            R.string.update_downloading_kb,
                            info.tagName,
                            downloadedKb));
                }
            }

            @Override
            protected void onPostExecute(File apkFile) {
                if (isFinishing()) {
                    return;
                }
                downloadingUpdate = false;
                if (apkFile == null) {
                    updateStatusView.setText(R.string.update_download_failed);
                    updateActionView.setText(R.string.setting_action_retry);
                    return;
                }
                updateStatusView.setText(getString(R.string.update_download_done, info.tagName));
                updateActionView.setText(R.string.setting_action_install);
                launchInstaller(apkFile, info);
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private void launchInstaller(final File apkFile, final AppUpdater.ReleaseInfo info) {
        if (!AppUpdater.canInstallPackages(this)) {
            pendingInstallApk = apkFile;
            pendingInstallRelease = info;
            new AlertDialog.Builder(this)
                    .setTitle(R.string.update_permission_title)
                    .setMessage(R.string.update_permission_message)
                    .setPositiveButton(R.string.update_permission_grant, new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            try {
                                startActivityForResult(
                                        AppUpdater.buildUnknownAppSourcesIntent(SettingsActivity.this),
                                        REQUEST_UNKNOWN_APP_SOURCES);
                            } catch (Exception e) {
                                startInstallerActivity(apkFile, info);
                            }
                        }
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return;
        }
        startInstallerActivity(apkFile, info);
    }

    private void startInstallerActivity(File apkFile, final AppUpdater.ReleaseInfo info) {
        try {
            startActivity(AppUpdater.buildInstallIntent(this, apkFile));
        } catch (Exception e) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.update_install_failed_title)
                    .setMessage(R.string.update_install_failed_message)
                    .setPositiveButton(R.string.update_open_browser, new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            openInBrowser(info.preferredBrowserDownloadUrl());
                        }
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_UNKNOWN_APP_SOURCES
                && pendingInstallApk != null
                && pendingInstallApk.exists()
                && pendingInstallRelease != null) {
            File apk = pendingInstallApk;
            AppUpdater.ReleaseInfo info = pendingInstallRelease;
            pendingInstallApk = null;
            pendingInstallRelease = null;
            if (AppUpdater.canInstallPackages(this)) {
                startInstallerActivity(apk, info);
            }
        }
    }

    private void openInBrowser(String url) {
        if (url == null || url.length() == 0) {
            return;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception ignored) {
            updateStatusView.setText(R.string.update_browser_failed);
        }
    }

    private static String formatFileSize(long bytes) {
        if (bytes >= 1024L * 1024L) {
            return String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0));
        }
        return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
    }
}
