package org.autojs.source.engine.android;

import android.content.Context;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import org.json.JSONObject;
import java.util.HashMap;
import java.util.Map;

/** Independent new media.MediaPlayer() instances. All methods run on the host media looper. */
final class Node24MediaPlayers {
    interface Sink { void send(String token, Object event); }

    private final Map<Integer, MediaPlayer> players = new HashMap<>();
    private final Sink sink;
    private int nextId;

    Node24MediaPlayers(Sink sink) { this.sink = sink; }

    private void send(int id, MediaPlayer source, String event) {
        if (players.get(id) == source) sink.send("media_player_" + id, event);
    }

    Object request(Context context, JSONObject req) throws Exception {
        String op = req.getString("op");
        if ("create".equals(op)) {
            if (players.size() >= 16) throw new IllegalStateException("请先释放不用的 MediaPlayer");
            final int id = ++nextId;
            MediaPlayer p = new MediaPlayer();
            p.setOnPreparedListener(mp -> send(id, mp, "prepared"));
            p.setOnSeekCompleteListener(mp -> send(id, mp, "seek"));
            p.setOnCompletionListener(mp -> send(id, mp, "complete"));
            p.setOnErrorListener((mp, what, extra) -> {
                send(id, mp, "error:" + what + ":" + extra);
                return true;
            });
            players.put(id, p);
            return id;
        }
        int id = req.getInt("playerId");
        MediaPlayer p = players.get(id);
        if (p == null) throw new IllegalStateException("MediaPlayer 已释放");
        switch (op) {
            case "native": return p;
            case "isPlaying": return p.isPlaying();
            case "position": return p.getCurrentPosition();
            case "duration": return p.getDuration();
            case "source": {
                String path = req.getString("path");
                if (path.startsWith("content://") || path.startsWith("file://")) {
                    p.setDataSource(context, Uri.parse(path));
                } else p.setDataSource(path);
                break;
            }
            case "volume": p.setVolume((float) req.getDouble("left"), (float) req.getDouble("right")); break;
            case "loop": p.setLooping(req.getBoolean("enabled")); break;
            case "screen": p.setScreenOnWhilePlaying(req.getBoolean("enabled")); break;
            case "prepare": p.prepareAsync(); break;
            case "prepareSync": p.prepare(); break;
            case "seek": {
                int ms = req.getInt("ms");
                if (Build.VERSION.SDK_INT >= 26) p.seekTo(ms, MediaPlayer.SEEK_CLOSEST);
                else p.seekTo(ms);
                break;
            }
            case "start": p.start(); break;
            case "pause": p.pause(); break;
            case "stop": p.stop(); break;
            case "release":
                players.remove(id);
                p.release();
                break;
            default: throw new IllegalArgumentException("未知播放器操作 " + op);
        }
        return true;
    }

    void close() {
        for (MediaPlayer player : players.values()) {
            try { player.release(); }
            catch (RuntimeException e) { android.util.Log.w("Node24MediaPlayers", "release", e); }
        }
        players.clear();
    }
}
