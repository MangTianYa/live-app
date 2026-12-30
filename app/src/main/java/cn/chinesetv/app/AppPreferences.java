package cn.chinesetv.app;

import android.content.Context;
import android.content.SharedPreferences;

final class AppPreferences {
    static final String PREFS_NAME = "player_preferences";
    static final String DISPLAY_MODE_KEY = "display_mode";
    static final String VIDEO_QUALITY_KEY = "video_quality";
    static final String PLAYLIST_SOURCE_KEY = "playlist_source";
    static final String LAST_CHANNEL_URL_KEY = "last_channel_url";
    static final String LAST_CHANNEL_NAME_KEY = "last_channel_name";

    static final int QUALITY_AUTO = 0;
    static final int QUALITY_UHD = 1;
    static final int QUALITY_HD = 2;
    static final int QUALITY_SD = 3;

    private AppPreferences() {
    }

    static SharedPreferences get(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    static PlaylistSource getSelectedSource(Context context) {
        String id = get(context).getString(PLAYLIST_SOURCE_KEY, PlaylistSource.ID_AUTO);
        return PlaylistSource.findById(id);
    }

    static void setSelectedSource(Context context, PlaylistSource source) {
        PlaylistSource value = source != null ? source : PlaylistSource.AUTO;
        get(context).edit().putString(PLAYLIST_SOURCE_KEY, value.id).apply();
    }

    static int getDisplayMode(Context context) {
        int mode = get(context).getInt(DISPLAY_MODE_KEY, AspectRatioVideoView.MODE_FIT);
        if (mode < AspectRatioVideoView.MODE_FIT || mode > AspectRatioVideoView.MODE_4_3) {
            return AspectRatioVideoView.MODE_FIT;
        }
        return mode;
    }

    static void setDisplayMode(Context context, int mode) {
        if (mode < AspectRatioVideoView.MODE_FIT || mode > AspectRatioVideoView.MODE_4_3) {
            mode = AspectRatioVideoView.MODE_FIT;
        }
        get(context).edit().putInt(DISPLAY_MODE_KEY, mode).apply();
    }

    static int getVideoQuality(Context context) {
        int quality = get(context).getInt(VIDEO_QUALITY_KEY, QUALITY_AUTO);
        if (quality < QUALITY_AUTO || quality > QUALITY_SD) {
            return QUALITY_AUTO;
        }
        return quality;
    }

    static void setVideoQuality(Context context, int quality) {
        if (quality < QUALITY_AUTO || quality > QUALITY_SD) {
            quality = QUALITY_AUTO;
        }
        get(context).edit().putInt(VIDEO_QUALITY_KEY, quality).apply();
    }
}
