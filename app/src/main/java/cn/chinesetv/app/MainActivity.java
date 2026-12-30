package cn.chinesetv.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.AsyncTask;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.view.GestureDetector;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class MainActivity extends Activity {
    private static final int SWIPE_DISTANCE_DP = 64;
    private static final int SWIPE_VELOCITY_DP = 200;
    private static final int REQUEST_SETTINGS = 1001;
    private static final long OVERLAY_AUTO_HIDE_MS = 10000L;
    private static final long MENU_LONG_PRESS_MS = 550L;
    private static final long VIDEO_CHECK_DELAY_MS = 2500L;

    private final List<Channel> allChannels = new ArrayList<Channel>();
    private final List<Channel> visibleChannels = new ArrayList<Channel>();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    private final Runnable hideAllOverlaysRunnable = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || dialogOpen || playingChannel == null) {
                return;
            }
            hideAllOverlays();
        }
    };

    private final Runnable menuLongPressRunnable = new Runnable() {
        @Override
        public void run() {
            menuLongPressTriggered = true;
            showQuickBar(true);
        }
    };

    private final Runnable checkVideoRenderedRunnable = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || playingChannel == null || !playingChannel.isMiguDirect()) {
                return;
            }
            if (currentVideoWidth <= 0 || currentVideoHeight <= 0) {
                if (!h264FallbackAttempted && activeQualitySnapshot == AppPreferences.QUALITY_UHD) {
                    h264FallbackAttempted = true;
                    MiguLiveLoader.invalidateCache(playingChannel.miguPid);
                    playResolvedChannel(playingChannel, AppPreferences.QUALITY_HD);
                }
            }
        }
    };

    private AspectRatioVideoView videoView;
    private View channelPanel;
    private View infoBar;
    private View quickBar;
    private ListView channelList;
    private EditText searchView;
    private TextView statusView;
    private TextView quickBarTitleView;
    private Button settingsButton;
    private Button retryButton;
    private Button displayModeButton;
    private Button quickQualityButton;
    private Button quickAspectButton;
    private Button quickSettingsButton;
    private ChannelAdapter adapter;
    private PlaylistSource selectedSource = PlaylistSource.AUTO;
    private int selectedDisplayMode = AspectRatioVideoView.MODE_FIT;
    private int selectedQuality = AppPreferences.QUALITY_AUTO;
    private int activeQualitySnapshot = AppPreferences.QUALITY_AUTO;
    private Channel playingChannel;
    private int currentVideoWidth;
    private int currentVideoHeight;
    private boolean loading;
    private boolean dialogOpen;
    private boolean menuLongPressTriggered;
    private boolean menuKeyTracking;
    private boolean h264FallbackAttempted;
    private boolean stoppedInBackground;
    private int loadGeneration;
    private int playGeneration;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_main);
        AppUpdater.cleanupApkFiles(this);

        videoView = (AspectRatioVideoView) findViewById(R.id.video);
        channelPanel = findViewById(R.id.channel_panel);
        infoBar = findViewById(R.id.info_bar);
        quickBar = findViewById(R.id.quick_bar);
        channelList = (ListView) findViewById(R.id.channel_list);
        searchView = (EditText) findViewById(R.id.channel_search);
        statusView = (TextView) findViewById(R.id.status);
        quickBarTitleView = (TextView) findViewById(R.id.quick_bar_title);
        settingsButton = (Button) findViewById(R.id.settings_button);
        retryButton = (Button) findViewById(R.id.retry_button);
        displayModeButton = (Button) findViewById(R.id.display_mode_button);
        quickQualityButton = (Button) findViewById(R.id.quick_quality_button);
        quickAspectButton = (Button) findViewById(R.id.quick_aspect_button);
        quickSettingsButton = (Button) findViewById(R.id.quick_settings_button);

        videoView.initializePlayer(new PlayerCallbacks() {
            @Override
            public void onVideoSizeChanged(int width, int height) {
                currentVideoWidth = width;
                currentVideoHeight = height;
                uiHandler.removeCallbacks(checkVideoRenderedRunnable);
                updatePlayingStatusText();
            }

            @Override
            public void onReady() {
                updatePlayingStatusText();
                resetAutoHideTimer();
                if (playingChannel != null
                        && playingChannel.isMiguDirect()
                        && activeQualitySnapshot == AppPreferences.QUALITY_UHD
                        && (currentVideoWidth <= 0 || currentVideoHeight <= 0)) {
                    uiHandler.removeCallbacks(checkVideoRenderedRunnable);
                    uiHandler.postDelayed(checkVideoRenderedRunnable, VIDEO_CHECK_DELAY_MS);
                }
            }

            @Override
            public void onError() {
                uiHandler.removeCallbacks(checkVideoRenderedRunnable);
                if (playingChannel != null && playingChannel.isMiguDirect()) {
                    MiguLiveLoader.invalidateCache(playingChannel.miguPid);
                    if (!h264FallbackAttempted
                            && activeQualitySnapshot == AppPreferences.QUALITY_UHD) {
                        h264FallbackAttempted = true;
                        playResolvedChannel(playingChannel, AppPreferences.QUALITY_HD);
                        return;
                    }
                }
                statusView.setText(R.string.play_failed);
                if (quickBar.getVisibility() != View.VISIBLE) {
                    infoBar.setVisibility(View.VISIBLE);
                }
                resetAutoHideTimer();
            }
        });

        selectedSource = AppPreferences.getSelectedSource(this);
        setDisplayMode(AppPreferences.getDisplayMode(this));
        setVideoQuality(AppPreferences.getVideoQuality(this));

        configureTouchControls();
        adaptLayoutToScreen();

        adapter = new ChannelAdapter(this, visibleChannels);
        channelList.setAdapter(adapter);
        channelList.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                playChannel(position);
                showChannelPanel(false);
            }
        });
        searchView.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence text, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence text, int start, int before, int count) {
                filterChannels(text.toString());
                resetAutoHideTimer();
            }

            @Override
            public void afterTextChanged(Editable text) {
            }
        });
        View.OnClickListener openSettingsClick = new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                openSettings();
            }
        };
        settingsButton.setOnClickListener(openSettingsClick);
        quickSettingsButton.setOnClickListener(openSettingsClick);
        retryButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                loadChannels(false);
            }
        });
        View.OnClickListener displayModeClick = new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                showDisplayModeDialog();
            }
        };
        displayModeButton.setOnClickListener(displayModeClick);
        quickAspectButton.setOnClickListener(displayModeClick);
        quickQualityButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                showQualityDialog();
            }
        });

        loadChannels(false);
        checkForUpdateSilently();
    }

    private void openSettings() {
        cancelAutoHideTimer();
        Intent intent = new Intent(this, SettingsActivity.class);
        startActivityForResult(intent, REQUEST_SETTINGS);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_SETTINGS) {
            return;
        }
        PlaylistSource latestSource = AppPreferences.getSelectedSource(this);
        int latestDisplayMode = AppPreferences.getDisplayMode(this);
        int latestQuality = AppPreferences.getVideoQuality(this);

        boolean sourceChanged = latestSource != selectedSource
                || (data != null && data.getBooleanExtra(SettingsActivity.EXTRA_SOURCE_CHANGED, false));
        boolean displayModeChanged = latestDisplayMode != selectedDisplayMode
                || (data != null && data.getBooleanExtra(SettingsActivity.EXTRA_DISPLAY_MODE_CHANGED, false));
        boolean qualityChanged = latestQuality != selectedQuality
                || (data != null && data.getBooleanExtra(SettingsActivity.EXTRA_QUALITY_CHANGED, false));

        selectedSource = latestSource;
        if (displayModeChanged) {
            setDisplayMode(latestDisplayMode);
        }
        if (qualityChanged) {
            setVideoQuality(latestQuality);
        }
        if (sourceChanged) {
            stoppedInBackground = false;
            loadChannels(true);
        } else if (qualityChanged && playingChannel != null) {
            stoppedInBackground = false;
            replayCurrentChannel();
        }
        resetAutoHideTimer();
    }

    private void checkForUpdateSilently() {
        final String currentVersion = AppUpdater.getCurrentVersionName(this);
        new AsyncTask<Void, Void, AppUpdater.ReleaseInfo>() {
            @Override
            protected AppUpdater.ReleaseInfo doInBackground(Void... ignored) {
                try {
                    return AppUpdater.checkForUpdate(currentVersion);
                } catch (Exception ignoredError) {
                    return null;
                }
            }

            @Override
            protected void onPostExecute(AppUpdater.ReleaseInfo info) {
                if (isFinishing() || info == null || !info.hasUpdate) {
                    return;
                }
                settingsButton.setText(R.string.settings_button_update);
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private void showDisplayModeDialog() {
        final String[] labels = getResources().getStringArray(R.array.display_modes);
        dialogOpen = true;
        cancelAutoHideTimer();
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.display_mode_title)
                .setSingleChoiceItems(labels, selectedDisplayMode, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        setDisplayMode(which);
                        AppPreferences.setDisplayMode(MainActivity.this, which);
                        d.dismiss();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                dialogOpen = false;
                resetAutoHideTimer();
            }
        });
        dialog.show();
    }

    private void showQualityDialog() {
        final String[] labels = getResources().getStringArray(R.array.video_qualities);
        dialogOpen = true;
        cancelAutoHideTimer();
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.quality_title)
                .setSingleChoiceItems(labels, selectedQuality, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        boolean changed = which != selectedQuality;
                        setVideoQuality(which);
                        AppPreferences.setVideoQuality(MainActivity.this, which);
                        d.dismiss();
                        if (changed) {
                            MiguLiveLoader.clearCache();
                            replayCurrentChannel();
                        }
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                dialogOpen = false;
                resetAutoHideTimer();
            }
        });
        dialog.show();
    }

    private void setDisplayMode(int mode) {
        if (mode < AspectRatioVideoView.MODE_FIT || mode > AspectRatioVideoView.MODE_4_3) {
            mode = AspectRatioVideoView.MODE_FIT;
        }
        selectedDisplayMode = mode;
        videoView.setDisplayMode(mode);
        String[] labels = getResources().getStringArray(R.array.display_modes);
        String buttonText = getString(R.string.display_mode_button, labels[mode]);
        displayModeButton.setText(buttonText);
        quickAspectButton.setText(buttonText);
    }

    private void setVideoQuality(int quality) {
        if (quality < AppPreferences.QUALITY_AUTO || quality > AppPreferences.QUALITY_SD) {
            quality = AppPreferences.QUALITY_AUTO;
        }
        selectedQuality = quality;
        String[] shortLabels = getResources().getStringArray(R.array.video_quality_short_labels);
        quickQualityButton.setText(getString(R.string.quick_quality_button, shortLabels[quality]));
    }

    private void updatePlayingStatusText() {
        if (playingChannel == null) {
            return;
        }
        String text = (currentVideoWidth > 0 && currentVideoHeight > 0)
                ? getString(R.string.playing_with_resolution,
                        playingChannel.name, currentVideoWidth, currentVideoHeight)
                : getString(R.string.playing, playingChannel.name);
        statusView.setText(text);
        quickBarTitleView.setText(text);
    }

    private void configureTouchControls() {
        final DisplayMetrics metrics = getResources().getDisplayMetrics();
        final float minimumDistance = SWIPE_DISTANCE_DP * metrics.density;
        final float minimumVelocity = SWIPE_VELOCITY_DP * metrics.density;
        final GestureDetector gestures = new GestureDetector(this,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onDown(MotionEvent event) {
                        return true;
                    }

                    @Override
                    public boolean onSingleTapConfirmed(MotionEvent event) {
                        if (quickBar.getVisibility() == View.VISIBLE) {
                            showQuickBar(false);
                            return true;
                        }
                        return videoView.performClick();
                    }

                    @Override
                    public void onLongPress(MotionEvent event) {
                        showQuickBar(quickBar.getVisibility() != View.VISIBLE);
                    }

                    @Override
                    public boolean onFling(MotionEvent start, MotionEvent end,
                                           float velocityX, float velocityY) {
                        float distanceY = end.getY() - start.getY();
                        float distanceX = end.getX() - start.getX();
                        if (Math.abs(distanceY) < minimumDistance
                                || Math.abs(distanceY) <= Math.abs(distanceX)
                                || Math.abs(velocityY) < minimumVelocity) {
                            return false;
                        }
                        changeChannel(distanceY < 0 ? 1 : -1);
                        return true;
                    }
                });
        videoView.setClickable(true);
        videoView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                showChannelPanel(channelPanel.getVisibility() != View.VISIBLE);
            }
        });
        videoView.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View view, MotionEvent event) {
                return gestures.onTouchEvent(event);
            }
        });
    }

    private void adaptLayoutToScreen() {
        DisplayMetrics metrics = getResources().getDisplayMetrics();
        int smallestWidthDp = getResources().getConfiguration().smallestScreenWidthDp;
        int minimumWidth = getResources().getDimensionPixelSize(R.dimen.panel_min_width);
        int maximumWidth = getResources().getDimensionPixelSize(R.dimen.panel_max_width);
        float panelRatio = smallestWidthDp < 600 ? 0.46f : smallestWidthDp < 960 ? 0.40f : 0.34f;
        float maximumRatio = smallestWidthDp < 600 ? 0.52f : 0.48f;
        int targetWidth = Math.round(metrics.widthPixels * panelRatio);
        targetWidth = Math.max(minimumWidth, Math.min(maximumWidth, targetWidth));
        targetWidth = Math.min(targetWidth, Math.round(metrics.widthPixels * maximumRatio));

        ViewGroup.LayoutParams layoutParams = channelPanel.getLayoutParams();
        if (layoutParams.width != targetWidth) {
            layoutParams.width = targetWidth;
            channelPanel.setLayoutParams(layoutParams);
        }
        updateInfoBarMargin(channelPanel.getVisibility() == View.VISIBLE);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        adaptLayoutToScreen();
    }

    private void loadChannels(boolean force) {
        if (!force && loading) {
            return;
        }
        loading = true;
        final int generation = ++loadGeneration;
        final PlaylistSource requestedSource = selectedSource;
        retryButton.setEnabled(false);
        if (quickBar.getVisibility() != View.VISIBLE) {
            infoBar.setVisibility(View.VISIBLE);
        }
        statusView.setText(requestedSource.isAuto()
                ? getString(R.string.loading)
                : getString(R.string.loading_source, requestedSource.label));

        new AsyncTask<Void, Void, M3uLoader.LoadResult>() {
            @Override
            protected M3uLoader.LoadResult doInBackground(Void... ignored) {
                return M3uLoader.loadSelected(requestedSource);
            }

            @Override
            protected void onPostExecute(M3uLoader.LoadResult result) {
                if (isFinishing() || generation != loadGeneration) {
                    return;
                }
                loading = false;
                retryButton.setEnabled(true);
                allChannels.clear();
                allChannels.addAll(result.channels);
                filterChannels(searchView.getText().toString());
                if (result.fallbackUsed) {
                    statusView.setText(requestedSource.isAuto()
                            ? getString(R.string.load_failed)
                            : getString(R.string.source_load_failed, requestedSource.label));
                } else {
                    statusView.setText(getString(
                            R.string.source_loaded,
                            result.activeSource.label,
                            allChannels.size()));
                }
                int savedChannelPosition = findSavedChannelPosition();
                if (savedChannelPosition >= 0) {
                    playChannel(savedChannelPosition);
                } else if (!visibleChannels.isEmpty()) {
                    channelList.setSelection(0);
                    channelList.requestFocus();
                }
                resetAutoHideTimer();
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private void replayCurrentChannel() {
        if (playingChannel == null) {
            return;
        }
        int position = visibleChannels.indexOf(playingChannel);
        if (position >= 0) {
            playChannel(position);
        } else {
            playResolvedChannel(playingChannel);
        }
    }

    private void playChannel(int position) {
        if (position < 0 || position >= visibleChannels.size()) {
            return;
        }
        Channel channel = visibleChannels.get(position);
        adapter.setPlayingChannel(channel);
        channelList.setItemChecked(position, true);
        channelList.setSelection(position);
        playResolvedChannel(channel);
    }

    private void playResolvedChannel(final Channel channel) {
        h264FallbackAttempted = false;
        playResolvedChannel(channel, selectedQuality);
    }

    private void playResolvedChannel(final Channel channel, final int qualitySnapshot) {
        playingChannel = channel;
        activeQualitySnapshot = qualitySnapshot;
        currentVideoWidth = 0;
        currentVideoHeight = 0;
        stoppedInBackground = false;
        final int generation = ++playGeneration;

        uiHandler.removeCallbacks(checkVideoRenderedRunnable);
        AppPreferences.get(this).edit()
                .putString(AppPreferences.LAST_CHANNEL_URL_KEY, channel.url)
                .putString(AppPreferences.LAST_CHANNEL_NAME_KEY, channel.name)
                .apply();
        if (quickBar.getVisibility() != View.VISIBLE) {
            infoBar.setVisibility(View.VISIBLE);
        }
        quickBarTitleView.setText(getString(R.string.playing, channel.name));
        videoView.stopStream();
        resetAutoHideTimer();

        if (channel.isMiguDirect()) {
            statusView.setText(getString(R.string.resolving_channel, channel.name));
            new AsyncTask<Void, Void, String>() {
                @Override
                protected String doInBackground(Void... ignored) {
                    try {
                        return MiguLiveLoader.resolvePlayUrl(channel.miguPid, qualitySnapshot);
                    } catch (Exception ignoredError) {
                        return null;
                    }
                }

                @Override
                protected void onPostExecute(String resolvedUrl) {
                    if (isFinishing() || generation != playGeneration) {
                        return;
                    }
                    if (resolvedUrl == null || resolvedUrl.length() == 0) {
                        statusView.setText(R.string.play_failed);
                        if (quickBar.getVisibility() != View.VISIBLE) {
                            infoBar.setVisibility(View.VISIBLE);
                        }
                        resetAutoHideTimer();
                        return;
                    }
                    statusView.setText(getString(R.string.playing, channel.name));
                    Map<String, String> headers = new HashMap<String, String>();
                    headers.put("User-Agent", MiguLiveLoader.ANDROID_USER_AGENT);
                    startVideoPlayback(resolvedUrl, headers);
                }
            }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
        } else {
            statusView.setText(getString(R.string.playing, channel.name));
            startVideoPlayback(channel.url, channel.buildHeaders());
        }
    }

    private void startVideoPlayback(String playUrl, Map<String, String> headers) {
        videoView.playStream(playUrl, headers);
        if (channelPanel.getVisibility() != View.VISIBLE
                && quickBar.getVisibility() != View.VISIBLE) {
            videoView.requestFocus();
        }
    }

    private int findSavedChannelPosition() {
        SharedPreferences preferences = AppPreferences.get(this);
        String savedUrl = preferences.getString(AppPreferences.LAST_CHANNEL_URL_KEY, null);
        String savedName = preferences.getString(AppPreferences.LAST_CHANNEL_NAME_KEY, null);
        for (int position = 0; position < visibleChannels.size(); position++) {
            Channel channel = visibleChannels.get(position);
            if (savedUrl != null && savedUrl.equals(channel.url)) {
                return position;
            }
        }
        for (int position = 0; position < visibleChannels.size(); position++) {
            Channel channel = visibleChannels.get(position);
            if (savedName != null && savedName.equals(channel.name)) {
                return position;
            }
        }
        return -1;
    }

    private void changeChannel(int direction) {
        if (visibleChannels.isEmpty()) {
            return;
        }
        int current = visibleChannels.indexOf(playingChannel);
        int next = current < 0 ? 0
                : (current + direction + visibleChannels.size()) % visibleChannels.size();
        playChannel(next);
    }

    private void filterChannels(String query) {
        String normalizedQuery = query.trim().toLowerCase();
        visibleChannels.clear();
        for (Channel channel : allChannels) {
            if (normalizedQuery.length() == 0
                    || channel.name.toLowerCase().contains(normalizedQuery)) {
                visibleChannels.add(channel);
            }
        }
        adapter.notifyDataSetChanged();
        int playingPosition = visibleChannels.indexOf(playingChannel);
        adapter.setPlayingChannel(playingChannel);
        if (playingPosition >= 0) {
            channelList.setItemChecked(playingPosition, true);
            channelList.setSelection(playingPosition);
        } else {
            channelList.clearChoices();
            if (!visibleChannels.isEmpty()) {
                channelList.setSelection(0);
            }
        }
        channelList.setEmptyView(findViewById(R.id.empty_channels));
    }

    private void showChannelPanel(boolean show) {
        if (show) {
            quickBar.setVisibility(View.GONE);
            channelPanel.setVisibility(View.VISIBLE);
            updateInfoBarMargin(true);
            infoBar.setVisibility(View.VISIBLE);
            int playingPosition = visibleChannels.indexOf(playingChannel);
            int selection = playingPosition >= 0 ? playingPosition : 0;
            if (!visibleChannels.isEmpty()) {
                channelList.setSelection(selection);
            }
            channelList.requestFocus();
        } else {
            channelPanel.setVisibility(View.GONE);
            updateInfoBarMargin(false);
            hideSoftKeyboard();
            if (quickBar.getVisibility() != View.VISIBLE) {
                videoView.requestFocus();
            }
        }
        resetAutoHideTimer();
    }

    private void showQuickBar(boolean show) {
        if (show) {
            channelPanel.setVisibility(View.GONE);
            updateInfoBarMargin(false);
            hideSoftKeyboard();
            infoBar.setVisibility(View.GONE);
            updatePlayingStatusText();
            if (playingChannel == null) {
                quickBarTitleView.setText(R.string.app_name);
            }
            quickBar.setVisibility(View.VISIBLE);
            quickQualityButton.requestFocus();
        } else {
            quickBar.setVisibility(View.GONE);
            if (channelPanel.getVisibility() != View.VISIBLE) {
                videoView.requestFocus();
            }
        }
        resetAutoHideTimer();
    }

    private void hideAllOverlays() {
        channelPanel.setVisibility(View.GONE);
        quickBar.setVisibility(View.GONE);
        infoBar.setVisibility(View.GONE);
        updateInfoBarMargin(false);
        hideSoftKeyboard();
        videoView.requestFocus();
    }

    private boolean isAnyOverlayVisible() {
        return (channelPanel != null && channelPanel.getVisibility() == View.VISIBLE)
                || (quickBar != null && quickBar.getVisibility() == View.VISIBLE)
                || (infoBar != null && infoBar.getVisibility() == View.VISIBLE);
    }

    private void resetAutoHideTimer() {
        uiHandler.removeCallbacks(hideAllOverlaysRunnable);
        if (!dialogOpen && playingChannel != null && isAnyOverlayVisible()) {
            uiHandler.postDelayed(hideAllOverlaysRunnable, OVERLAY_AUTO_HIDE_MS);
        }
    }

    private void cancelAutoHideTimer() {
        uiHandler.removeCallbacks(hideAllOverlaysRunnable);
    }

    private void hideSoftKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null && searchView != null) {
            imm.hideSoftInputFromWindow(searchView.getWindowToken(), 0);
        }
    }

    private void updateInfoBarMargin(boolean panelVisible) {
        FrameLayout.LayoutParams layoutParams = (FrameLayout.LayoutParams) infoBar.getLayoutParams();
        layoutParams.leftMargin = panelVisible ? channelPanel.getLayoutParams().width : 0;
        infoBar.setLayoutParams(layoutParams);
    }

    @Override
    public void onUserInteraction() {
        super.onUserInteraction();
        resetAutoHideTimer();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int keyCode = event.getKeyCode();
        int action = event.getAction();

        if (action == KeyEvent.ACTION_DOWN) {
            resetAutoHideTimer();
        }

        if (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_GUIDE) {
            if (action == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) {
                    menuKeyTracking = true;
                    menuLongPressTriggered = false;
                    uiHandler.removeCallbacks(menuLongPressRunnable);
                    uiHandler.postDelayed(menuLongPressRunnable, MENU_LONG_PRESS_MS);
                }
                return true;
            }
            if (action == KeyEvent.ACTION_UP) {
                uiHandler.removeCallbacks(menuLongPressRunnable);
                if (menuKeyTracking) {
                    menuKeyTracking = false;
                    if (!menuLongPressTriggered) {
                        if (quickBar.getVisibility() == View.VISIBLE) {
                            showQuickBar(false);
                        } else {
                            showChannelPanel(channelPanel.getVisibility() != View.VISIBLE);
                        }
                    }
                }
                return true;
            }
            return true;
        }

        if (action != KeyEvent.ACTION_DOWN || event.getRepeatCount() > 0) {
            return super.dispatchKeyEvent(event);
        }

        if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE && playingChannel != null) {
            if (videoView.isPlayingStream()) {
                videoView.pauseStream();
            } else {
                videoView.resumeStream();
            }
            if (quickBar.getVisibility() != View.VISIBLE) {
                infoBar.setVisibility(View.VISIBLE);
            }
            resetAutoHideTimer();
            return true;
        }

        if (quickBar.getVisibility() == View.VISIBLE) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                showQuickBar(false);
                return true;
            }
            return super.dispatchKeyEvent(event);
        }

        if (channelPanel.getVisibility() == View.VISIBLE) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && playingChannel != null) {
                View focused = getCurrentFocus();
                if (focused != searchView && focused != displayModeButton) {
                    showChannelPanel(false);
                    return true;
                }
            }
            return super.dispatchKeyEvent(event);
        }

        if (keyCode == KeyEvent.KEYCODE_INFO) {
            if (infoBar.getVisibility() == View.VISIBLE) {
                infoBar.setVisibility(View.GONE);
                cancelAutoHideTimer();
            } else {
                infoBar.setVisibility(View.VISIBLE);
                resetAutoHideTimer();
            }
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_CHANNEL_UP) {
            changeChannel(-1);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN || keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN) {
            changeChannel(1);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                || keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == KeyEvent.KEYCODE_ENTER
                || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            showChannelPanel(true);
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onBackPressed() {
        if (quickBar.getVisibility() == View.VISIBLE) {
            showQuickBar(false);
        } else if (channelPanel.getVisibility() == View.VISIBLE && playingChannel != null) {
            showChannelPanel(false);
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (stoppedInBackground && playingChannel != null && !loading) {
            stoppedInBackground = false;
            replayCurrentChannel();
        }
        resetAutoHideTimer();
    }

    @Override
    protected void onPause() {
        super.onPause();
        cancelAutoHideTimer();
        uiHandler.removeCallbacks(menuLongPressRunnable);
        uiHandler.removeCallbacks(checkVideoRenderedRunnable);
        menuKeyTracking = false;
    }

    @Override
    protected void onStop() {
        super.onStop();
        cancelAutoHideTimer();
        uiHandler.removeCallbacks(menuLongPressRunnable);
        uiHandler.removeCallbacks(checkVideoRenderedRunnable);
        ++playGeneration;
        videoView.stopStream();
        if (playingChannel != null) {
            stoppedInBackground = true;
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        videoView.releasePlayer();
    }
}
