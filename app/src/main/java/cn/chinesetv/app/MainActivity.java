package cn.chinesetv.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.os.AsyncTask;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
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
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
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
    private static final long OVERLAY_AUTO_HIDE_MS = 5000L;
    private static final long MENU_LONG_PRESS_MS = 550L;
    private static final long FAST_SCROLL_DELAY_MS = 350L;
    private static final long FAST_SCROLL_INTERVAL_MS = 85L;
    private static final long VIDEO_CHECK_DELAY_MS = 2500L;

    private final List<Channel> allChannels = new ArrayList<Channel>();
    private final List<Channel> syncedGuangdongChannels = new ArrayList<Channel>();
    private final List<Channel> visibleChannels = new ArrayList<Channel>();
    private final List<Channel> activeRouteQueue = new ArrayList<Channel>();
    private final TextView[] categoryTabViews = new TextView[ChannelCategory.COUNT];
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

    private final Runnable fastScrollStartRunnable = new Runnable() {
        @Override
        public void run() {
            if (isFinishing()
                    || channelPanel.getVisibility() != View.VISIBLE
                    || !channelList.hasFocus()
                    || fastScrollDirection == 0
                    || visibleChannels.isEmpty()) {
                stopFastScroll();
                return;
            }
            fastScrollActive = true;
            fastScrollTicks = 0;
            fastScrollTickRunnable.run();
        }
    };

    private final Runnable fastScrollTickRunnable = new Runnable() {
        @Override
        public void run() {
            if (isFinishing()
                    || !fastScrollActive
                    || channelPanel.getVisibility() != View.VISIBLE
                    || fastScrollDirection == 0
                    || visibleChannels.isEmpty()) {
                stopFastScroll();
                return;
            }
            int current = channelList.getSelectedItemPosition();
            if (current == AdapterView.INVALID_POSITION) {
                current = channelList.getFirstVisiblePosition();
            }
            int step = fastScrollTicks < 4 ? 3 : 6;
            fastScrollTicks++;
            int lastIndex = visibleChannels.size() - 1;
            int next = current + fastScrollDirection * step;
            if (next < 0) {
                next = 0;
            } else if (next > lastIndex) {
                next = lastIndex;
            }
            if (next == 0) {
                channelList.setSelectionFromTop(0, 0);
            } else {
                channelList.setSelectionFromTop(next, channelList.getHeight() / 3);
            }
            channelList.requestFocus();
            resetAutoHideTimer();
            if ((fastScrollDirection < 0 && next <= 0)
                    || (fastScrollDirection > 0 && next >= lastIndex)) {
                return;
            }
            uiHandler.postDelayed(this, FAST_SCROLL_INTERVAL_MS);
        }
    };

    private final Runnable checkVideoRenderedRunnable = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || playingChannel == null) {
                return;
            }
            if (currentVideoWidth <= 0 || currentVideoHeight <= 0) {
                if (activeStreamTarget != null
                        && activeStreamTarget.isMiguDirect()
                        && !h264FallbackAttempted
                        && activeQualitySnapshot == AppPreferences.QUALITY_UHD) {
                    h264FallbackAttempted = true;
                    MiguLiveLoader.invalidateCache(activeStreamTarget.miguPid);
                    playResolvedChannel(playingChannel, AppPreferences.QUALITY_HD);
                    return;
                }
                if (tryNextBackupRoute()) {
                    return;
                }
            }
        }
    };

    private AspectRatioVideoView videoView;
    private View channelPanel;
    private View infoBar;
    private View quickBar;
    private TextView panelTitleView;
    private TextView emptyChannelsView;
    private HorizontalScrollView categoryScroll;
    private LinearLayout categoryTabsContainer;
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
    private PlaylistSource activeLoadedSource;
    private int selectedCategory = ChannelCategory.ALL;
    private int selectedDisplayMode = AspectRatioVideoView.MODE_FIT;
    private int selectedQuality = AppPreferences.QUALITY_AUTO;
    private int activeQualitySnapshot = AppPreferences.QUALITY_AUTO;
    private Channel playingChannel;
    private Channel activeStreamTarget;
    private int currentVideoWidth;
    private int currentVideoHeight;
    private boolean loading;
    private boolean guangdongSyncReady;
    private boolean guangdongSyncing;
    private boolean dialogOpen;
    private boolean menuLongPressTriggered;
    private boolean menuKeyTracking;
    private boolean h264FallbackAttempted;
    private boolean stoppedInBackground;
    private int loadGeneration;
    private int guangdongSyncGeneration;
    private int playGeneration;
    private int activeBackupIndex;
    private int fastScrollDirection;
    private int fastScrollTicks;
    private boolean fastScrollActive;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_main);
        AppUpdater.cleanupStaleApkFiles(this);

        videoView = (AspectRatioVideoView) findViewById(R.id.video);
        channelPanel = findViewById(R.id.channel_panel);
        infoBar = findViewById(R.id.info_bar);
        quickBar = findViewById(R.id.quick_bar);
        panelTitleView = (TextView) findViewById(R.id.panel_title);
        emptyChannelsView = (TextView) findViewById(R.id.empty_channels);
        categoryScroll = (HorizontalScrollView) findViewById(R.id.category_scroll);
        categoryTabsContainer = (LinearLayout) findViewById(R.id.category_tabs);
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
                        && (currentVideoWidth <= 0 || currentVideoHeight <= 0)) {
                    uiHandler.removeCallbacks(checkVideoRenderedRunnable);
                    uiHandler.postDelayed(checkVideoRenderedRunnable, VIDEO_CHECK_DELAY_MS);
                }
            }

            @Override
            public void onError() {
                uiHandler.removeCallbacks(checkVideoRenderedRunnable);
                if (activeStreamTarget != null && activeStreamTarget.isMiguDirect()) {
                    MiguLiveLoader.invalidateCache(activeStreamTarget.miguPid);
                    if (!h264FallbackAttempted
                            && activeQualitySnapshot == AppPreferences.QUALITY_UHD) {
                        h264FallbackAttempted = true;
                        playResolvedChannel(playingChannel, AppPreferences.QUALITY_HD);
                        return;
                    }
                } else if (playingChannel != null) {
                    DefaultSourceOptimizer.invalidateChannelCache(playingChannel);
                }
                if (tryNextBackupRoute()) {
                    return;
                }
                statusView.setText(R.string.play_failed);
                if (quickBar.getVisibility() != View.VISIBLE) {
                    infoBar.setVisibility(View.VISIBLE);
                }
                resetAutoHideTimer();
            }
        });

        selectedSource = AppPreferences.getSelectedSource(this);
        selectedCategory = AppPreferences.getLastCategory(this);
        setDisplayMode(AppPreferences.getDisplayMode(this));
        setVideoQuality(AppPreferences.getVideoQuality(this));

        setupCategoryBar();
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
                loadChannels(true, false, true);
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

        loadChannels(false, false, false);
        checkForUpdateSilently();
    }

    private void setupCategoryBar() {
        View prevButton = findViewById(R.id.category_prev);
        View nextButton = findViewById(R.id.category_next);
        prevButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                switchCategory(-1);
            }
        });
        nextButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                switchCategory(1);
            }
        });

        categoryTabsContainer.removeAllViews();
        float textSizePx = getResources().getDimension(R.dimen.category_tab_text_size);
        int horizontalPadding = getResources().getDimensionPixelSize(
                R.dimen.category_tab_horizontal_padding);
        int tabSpacing = getResources().getDimensionPixelSize(R.dimen.channel_spacing);

        for (int i = 0; i < ChannelCategory.COUNT; i++) {
            final int categoryIndex = i;
            TextView tab = new TextView(this);
            tab.setText(ChannelCategory.LABELS[i]);
            tab.setTextSize(TypedValue.COMPLEX_UNIT_PX, textSizePx);
            tab.setGravity(Gravity.CENTER);
            tab.setSingleLine(true);
            tab.setClickable(true);
            tab.setFocusable(false);
            tab.setBackgroundResource(R.drawable.category_tab_background);
            tab.setPadding(horizontalPadding, 0, horizontalPadding, 0);

            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT);
            if (i < ChannelCategory.COUNT - 1) {
                params.rightMargin = tabSpacing;
            }
            tab.setLayoutParams(params);
            tab.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    selectCategory(categoryIndex);
                }
            });
            categoryTabViews[i] = tab;
            categoryTabsContainer.addView(tab);
        }
        updateCategoryTabStyles();
    }

    private void switchCategory(int delta) {
        int next = (selectedCategory + delta + ChannelCategory.COUNT) % ChannelCategory.COUNT;
        selectCategory(next);
    }

    private void selectCategory(int category) {
        stopFastScroll();
        if (category < 0 || category >= ChannelCategory.COUNT) {
            category = ChannelCategory.ALL;
        }
        selectedCategory = category;
        updateCategoryTabStyles();
        filterChannels(searchView.getText().toString());
        if (selectedCategory == ChannelCategory.GUANGDONG) {
            if (!guangdongSyncReady && !guangdongSyncing && !loading) {
                syncGuangdongChannels(activeLoadedSource, false);
            }
            if (guangdongSyncing) {
                statusView.setText(R.string.syncing_guangdong_channels);
            }
        }
        if (channelPanel.getVisibility() == View.VISIBLE) {
            focusChannelListOrEmpty();
        }
        resetAutoHideTimer();
    }

    private void updateCategoryTabStyles() {
        int activeTextColor = getResources().getColor(R.color.accent_dark);
        int inactiveTextColor = getResources().getColor(R.color.text_secondary);
        for (int i = 0; i < ChannelCategory.COUNT; i++) {
            TextView tab = categoryTabViews[i];
            if (tab == null) {
                continue;
            }
            boolean selected = (i == selectedCategory);
            tab.setSelected(selected);
            tab.setTextColor(selected ? activeTextColor : inactiveTextColor);
            tab.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
        scrollActiveCategoryTabIntoView();
    }

    private void scrollActiveCategoryTabIntoView() {
        final TextView activeTab = (selectedCategory >= 0 && selectedCategory < ChannelCategory.COUNT)
                ? categoryTabViews[selectedCategory]
                : null;
        if (activeTab == null || categoryScroll == null) {
            return;
        }
        categoryScroll.post(new Runnable() {
            @Override
            public void run() {
                int scrollWidth = categoryScroll.getWidth();
                if (scrollWidth <= 0) {
                    return;
                }
                int targetX = activeTab.getLeft() - (scrollWidth - activeTab.getWidth()) / 2;
                if (targetX < 0) {
                    targetX = 0;
                }
                categoryScroll.smoothScrollTo(targetX, 0);
            }
        });
    }

    private void focusChannelListOrEmpty() {
        if (!visibleChannels.isEmpty()) {
            channelList.requestFocus();
        } else {
            emptyChannelsView.requestFocus();
        }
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
            boolean resetCategory = (selectedCategory != ChannelCategory.GUANGDONG);
            loadChannels(true, resetCategory, false);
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
                            DefaultSourceOptimizer.clearCache();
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
        scrollActiveCategoryTabIntoView();
    }

    private void loadChannels(boolean force, final boolean resetCategory,
                              final boolean forceRefreshGuangdong) {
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
                activeLoadedSource = result.activeSource;
                allChannels.clear();
                allChannels.addAll(result.channels);
                guangdongSyncReady = false;
                syncedGuangdongChannels.clear();
                if (resetCategory) {
                    selectedCategory = ChannelCategory.ALL;
                    updateCategoryTabStyles();
                }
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

                syncGuangdongChannels(result.activeSource, forceRefreshGuangdong);
                if (requestedSource.isAuto()) {
                    warmDefaultRoutePool(forceRefreshGuangdong);
                }

                Channel savedChannel = AppPreferences.getLastPlayedChannel(MainActivity.this);
                Channel matched = findChannelMatch(allChannels, savedChannel);
                if (matched != null) {
                    int visiblePos = indexOfChannel(visibleChannels, matched);
                    if (visiblePos >= 0) {
                        playChannel(visiblePos);
                    } else {
                        adapter.setPlayingChannel(matched);
                        playResolvedChannel(matched);
                    }
                } else if (!resetCategory && savedChannel != null) {
                    adapter.setPlayingChannel(savedChannel);
                    playResolvedChannel(savedChannel);
                } else if (!visibleChannels.isEmpty()) {
                    channelList.setSelection(0);
                    channelList.requestFocus();
                }
                resetAutoHideTimer();
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private void syncGuangdongChannels(final PlaylistSource loadedSource, final boolean forceRefresh) {
        if (forceRefresh) {
            GuangdongChannelSyncer.clearCache();
            guangdongSyncReady = false;
        }
        final int generation = ++guangdongSyncGeneration;
        final List<Channel> currentSnapshot = new ArrayList<Channel>(allChannels);
        guangdongSyncing = true;

        new AsyncTask<Void, Void, List<Channel>>() {
            @Override
            protected List<Channel> doInBackground(Void... ignored) {
                try {
                    return GuangdongChannelSyncer.syncCurrentAndExclusive(
                            currentSnapshot, forceRefresh);
                } catch (Exception ignoredError) {
                    return null;
                }
            }

            @Override
            protected void onPostExecute(List<Channel> synced) {
                if (isFinishing() || generation != guangdongSyncGeneration) {
                    return;
                }
                guangdongSyncing = false;
                if (synced != null && !synced.isEmpty()) {
                    syncedGuangdongChannels.clear();
                    syncedGuangdongChannels.addAll(synced);
                    guangdongSyncReady = true;
                    if (selectedCategory == ChannelCategory.GUANGDONG) {
                        filterChannels(searchView.getText().toString());
                        if (playingChannel != null) {
                            updatePlayingStatusText();
                        }
                        if (channelPanel.getVisibility() == View.VISIBLE) {
                            focusChannelListOrEmpty();
                        }
                    }
                } else if (selectedCategory == ChannelCategory.GUANGDONG && playingChannel != null) {
                    updatePlayingStatusText();
                }
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private void warmDefaultRoutePool(final boolean forceRefresh) {
        if (forceRefresh) {
            DefaultSourceOptimizer.clearCache();
        }
        new AsyncTask<Void, Void, Void>() {
            @Override
            protected Void doInBackground(Void... ignored) {
                DefaultSourceOptimizer.warmExtraRoutePool(forceRefresh);
                return null;
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private void replayCurrentChannel() {
        if (playingChannel == null) {
            return;
        }
        int position = indexOfChannel(visibleChannels, playingChannel);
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
        activeBackupIndex = 0;
        activeRouteQueue.clear();
        activeStreamTarget = null;
        playResolvedChannel(channel, selectedQuality);
    }

    private boolean tryNextBackupRoute() {
        if (playingChannel == null || activeBackupIndex >= activeRouteQueue.size()) {
            return false;
        }
        Channel nextTarget = activeRouteQueue.get(activeBackupIndex++);
        if (nextTarget == null) {
            return false;
        }
        activeStreamTarget = nextTarget;
        statusView.setText(getString(R.string.switching_backup_route, playingChannel.name));
        if (quickBar.getVisibility() != View.VISIBLE) {
            infoBar.setVisibility(View.VISIBLE);
        }
        currentVideoWidth = 0;
        currentVideoHeight = 0;
        videoView.stopStream();
        resetAutoHideTimer();
        playStreamTarget(playingChannel, nextTarget, activeQualitySnapshot, ++playGeneration);
        return true;
    }

    private void playResolvedChannel(final Channel channel, final int qualitySnapshot) {
        playingChannel = channel;
        activeQualitySnapshot = qualitySnapshot;
        currentVideoWidth = 0;
        currentVideoHeight = 0;
        stoppedInBackground = false;
        activeRouteQueue.clear();
        activeBackupIndex = 0;
        activeStreamTarget = null;
        final int generation = ++playGeneration;

        uiHandler.removeCallbacks(checkVideoRenderedRunnable);
        saveLastPlayedChannel(false);
        if (quickBar.getVisibility() != View.VISIBLE) {
            infoBar.setVisibility(View.VISIBLE);
        }
        quickBarTitleView.setText(getString(R.string.playing, channel.name));
        videoView.stopStream();
        resetAutoHideTimer();

        if (selectedSource.isAuto() && qualitySnapshot != AppPreferences.QUALITY_SD) {
            statusView.setText(getString(R.string.selecting_best_route, channel.name));
            new AsyncTask<Void, Void, List<Channel>>() {
                @Override
                protected List<Channel> doInBackground(Void... ignored) {
                    return DefaultSourceOptimizer.resolveBestRoutes(channel, qualitySnapshot);
                }

                @Override
                protected void onPostExecute(List<Channel> routes) {
                    if (isFinishing() || generation != playGeneration) {
                        return;
                    }
                    activeRouteQueue.clear();
                    if (routes != null && !routes.isEmpty()) {
                        activeRouteQueue.addAll(routes);
                    } else {
                        fillDirectRouteQueue(channel);
                    }
                    if (activeRouteQueue.isEmpty()) {
                        statusView.setText(R.string.play_failed);
                        resetAutoHideTimer();
                        return;
                    }
                    activeBackupIndex = 1;
                    activeStreamTarget = activeRouteQueue.get(0);
                    playStreamTarget(channel, activeStreamTarget, qualitySnapshot, generation);
                }
            }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
        } else {
            fillDirectRouteQueue(channel);
            activeBackupIndex = 1;
            activeStreamTarget = activeRouteQueue.get(0);
            playStreamTarget(channel, activeStreamTarget, qualitySnapshot, generation);
        }
    }

    private void fillDirectRouteQueue(Channel channel) {
        activeRouteQueue.clear();
        if (channel == null) {
            return;
        }
        activeRouteQueue.add(channel);
        if (channel.backups != null) {
            for (Channel backup : channel.backups) {
                if (backup != null) {
                    activeRouteQueue.add(backup);
                }
            }
        }
    }

    private void playStreamTarget(final Channel displayChannel, final Channel streamTarget,
                                  final int qualitySnapshot, final int generation) {
        if (streamTarget.isMiguDirect()) {
            statusView.setText(getString(R.string.resolving_channel, displayChannel.name));
            new AsyncTask<Void, Void, String>() {
                @Override
                protected String doInBackground(Void... ignored) {
                    try {
                        return MiguLiveLoader.resolvePlayUrl(streamTarget.miguPid, qualitySnapshot);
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
                        if (tryNextBackupRoute()) {
                            return;
                        }
                        statusView.setText(R.string.play_failed);
                        if (quickBar.getVisibility() != View.VISIBLE) {
                            infoBar.setVisibility(View.VISIBLE);
                        }
                        resetAutoHideTimer();
                        return;
                    }
                    statusView.setText(getString(R.string.playing, displayChannel.name));
                    Map<String, String> headers = new HashMap<String, String>();
                    headers.put("User-Agent", MiguLiveLoader.ANDROID_USER_AGENT);
                    startVideoPlayback(resolvedUrl, headers);
                }
            }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
        } else {
            statusView.setText(getString(R.string.playing, displayChannel.name));
            startVideoPlayback(streamTarget.url, streamTarget.buildHeaders());
        }
    }

    private void startVideoPlayback(String playUrl, Map<String, String> headers) {
        videoView.playStream(playUrl, headers);
        if (channelPanel.getVisibility() != View.VISIBLE
                && quickBar.getVisibility() != View.VISIBLE) {
            videoView.requestFocus();
        }
    }

    private void saveLastPlayedChannel(boolean syncCommit) {
        if (playingChannel != null) {
            AppPreferences.saveLastPlayedChannel(this, playingChannel, selectedCategory, syncCommit);
        }
    }

    private static Channel findChannelMatch(List<Channel> channels, Channel target) {
        if (channels == null || target == null) {
            return null;
        }
        for (Channel channel : channels) {
            if (channel.sameStream(target)) {
                return channel;
            }
        }
        if (target.name != null && target.name.length() > 0) {
            for (Channel channel : channels) {
                if (target.name.equals(channel.name)) {
                    return channel;
                }
            }
        }
        return null;
    }

    private static int indexOfChannel(List<Channel> channels, Channel target) {
        if (channels == null || target == null) {
            return -1;
        }
        for (int i = 0; i < channels.size(); i++) {
            if (channels.get(i).sameStream(target)) {
                return i;
            }
        }
        return -1;
    }

    private void changeChannel(int direction) {
        if (!visibleChannels.isEmpty()) {
            int current = indexOfChannel(visibleChannels, playingChannel);
            int next = current < 0 ? 0
                    : (current + direction + visibleChannels.size()) % visibleChannels.size();
            playChannel(next);
            return;
        }
        if (allChannels.isEmpty()) {
            return;
        }
        int current = indexOfChannel(allChannels, playingChannel);
        int next = current < 0 ? 0
                : (current + direction + allChannels.size()) % allChannels.size();
        Channel target = allChannels.get(next);
        adapter.setPlayingChannel(target);
        playResolvedChannel(target);
    }

    private void filterChannels(String query) {
        String normalizedQuery = query.trim().toLowerCase();
        visibleChannels.clear();

        if (selectedCategory == ChannelCategory.GUANGDONG) {
            List<Channel> mergedGuangdong = (guangdongSyncReady && !syncedGuangdongChannels.isEmpty())
                    ? syncedGuangdongChannels
                    : GuangdongChannelSyncer.buildImmediateGuangdongList(allChannels);

            for (Channel channel : mergedGuangdong) {
                if (normalizedQuery.length() == 0
                        || channel.name.toLowerCase().contains(normalizedQuery)) {
                    visibleChannels.add(channel);
                }
            }
        } else {
            for (Channel channel : allChannels) {
                if (!ChannelCategory.matches(channel, selectedCategory)) {
                    continue;
                }
                if (normalizedQuery.length() == 0
                        || channel.name.toLowerCase().contains(normalizedQuery)) {
                    visibleChannels.add(channel);
                }
            }
        }

        panelTitleView.setText(getString(
                R.string.panel_title_with_category,
                ChannelCategory.LABELS[selectedCategory],
                visibleChannels.size()));

        adapter.notifyDataSetChanged();
        int playingPosition = indexOfChannel(visibleChannels, playingChannel);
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

        if (visibleChannels.isEmpty()) {
            if (normalizedQuery.length() > 0) {
                emptyChannelsView.setText(R.string.no_search_results);
            } else if (allChannels.isEmpty()) {
                emptyChannelsView.setText(R.string.empty_channels);
            } else {
                emptyChannelsView.setText(R.string.empty_category_channels);
            }
            emptyChannelsView.setVisibility(View.VISIBLE);
            channelList.setVisibility(View.GONE);
        } else {
            emptyChannelsView.setVisibility(View.GONE);
            channelList.setVisibility(View.VISIBLE);
        }
    }

    private void showChannelPanel(boolean show) {
        stopFastScroll();
        if (show) {
            quickBar.setVisibility(View.GONE);
            channelPanel.setVisibility(View.VISIBLE);
            updateInfoBarMargin(true);
            infoBar.setVisibility(View.VISIBLE);
            scrollActiveCategoryTabIntoView();
            int playingPosition = indexOfChannel(visibleChannels, playingChannel);
            int selection = playingPosition >= 0 ? playingPosition : 0;
            if (!visibleChannels.isEmpty()) {
                channelList.setSelection(selection);
            }
            focusChannelListOrEmpty();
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
        stopFastScroll();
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
        stopFastScroll();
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

    private void stopFastScroll() {
        fastScrollActive = false;
        fastScrollDirection = 0;
        fastScrollTicks = 0;
        uiHandler.removeCallbacks(fastScrollStartRunnable);
        uiHandler.removeCallbacks(fastScrollTickRunnable);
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

        if (channelPanel.getVisibility() == View.VISIBLE) {
            boolean isUpKey = (keyCode == KeyEvent.KEYCODE_DPAD_UP
                    || keyCode == KeyEvent.KEYCODE_CHANNEL_UP);
            boolean isDownKey = (keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                    || keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN);
            if (isUpKey || isDownKey) {
                if (action == KeyEvent.ACTION_UP) {
                    boolean wasFastScrolling = fastScrollActive;
                    stopFastScroll();
                    return wasFastScrolling || super.dispatchKeyEvent(event);
                }
                if (action == KeyEvent.ACTION_DOWN) {
                    boolean listFocused = channelList.hasFocus();
                    int direction = isUpKey ? -1 : 1;
                    if (event.getRepeatCount() == 0) {
                        stopFastScroll();
                        if (listFocused && !visibleChannels.isEmpty()) {
                            fastScrollDirection = direction;
                            uiHandler.postDelayed(fastScrollStartRunnable, FAST_SCROLL_DELAY_MS);
                        }
                        return super.dispatchKeyEvent(event);
                    }
                    if (listFocused && !visibleChannels.isEmpty()) {
                        if (fastScrollDirection != direction) {
                            stopFastScroll();
                            fastScrollDirection = direction;
                            uiHandler.postDelayed(fastScrollStartRunnable, FAST_SCROLL_DELAY_MS);
                        } else if (!fastScrollActive && event.getRepeatCount() >= 2) {
                            uiHandler.removeCallbacks(fastScrollStartRunnable);
                            fastScrollStartRunnable.run();
                        }
                        return true;
                    }
                }
            }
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
            stopFastScroll();
            View focused = getCurrentFocus();
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (focused != searchView
                        && focused != displayModeButton
                        && focused != retryButton) {
                    switchCategory(keyCode == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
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
            saveLastPlayedChannel(true);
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
        saveLastPlayedChannel(false);
        stopFastScroll();
        cancelAutoHideTimer();
        uiHandler.removeCallbacks(menuLongPressRunnable);
        uiHandler.removeCallbacks(checkVideoRenderedRunnable);
        menuKeyTracking = false;
    }

    @Override
    protected void onStop() {
        super.onStop();
        saveLastPlayedChannel(true);
        stopFastScroll();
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
        saveLastPlayedChannel(true);
        super.onDestroy();
        videoView.releasePlayer();
    }
}
