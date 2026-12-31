// SPDX-License-Identifier: GPL-3.0-or-later
package com.armsx2.achievements;

import android.content.Context;

import java.net.URI;
import java.net.URL;
import java.util.Locale;

/** Loopback RA server override set by companion proxy apps through RetroAchievementsHostOverrideReceiver. */
public final class RaHostOverride {
    private static final String PREFS_NAME = "swan-ra";
    private static final String KEY_HOST = "hostOverride";
    private static final String RA_HOST = "retroachievements.org";

    private RaHostOverride() {}

    public static void set(Context context, String host) {
        String normalized = normalize(host);
        if (context == null) return;
        if (normalized == null) {
            clear(context);
            return;
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putString(KEY_HOST, normalized).commit();
    }

    public static void clear(Context context) {
        if (context == null) return;
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().remove(KEY_HOST).commit();
    }

    public static String get(Context context) {
        if (context == null) return null;
        return normalize(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_HOST, null));
    }

    /** Returns the request URL to use: the RA address itself, or the same path and query on the loopback host. */
    public static String target(String address, String host) throws Exception {
        URL url = new URL(address);
        if (!url.getProtocol().equals("https") || !url.getHost().equals(RA_HOST) || url.getPort() != -1 || url.getUserInfo() != null) {
            return null;
        }
        String normalized = normalize(host);
        return normalized == null ? address : normalized + url.getFile();
    }

    /** What a sign-in pop-up says under its title: with a proxy app in between, that it is there. */
    public static String noticeDetail(int kind, String detail, String host) {
        if (normalize(host) == null) return detail;
        if (kind == com.armsx2.ui.RaToasts.KIND_LOGIN) return "Using a proxy app on this device  \u00B7  " + detail;
        return detail;
    }

    static String normalize(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        if (trimmed.isEmpty()) return null;
        try {
            URI uri = new URI(trimmed.contains("://") ? trimmed : "http://" + trimmed);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.US);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.US);
            String path = uri.getRawPath();
            boolean loopback = host.equals("127.0.0.1") || host.equals("localhost");
            boolean bare = uri.getRawUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null
                    && (path == null || path.isEmpty() || path.equals("/"));
            if (!scheme.equals("http") || !loopback || uri.getPort() < 1 || uri.getPort() > 65535 || !bare) return null;
            return scheme + "://" + host + ":" + uri.getPort();
        } catch (Exception e) {
            return null;
        }
    }
}
