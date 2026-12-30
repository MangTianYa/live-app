package cn.chinesetv.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.Build;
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
import java.util.List;
import java.util.Map;

public final class MainActivity extends Activity {
    private static final int SWIPE_DISTANCE_DP = 64;
    private static final int SWIPE_VELOCITY_DP = 200;
    private static final long INFO_BAR_AUTO_HIDE_MS = 4000L;
    private static final String PLAYER_PREFERENCES = "player_preferences";
    private static final String DISPLAY_MODE_KEY = "display_mode";
    private static final String PLAYLIST_SOURCE_KEY = "playlist_source";
    private static final String LAST_CHANNEL_URL_KEY = "last_channel_url";
    private static final String LAST_CHANNEL_NAME_KEY = "last_channel_name";

    private final List<Channel> allChannels = new ArrayList<Channel>();
    private final List<Channel> visibleChannels = new ArrayList<Channel>();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable hideInfoBarRunnable = new Runnable() {
        @Override
        public void run() {
            if (channelPanel != null && channelPanel.getVisibility() != View.VISIBLE
                    && infoBar != null) {
                infoBar.setVisibility(View.GONE);
            }
        }
    };

    private AspectRatioVideoView videoView;
    private View channelPanel;
    private View infoBar;
    private ListView channelList;
    private EditText searchView;
    private TextView statusView;
    private Button sourceButton;
    private Button retryButton;
    private Button displayModeButton;
    private ChannelAdapter adapter;
    private PlaylistSource selectedSource = PlaylistSource.AUTO;
    private Channel playingChannel;
    private boolean loading;
    private int loadGeneration;
    private int playGeneration;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_main);

        videoView = (AspectRatioVideoView) findViewById(R.id.video);
        channelPanel = findViewById(R.id.channel_panel);
        infoBar = findViewById(R.id.info_bar);
        channelList = (ListView) findViewById(R.id.channel_list);
        searchView = (EditText) findViewById(R.id.channel_search);
        statusView = (TextView) findViewById(R.id.status);
        sourceButton = (Button) findViewById(R.id.source_button);
        retryButton = (Button) findViewById(R.id.retry_button);
        displayModeButton = (Button) findViewById(R.id.display_mode_button);

        SharedPreferences preferences = getSharedPreferences(PLAYER_PREFERENCES, MODE_PRIVATE);
        int savedDisplayMode = preferences.getInt(DISPLAY_MODE_KEY, AspectRatioVideoView.MODE_FIT);
        setDisplayMode(savedDisplayMode);
        String savedSourceId = preferences.getString(PLAYLIST_SOURCE_KEY, PlaylistSource.ID_AUTO);
        setSelectedSource(PlaylistSource.findById(savedSourceId));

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
            }

            @Override
            public void afterTextChanged(Editable text) {
            }
        });
        sourceButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                showSourceDialog();
            }
        });
        retryButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                loadChannels(false);
            }
        });
        displayModeButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                showDisplayModeDialog();
            }
        });

        videoView.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            @Override
            public void onPrepared(MediaPlayer mediaPlayer) {
                videoView.setVideoDimensions(mediaPlayer.getVideoWidth(), mediaPlayer.getVideoHeight());
                mediaPlayer.start();
                if (playingChannel != null) {
                    statusView.setText(getString(R.string.playing, playingChannel.name));
                }
                scheduleInfoBarAutoHide();
            }
        });
        videoView.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override
            public boolean onError(MediaPlayer mediaPlayer, int what, int extra) {
                if (playingChannel != null && playingChannel.isMiguDirect()) {
                    MiguLiveLoader.invalidateCache(playingChannel.miguPid);
                }
                statusView.setText(R.string.play_failed);
                showInfoBar(false);
                return true;
            }
        });

        loadChannels(false);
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
                        boolean changed = chosen != selectedSource;
                        setSelectedSource(chosen);
                        getSharedPreferences(PLAYER_PREFERENCES, MODE_PRIVATE).edit()
                                .putString(PLAYLIST_SOURCE_KEY, chosen.id)
                                .apply();
                        dialog.dismiss();
                        if (changed) {
                            loadChannels(true);
                        }
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void setSelectedSource(PlaylistSource source) {
        selectedSource = source != null ? source : PlaylistSource.AUTO;
        sourceButton.setText(getString(R.string.source_button, selectedSource.shortLabel));
    }

    private void showDisplayModeDialog() {
        final String[] labels = getResources().getStringArray(R.array.display_modes);
        final int selectedMode = getSharedPreferences(PLAYER_PREFERENCES, MODE_PRIVATE)
                .getInt(DISPLAY_MODE_KEY, AspectRatioVideoView.MODE_FIT);
        new AlertDialog.Builder(this)
                .setTitle(R.string.display_mode_title)
                .setSingleChoiceItems(labels, selectedMode, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        setDisplayMode(which);
                        getSharedPreferences(PLAYER_PREFERENCES, MODE_PRIVATE).edit()
                                .putInt(DISPLAY_MODE_KEY, which)
                                .apply();
                        dialog.dismiss();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void setDisplayMode(int mode) {
        if (mode < AspectRatioVideoView.MODE_FIT || mode > AspectRatioVideoView.MODE_4_3) {
            mode = AspectRatioVideoView.MODE_FIT;
        }
        videoView.setDisplayMode(mode);
        String[] labels = getResources().getStringArray(R.array.display_modes);
        displayModeButton.setText(getString(R.string.display_mode_button, labels[mode]));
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
                        return videoView.performClick();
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
        showInfoBar(false);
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
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private void playChannel(int position) {
        if (position < 0 || position >= visibleChannels.size()) {
            return;
        }
        final Channel channel = visibleChannels.get(position);
        playingChannel = channel;
        final int generation = ++playGeneration;

        getSharedPreferences(PLAYER_PREFERENCES, MODE_PRIVATE).edit()
                .putString(LAST_CHANNEL_URL_KEY, channel.url)
                .putString(LAST_CHANNEL_NAME_KEY, channel.name)
                .apply();
        adapter.setPlayingChannel(channel);
        channelList.setItemChecked(position, true);
        channelList.setSelection(position);
        showInfoBar(false);
        videoView.stopPlayback();

        if (channel.isMiguDirect()) {
            statusView.setText(getString(R.string.resolving_channel, channel.name));
            new AsyncTask<Void, Void, String>() {
                @Override
                protected String doInBackground(Void... ignored) {
                    try {
                        return MiguLiveLoader.resolvePlayUrl(channel.miguPid);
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
                        showInfoBar(false);
                        return;
                    }
                    statusView.setText(getString(R.string.playing, channel.name));
                    startVideoPlayback(resolvedUrl, channel.buildHeaders());
                }
            }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
        } else {
            statusView.setText(getString(R.string.playing, channel.name));
            startVideoPlayback(channel.url, channel.buildHeaders());
        }
    }

    private void startVideoPlayback(String playUrl, Map<String, String> headers) {
        Uri uri = Uri.parse(playUrl);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && headers != null) {
            videoView.setVideoURI(uri, headers);
        } else {
            videoView.setVideoURI(uri);
        }
        if (channelPanel.getVisibility() != View.VISIBLE) {
            videoView.requestFocus();
        }
        videoView.start();
    }

    private int findSavedChannelPosition() {
        SharedPreferences preferences = getSharedPreferences(PLAYER_PREFERENCES, MODE_PRIVATE);
        String savedUrl = preferences.getString(LAST_CHANNEL_URL_KEY, null);
        String savedName = preferences.getString(LAST_CHANNEL_NAME_KEY, null);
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
        channelPanel.setVisibility(show ? View.VISIBLE : View.GONE);
        updateInfoBarMargin(show);
        if (show) {
            showInfoBar(false);
            int playingPosition = visibleChannels.indexOf(playingChannel);
            int selection = playingPosition >= 0 ? playingPosition : 0;
            if (!visibleChannels.isEmpty()) {
                channelList.setSelection(selection);
            }
            channelList.requestFocus();
        } else {
            hideSoftKeyboard();
            videoView.requestFocus();
            scheduleInfoBarAutoHide();
        }
    }

    private void showInfoBar(boolean autoHide) {
        uiHandler.removeCallbacks(hideInfoBarRunnable);
        infoBar.setVisibility(View.VISIBLE);
        if (autoHide) {
            scheduleInfoBarAutoHide();
        }
    }

    private void scheduleInfoBarAutoHide() {
        uiHandler.removeCallbacks(hideInfoBarRunnable);
        if (channelPanel.getVisibility() != View.VISIBLE) {
            uiHandler.postDelayed(hideInfoBarRunnable, INFO_BAR_AUTO_HIDE_MS);
        }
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
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN || event.getRepeatCount() > 0) {
            return super.dispatchKeyEvent(event);
        }
        int keyCode = event.getKeyCode();
        if (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_GUIDE) {
            showChannelPanel(channelPanel.getVisibility() != View.VISIBLE);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE && playingChannel != null) {
            if (videoView.isPlaying()) {
                videoView.pause();
            } else {
                videoView.start();
            }
            showInfoBar(true);
            return true;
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
                uiHandler.removeCallbacks(hideInfoBarRunnable);
                infoBar.setVisibility(View.GONE);
            } else {
                showInfoBar(true);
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
        if (channelPanel.getVisibility() == View.VISIBLE && playingChannel != null) {
            showChannelPanel(false);
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        uiHandler.removeCallbacks(hideInfoBarRunnable);
        ++playGeneration;
        videoView.stopPlayback();
    }
}
