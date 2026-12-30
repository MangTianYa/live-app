package cn.chinesetv.app;

import android.content.Context;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.util.AttributeSet;
import android.view.View;
import android.widget.VideoView;

import java.util.Map;

public final class AspectRatioVideoView extends VideoView {
    static final int MODE_FIT = 0;
    static final int MODE_FILL = 1;
    static final int MODE_STRETCH = 2;
    static final int MODE_16_9 = 3;
    static final int MODE_4_3 = 4;

    private int displayMode = MODE_FIT;
    private int videoWidth;
    private int videoHeight;

    public AspectRatioVideoView(Context context) {
        super(context);
    }

    public AspectRatioVideoView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public AspectRatioVideoView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    void initializePlayer(final PlayerCallbacks callbacks) {
        setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            @Override
            public void onPrepared(MediaPlayer mediaPlayer) {
                try {
                    mediaPlayer.setAudioStreamType(AudioManager.STREAM_MUSIC);
                    mediaPlayer.setVolume(1.0f, 1.0f);
                } catch (Exception ignored) {
                }
                selectBestAudioTrack(mediaPlayer);
                int w = mediaPlayer.getVideoWidth();
                int h = mediaPlayer.getVideoHeight();
                if (w > 0 && h > 0) {
                    setVideoDimensions(w, h);
                    if (callbacks != null) {
                        callbacks.onVideoSizeChanged(w, h);
                    }
                }
                mediaPlayer.start();
                if (callbacks != null) {
                    callbacks.onReady();
                }
            }
        });
        setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override
            public boolean onError(MediaPlayer mediaPlayer, int what, int extra) {
                if (callbacks != null) {
                    callbacks.onError();
                }
                return true;
            }
        });
    }

    private static void selectBestAudioTrack(MediaPlayer mediaPlayer) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.JELLY_BEAN) {
            return;
        }
        try {
            MediaPlayer.TrackInfo[] tracks = mediaPlayer.getTrackInfo();
            if (tracks == null) {
                return;
            }
            for (int i = 0; i < tracks.length; i++) {
                if (tracks[i] != null
                        && tracks[i].getTrackType() == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) {
                    mediaPlayer.selectTrack(i);
                    return;
                }
            }
        } catch (Exception ignored) {
            // Some legacy MediaPlayer builds do not support track selection on HLS.
        }
    }

    void playStream(String playUrl, Map<String, String> headers) {
        Uri uri = Uri.parse(playUrl);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP
                && headers != null && !headers.isEmpty()) {
            setVideoURI(uri, headers);
        } else {
            setVideoURI(uri);
        }
        start();
    }

    boolean isPlayingStream() {
        return isPlaying();
    }

    void pauseStream() {
        pause();
    }

    void resumeStream() {
        start();
    }

    void stopStream() {
        stopPlayback();
    }

    void releasePlayer() {
        stopPlayback();
    }

    void setDisplayMode(int mode) {
        displayMode = mode;
        requestLayout();
    }

    void setVideoDimensions(int width, int height) {
        if (videoWidth == width && videoHeight == height) {
            return;
        }
        videoWidth = width;
        videoHeight = height;
        requestLayout();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        if (displayMode == MODE_FIT) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            return;
        }

        int availableWidth = View.MeasureSpec.getSize(widthMeasureSpec);
        int availableHeight = View.MeasureSpec.getSize(heightMeasureSpec);
        if (availableWidth == 0 || availableHeight == 0) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            return;
        }

        if (displayMode == MODE_STRETCH) {
            setMeasuredDimension(availableWidth, availableHeight);
            return;
        }

        float aspectRatio;
        boolean crop = displayMode == MODE_FILL;
        if (crop) {
            if (videoWidth <= 0 || videoHeight <= 0) {
                setMeasuredDimension(availableWidth, availableHeight);
                return;
            }
            aspectRatio = (float) videoWidth / videoHeight;
        } else {
            aspectRatio = displayMode == MODE_4_3 ? 4f / 3f : 16f / 9f;
        }

        float availableRatio = (float) availableWidth / availableHeight;
        int measuredWidth;
        int measuredHeight;
        if ((crop && aspectRatio > availableRatio) || (!crop && aspectRatio < availableRatio)) {
            measuredHeight = availableHeight;
            measuredWidth = Math.round(measuredHeight * aspectRatio);
        } else {
            measuredWidth = availableWidth;
            measuredHeight = Math.round(measuredWidth / aspectRatio);
        }
        setMeasuredDimension(measuredWidth, measuredHeight);
    }
}
