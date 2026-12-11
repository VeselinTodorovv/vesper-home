package com.vesper.home;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

/**
 * Receives setup values pushed over ADB (protected by android.permission.DUMP so ordinary apps
 * on the device cannot overwrite API keys, NextDNS profile IDs, or the Live TV server URL).
 */
public class ConfigReceiver extends BroadcastReceiver {
    private static final String TAG = "VesperConfig";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        SharedPreferences.Editor ed = U.prefs(context).edit();
        boolean changed = false;

        String nid = intent.getStringExtra("nextdns_id");
        if (nid != null) {
            nid = nid.trim();
            if (nid.isEmpty() || U.isValidNextDnsId(nid)) {
                ed.putString("nextdns_id", nid);
                changed = true;
            } else {
                Log.w(TAG, "Ignored invalid nextdns_id");
            }
        }
        String nkey = intent.getStringExtra("nextdns_key");
        if (nkey != null) {
            ed.putString("nextdns_key", nkey.trim());
            changed = true;
        }
        String tk = intent.getStringExtra("tmdb");
        if (tk != null) {
            ed.putString("tmdb_key", tk.trim());
            changed = true;
        }
        String nm = intent.getStringExtra("name");
        if (nm != null) {
            ed.putString(U.P_NAME, nm.trim());
            changed = true;
        }
        String lt = intent.getStringExtra("livetv");
        if (lt != null) {
            String norm = PhoneSetup.normalizeLiveTvUrl(lt);
            if (norm != null) {
                ed.putString(GuideActivity.P_SRC, norm);
                changed = true;
            } else {
                Log.w(TAG, "Ignored non-HTTPS livetv URL");
            }
        }
        String np = intent.getStringExtra("nuvio_pkg");
        if (np != null) {
            np = np.trim();
            if (np.isEmpty() || U.isValidPackageName(np)) {
                ed.putString(U.P_NUVIO_PKG, np);
                changed = true;
            }
        }
        String dk = intent.getStringExtra("dock");
        if (dk != null) {
            java.util.List<String> pkgs = new java.util.ArrayList<>();
            for (String raw : dk.split(",")) pkgs.add(raw.trim());
            Apps.saveDock(context, pkgs); // keeps valid package names, at most Apps.DOCK_MAX
        }
        String xp = intent.getStringExtra("xperience_url");
        if (xp != null) {
            String norm = XperienceClient.Parser.normalizeBaseUrl(xp);
            if (norm != null) {
                ed.putString(U.P_XPERIENCE_URL, norm);
                ed.putInt(U.P_XPERIENCE_REV, U.prefs(context).getInt(U.P_XPERIENCE_REV, 0) + 1);
                changed = true;
            } else {
                Log.w(TAG, "Ignored non-HTTPS xperience_url");
            }
        }
        String tcid = intent.getStringExtra("trakt_client_id");
        if (tcid != null) {
            ed.putString(U.P_TRAKT_CLIENT_ID, tcid.trim());
            changed = true;
        }
        boolean forceExpireTrakt = intent.getBooleanExtra("trakt_force_expire", false);
        boolean corruptRefreshTrakt = intent.getBooleanExtra("trakt_corrupt_refresh", false);
        if (intent.hasExtra("trakt_debug_offline")) {
            boolean off = intent.getBooleanExtra("trakt_debug_offline", false);
            TraktClient.setDebugOffline(off);
            Log.i(TAG, "trakt_debug_offline=" + off);
        }
        String undoEp = intent.getStringExtra("trakt_undo_ep");
        if (undoEp != null && !undoEp.trim().isEmpty()) {
            String[] parts = undoEp.trim().split(":");
            if (parts.length == 3) {
                try {
                    long tid = Long.parseLong(parts[0]);
                    int s = Integer.parseInt(parts[1]);
                    int e = Integer.parseInt(parts[2]);
                    Nuvio.Item it = new Nuvio.Item();
                    it.type = "series";
                    it.tmdbId = tid;
                    final Context app = context.getApplicationContext();
                    TraktClient.removeEpisodeFromHistory(app, it, s, e, (ok, code) ->
                            Log.i(TAG, "trakt_undo_ep S" + s + "E" + e + " ok=" + ok + " HTTP " + code));
                } catch (Throwable ignored) {}
            }
        }
        if (corruptRefreshTrakt) {
            ed.putString(U.P_TRAKT_REFRESH, "corrupt_refresh_test");
            ed.putString(U.P_TRAKT_EXPIRES, "1");
            changed = true;
        } else if (forceExpireTrakt) {
            ed.putString(U.P_TRAKT_EXPIRES, "1");
            changed = true;
        }
        String scid = intent.getStringExtra("spotify_client_id");
        if (scid != null) {
            ed.putString(U.P_SPOTIFY_CLIENT_ID, scid.trim());
            changed = true;
        }
        boolean forceExpireSpotify = intent.getBooleanExtra("spotify_force_expire", false);
        boolean corruptRefreshSpotify = intent.getBooleanExtra("spotify_corrupt_refresh", false);
        if (intent.hasExtra("spotify_debug_offline")) {
            boolean off = intent.getBooleanExtra("spotify_debug_offline", false);
            SpotifyClient.setDebugOffline(off);
            Log.i(TAG, "spotify_debug_offline=" + off);
        }
        if (corruptRefreshSpotify) {
            ed.putString(U.P_SPOTIFY_REFRESH, "corrupt_spotify_refresh_test");
            ed.putString(U.P_SPOTIFY_EXPIRES, "1");
            changed = true;
        } else if (forceExpireSpotify) {
            ed.putString(U.P_SPOTIFY_EXPIRES, "1");
            changed = true;
        }
        if (changed) ed.apply();
        if (corruptRefreshTrakt || forceExpireTrakt) {
            final Context app = context.getApplicationContext();
            final String tag = corruptRefreshTrakt ? "trakt_corrupt_refresh" : "trakt_force_expire";
            U.IO.execute(() -> {
                String tok = TraktClient.ensureValidToken(app);
                Log.i(TAG, tag + " refresh " + (tok != null ? "ok" : "failed")
                        + " reconnectNeeded=" + TraktClient.needsReconnect(app));
            });
        }
        if (corruptRefreshSpotify || forceExpireSpotify) {
            final Context app = context.getApplicationContext();
            final String tag = corruptRefreshSpotify ? "spotify_corrupt_refresh" : "spotify_force_expire";
            U.IO.execute(() -> {
                String tok = SpotifyClient.ensureValidToken(app);
                Log.i(TAG, tag + " refresh " + (tok != null ? "ok" : "failed")
                        + " reconnectNeeded=" + SpotifyClient.needsReconnect(app));
            });
        }
        if (intent.getBooleanExtra("spotify_probe", false)) {
            final Context app = context.getApplicationContext();
            U.IO.execute(() -> SpotifyClient.probeAllEndpoints(app));
        }
        String spikeMode = intent.getStringExtra("spotify_connect_spike");
        if (spikeMode != null && !spikeMode.trim().isEmpty()) {
            final Context app = context.getApplicationContext();
            final String m = spikeMode.trim();
            final String uriArg = intent.getStringExtra("spotify_uri");
            U.IO.execute(() -> SpotifyClient.probeConnectSpike(app, m, uriArg));
        }
    }
}
