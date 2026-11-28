package com.nikhildcrypto.sonora;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Base64;
import android.util.Log;

import androidx.core.content.ContextCompat;
import androidx.media3.common.MediaMetadata;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

@CapacitorPlugin(
        name = "SonoraNativeMedia",
        permissions = {
                @Permission(alias = "notifications", strings = {Manifest.permission.POST_NOTIFICATIONS})
        }
)
public class SonoraNativeMediaPlugin extends Plugin {
    private static final String TAG = "SonoraNativeMedia";
    private boolean notificationPermissionRequestInFlight;

    @Override public void load() {
        SonoraPlaybackService.sink = (a, ms) -> {
            JSObject o = new JSObject();
            o.put("a", a);
            o.put("t", ms);
            notifyListeners("action", o);
        };
    }

    /** {clear:true} | {pos,dur,playing,speed, [id,title,artist,album,art(base64 jpeg)]} — meta only sent on track change. */
    @PluginMethod public void update(PluginCall c) {
        boolean clear = c.getBoolean("clear", false);
        boolean newTrack = c.hasOption("title");
        boolean playing = c.getBoolean("playing", false);
        long pos = c.getLong("pos", 0L), dur = c.getLong("dur", 0L);
        float speed = c.getDouble("speed", 1.0).floatValue();
        String id = c.getString("id", ""), art = c.getString("art", "");
        MediaMetadata.Builder m = new MediaMetadata.Builder()
                .setTitle(c.getString("title", ""))
                .setArtist(c.getString("artist", ""))
                .setAlbumTitle(c.getString("album", ""));
        if (!art.isEmpty()) m.setArtworkData(Base64.decode(art, Base64.DEFAULT), MediaMetadata.PICTURE_TYPE_FRONT_COVER);

        SonoraPlaybackService.H.post(() -> {
            SonoraPlaybackService.Proxy p = SonoraPlaybackService.proxy();
            if (clear) {
                p.clear();
                c.resolve();
                return;
            }
            if (newTrack) p.setMeta(id, m.build());
            p.setState(playing, pos, dur, speed);

            // Start the media session even when notification permission is denied. Android still
            // requires the foreground-service notification; denial can hide it from the drawer.
            if (playing && p.hasMedia() && !SonoraPlaybackService.up) {
                try {
                    ContextCompat.startForegroundService(
                            getContext(), new Intent(getContext(), SonoraPlaybackService.class));
                } catch (Exception e) {
                    Log.e(TAG, "Unable to start media playback service", e);
                }
            }

            // Ask while playback starts in the foreground. Starting the media session must not
            // wait for the user to answer: otherwise playback continues without its media session.
            if (playing && Build.VERSION.SDK_INT >= 33
                    && ContextCompat.checkSelfPermission(getContext(), Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED
                    && getActivity() != null
                    && !notificationPermissionRequestInFlight) {
                notificationPermissionRequestInFlight = true;
                requestPermissionForAlias("notifications", c, "notificationPermissionResult");
                return;
            }
            c.resolve();
        });
    }

    @PermissionCallback
    private void notificationPermissionResult(PluginCall call) {
        notificationPermissionRequestInFlight = false;
        // The service was started before the dialog. Resolve whether the user grants or denies.
        call.resolve();
    }
}
