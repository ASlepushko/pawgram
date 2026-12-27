package org.telegram.ui.Components;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.MediaController;
import android.widget.ProgressBar;
import android.widget.Toast;
import android.widget.VideoView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.tgnet.PawgramRoute;

import java.util.Collections;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class PawgramVideo {
    private static final Pattern YOUTUBE = Pattern.compile("/(?:embed/|shorts/|live/|v/)?([a-zA-Z0-9_-]{11})/?");
    private static final Pattern VK = Pattern.compile("/(?:video|clip)(-?\\d{1,15}_\\d{1,15})/?");

    private static String path(String link) {
        if (link == null) return null;
        Uri uri = Uri.parse(link);
        if (!"https".equalsIgnoreCase(uri.getScheme()) && !"http".equalsIgnoreCase(uri.getScheme())) return null;
        if (uri.getHost() == null || uri.getPath() == null || uri.getUserInfo() != null) return null;
        String host = uri.getHost().toLowerCase(Locale.ROOT).replaceFirst("^(www|m|music|player)\\.","");
        String path = uri.getPath();
        if (host.equals("youtu.be") || host.equals("youtube.com") || host.equals("youtube-nocookie.com")) {
            if (path.equals("/watch")) path = "/" + uri.getQueryParameter("v");
            Matcher match = YOUTUBE.matcher(path);
            if (match.matches()) return "yt/" + match.group(1);
        } else if (host.equals("vk.com") || host.equals("vk.ru") || host.equals("vkvideo.ru")) {
            if (path.equals("/video_ext.php")) path = "/video" + uri.getQueryParameter("oid") + "_" + uri.getQueryParameter("id");
            String z = uri.getQueryParameter("z");
            if (z != null && z.startsWith("video")) path = "/" + z.split("/", 2)[0];
            Matcher match = VK.matcher(path);
            if (match.matches()) return "vk/" + match.group(1);
        }
        return null;
    }

    public static boolean open(Context context, String link, int startSeconds) {
        if (!PawgramRoute.isManaged(context)) return false;
        String route = path(link);
        if (route == null) return false;
        Activity activity = AndroidUtilities.getActivity(context);
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return true;
        Dialog dialog = new Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        FrameLayout root = new FrameLayout(activity);
        root.setBackgroundColor(Color.BLACK);
        VideoView player = new VideoView(activity);
        root.addView(player, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        ProgressBar loading = new ProgressBar(activity);
        root.addView(loading, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        MediaController controls = new MediaController(activity);
        player.setMediaController(controls);
        player.setOnPreparedListener(media -> {
            loading.setVisibility(View.GONE);
            if (startSeconds > 0) player.seekTo(startSeconds * 1000);
            player.start();
            controls.show();
        });
        player.setOnErrorListener((media, what, extra) -> {
            dialog.dismiss();
            Toast.makeText(activity, LocaleController.getPawgramString(R.string.PawgramVideoUnavailable), Toast.LENGTH_LONG).show();
            return true;
        });
        dialog.setOnDismissListener(ignored -> player.stopPlayback());
        dialog.setContentView(root);
        dialog.show();
        player.setVideoURI(Uri.parse("https://web.pawgram.art/video/" + route),
                Collections.singletonMap("android-allow-cross-domain-redirect", "0"));
        return true;
    }
}
