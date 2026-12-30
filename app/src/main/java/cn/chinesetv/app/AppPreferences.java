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
    static final String LAST_CHANNEL_GROUP_KEY = "last_channel_group";
    static final String LAST_CHANNEL_MIGU_PID_KEY = "last_channel_migu_pid";
    static final String LAST_CHANNEL_USER_AGENT_KEY = "last_channel_user_agent";
    static final String LAST_CHANNEL_REFERER_KEY = "last_channel_referer";
    static final String LAST_CATEGORY_KEY = "last_category";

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

    static int getLastCategory(Context context) {
        int category = get(context).getInt(LAST_CATEGORY_KEY, ChannelCategory.ALL);
        if (category < 0 || category >= ChannelCategory.COUNT) {
            return ChannelCategory.ALL;
        }
        return category;
    }

    static void saveLastPlayedChannel(Context context, Channel channel, int category, boolean syncCommit) {
        if (channel == null) {
            return;
        }
        int safeCategory = (category >= 0 && category < ChannelCategory.COUNT)
                ? category
                : ChannelCategory.ALL;
        SharedPreferences.Editor editor = get(context).edit()
                .putString(LAST_CHANNEL_URL_KEY, channel.url)
                .putString(LAST_CHANNEL_NAME_KEY, channel.name)
                .putString(LAST_CHANNEL_GROUP_KEY, channel.groupTitle != null ? channel.groupTitle : "")
                .putString(LAST_CHANNEL_MIGU_PID_KEY, channel.miguPid != null ? channel.miguPid : "")
                .putString(LAST_CHANNEL_USER_AGENT_KEY, channel.userAgent != null ? channel.userAgent : "")
                .putString(LAST_CHANNEL_REFERER_KEY, channel.referer != null ? channel.referer : "")
                .putInt(LAST_CATEGORY_KEY, safeCategory);
        if (syncCommit) {
            editor.commit();
        } else {
            editor.apply();
        }
    }

    static Channel getLastPlayedChannel(Context context) {
        SharedPreferences prefs = get(context);
        String url = prefs.getString(LAST_CHANNEL_URL_KEY, null);
        String name = prefs.getString(LAST_CHANNEL_NAME_KEY, null);
        if (url == null || url.length() == 0 || name == null || name.length() == 0) {
            return null;
        }
        String group = prefs.getString(LAST_CHANNEL_GROUP_KEY, "");
        String miguPid = prefs.getString(LAST_CHANNEL_MIGU_PID_KEY, "");
        if (miguPid != null && miguPid.length() > 0) {
            return Channel.forMigu(name, miguPid, group);
        }
        if (url.startsWith(Channel.MIGU_SCHEME_PREFIX)) {
            String pid = url.substring(Channel.MIGU_SCHEME_PREFIX.length());
            if (pid.length() > 0) {
                return Channel.forMigu(name, pid, group);
            }
        }
        String userAgent = prefs.getString(LAST_CHANNEL_USER_AGENT_KEY, "");
        String referer = prefs.getString(LAST_CHANNEL_REFERER_KEY, "");
        return new Channel(
                name,
                url,
                group,
                userAgent != null && userAgent.length() > 0 ? userAgent : null,
                referer != null && referer.length() > 0 ? referer : null);
    }
}
