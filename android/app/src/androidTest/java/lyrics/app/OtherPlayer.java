package lyrics.app;

import android.app.Activity;
import android.content.Intent;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Bundle;

/**
 * Another app's player as Android sees one: a session that says it plays (OtherAppTest). It runs in the
 * test package's own process, which has no Kotlin library, so it is Java.
 */
public class OtherPlayer extends Activity {
    private MediaSession session;

    @Override protected void onCreate(Bundle b) { super.onCreate(b); play(getIntent()); }
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); play(i); }

    private void play(Intent i) {
        stop();
        String title = i.getStringExtra("title");
        if (title == null) { finish(); return; }
        session = new MediaSession(this, "other");
        session.setMetadata(new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Somebody").putLong(MediaMetadata.METADATA_KEY_DURATION, 44000).build());
        session.setActive(true);
        session.setPlaybackState(new PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f).build());
    }

    private void stop() { if (session != null) session.release(); session = null; }
    @Override protected void onDestroy() { stop(); super.onDestroy(); }
}
