
package com.nikhildcrypto.sonora;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.SimpleBasePlayer;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.CommandButton;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;

import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;

/**
 * Sonora notification and lock-screen playback service.
 * The WebView audio element remains the actual audio player.
 * This MediaSession mirrors its state and forwards media controls to JavaScript.
 */
@UnstableApi
public class SonoraPlaybackService extends MediaSessionService {

    private static final String TAG = "SonoraPlaybackService";

    interface Sink {
        void send(String action, long ms);
    }

    static final Handler H = new Handler(Looper.getMainLooper());

    static volatile boolean up;
    static volatile Sink sink;

    private static Proxy proxy;

    static Proxy proxy() {
        if (proxy == null) {
            proxy = new Proxy();
        }
        return proxy;
    }

    /**
     * Mirrors the WebView audio player's state.
     */
    static final class Proxy extends SimpleBasePlayer {

        private static final Commands CMDS =
                new Commands.Builder()
                        .addAll(
                                COMMAND_PLAY_PAUSE,
                                COMMAND_SEEK_TO_PREVIOUS,
                                COMMAND_SEEK_TO_NEXT,
                                COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                                COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                                COMMAND_SEEK_FORWARD,
                                COMMAND_SEEK_BACK,
                                COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                                COMMAND_GET_CURRENT_MEDIA_ITEM,
                                COMMAND_GET_METADATA,
                                COMMAND_GET_TIMELINE
                        )
                        .build();

        private boolean has;
        private boolean playing;

        private String id = "";

        private MediaMetadata meta = MediaMetadata.EMPTY;

        private long pos;
        private long dur;
        private long posAt;

        private float speed = 1f;

        Proxy() {
            super(Looper.getMainLooper());
        }

        boolean hasMedia() {
            return has;
        }

        void clear() {
            has = false;
            playing = false;
            invalidateState();
            Log.d(TAG, "Proxy cleared");
        }

        void setMeta(String id, MediaMetadata meta) {
            this.id = id;
            this.meta = meta;
            has = true;

            Log.d(TAG, "Metadata updated: " + meta.title);
        }

        void setState(boolean playing, long pos, long dur, float speed) {
            this.playing = playing;
            this.pos = pos;
            this.dur = dur;
            this.speed = speed;

            posAt = SystemClock.elapsedRealtime();

            invalidateState();

            Log.d(
                    TAG,
                    "Playback state updated: playing=" + playing
                            + ", position=" + pos
                            + ", duration=" + dur
            );
        }

        @Override
        protected State getState() {

            State.Builder b =
                    new State.Builder().setAvailableCommands(CMDS);

            if (!has) {
                return b.build();
            }

            long now = pos + (
                    playing
                            ? (long) (
                                    (SystemClock.elapsedRealtime() - posAt) * speed
                            )
                            : 0
            );

            MediaItem item =
                    new MediaItem.Builder()
                            .setMediaId(id)
                            .setMediaMetadata(meta)
                            .build();

            MediaItemData current =
                    new MediaItemData.Builder("c")
                            .setMediaItem(item)
                            .setDurationUs(
                                    dur > 0
                                            ? dur * 1000
                                            : androidx.media3.common.C.TIME_UNSET
                            )
                            .setIsSeekable(true)
                            .build();

            return b
                    .setPlaylist(
                            ImmutableList.of(
                                    new MediaItemData.Builder("p").build(),
                                    current,
                                    new MediaItemData.Builder("n").build()
                            )
                    )
                    .setCurrentMediaItemIndex(1)
                    .setPlaybackState(Player.STATE_READY)
                    .setPlayWhenReady(
                            playing,
                            Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
                    )
                    .setPlaybackParameters(
                            new PlaybackParameters(speed)
                    )
                    .setSeekBackIncrementMs(10_000)
                    .setSeekForwardIncrementMs(10_000)
                    .setContentPositionMs(
                            playing
                                    ? PositionSupplier.getExtrapolating(now, speed)
                                    : PositionSupplier.getConstant(now)
                    )
                    .build();
        }

        private ListenableFuture<?> out(String action, long ms) {

            Sink currentSink = sink;

            if (currentSink != null) {
                currentSink.send(action, ms);
            } else {
                Log.w(TAG, "No JavaScript sink for action: " + action);
            }

            return Futures.immediateVoidFuture();
        }

        @Override
        protected ListenableFuture<?> handleSetPlayWhenReady(boolean play) {
            return out(play ? "play" : "pause", 0);
        }

        @Override
        protected ListenableFuture<?> handleSeek(
                int index,
                long positionMs,
                int command
        ) {

            switch (command) {

                case COMMAND_SEEK_TO_NEXT:
                case COMMAND_SEEK_TO_NEXT_MEDIA_ITEM:
                    return out("next", 0);

                case COMMAND_SEEK_TO_PREVIOUS:
                case COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM:
                    return out("prev", 0);

                default:
                    return out("seek", Math.max(0, positionMs));
            }
        }
    }

    private MediaSession session;

    @Override
    public void onCreate() {
        super.onCreate();

        Log.i(TAG, "Service onCreate started");

        up = true;

        try {

            CommandButton forwardButton =
                    new CommandButton.Builder(
                            CommandButton.ICON_SKIP_FORWARD_10
                    )
                            .setPlayerCommand(Player.COMMAND_SEEK_FORWARD)
                            .setDisplayName("Forward 10 seconds")
                            .build();

            session =
                    new MediaSession.Builder(this, proxy())
                            .setCustomLayout(
                                    ImmutableList.of(forwardButton)
                            )
                            .build();

            addSession(session);

            Log.i(TAG, "MediaSession created and registered");

        } catch (Exception e) {

            Log.e(TAG, "MediaSession creation failed", e);

            up = false;
            throw e;
        }
    }

    @Nullable
    @Override
    public MediaSession onGetSession(MediaSession.ControllerInfo controller) {

        Log.d(TAG, "onGetSession called");

        return session;
    }

    @Override
    public void onUpdateNotification(
            MediaSession mediaSession,
            boolean startInForegroundRequired
    ) {

        Log.i(
                TAG,
                "Notification update requested:"
                        + " foreground=" + startInForegroundRequired
                        + ", playing=" + mediaSession.getPlayer().isPlaying()
                        + ", playWhenReady=" + mediaSession.getPlayer().getPlayWhenReady()
                        + ", mediaItems=" + mediaSession.getPlayer().getMediaItemCount()
        );

        super.onUpdateNotification(
                mediaSession,
                startInForegroundRequired
        );

        Log.i(TAG, "Media3 notification update completed");
    }

    @Override
    public void onTaskRemoved(android.content.Intent rootIntent) {

        Log.i(TAG, "Task removed");

        Proxy p = proxy();

        if (!p.getPlayWhenReady()) {
            Log.i(TAG, "Playback stopped; stopping service");
            stopSelf();
        } else {
            Log.i(TAG, "Playback active; keeping service alive");
        }
    }

    @Override
    public void onDestroy() {

        Log.i(TAG, "Service onDestroy");

        up = false;

        if (session != null) {
            session.release();
            session = null;
        }

        super.onDestroy();
    }
}
