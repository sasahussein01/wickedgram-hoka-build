package org.telegram.messenger.hoka;

/**
 * Hoka (Supabase) configuration for the Wickedgram fork.
 * Values are the public client settings of John's real hoka-chat project
 * (same project FLAKBAT uses). The anon key is a public client key; access
 * control is enforced by Row Level Security on the server. No service_role
 * key or database password belongs in the app.
 */
public final class HokaConfig {
    /**
     * Hoka mode: Telegram MTProto / Telegram servers are disabled in this
     * build. ApplicationLoader skips the Telegram client startup and
     * ConnectionsManager never calls native_init, so no connection to any
     * Telegram DC is opened. All networking goes to Supabase (hoka-chat).
     */
    public static final boolean ENABLED = true;
    public static final String SUPABASE_URL = "https://lqdnnfghdqouuflfaovx.supabase.co";
    public static final String SUPABASE_ANON_KEY = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6ImxxZG5uZmdoZHFvdXVmbGZhb3Z4Iiwicm9sZSI6ImFub24iLCJpYXQiOjE3OTgzOTY2NzUsImV4cCI6MjExMzk3MjY3NX0.2RYGiLYRohYsthnbVmxvTs7g1fO2yp3YSaLUhYqjdXk";
    /** Google OAuth *Web* client id: the ID token audience Supabase verifies. */
    public static final String GOOGLE_WEB_CLIENT_ID = "249847054702-d7af24h68grdltdr2om2jhv7qq1elci3.apps.googleusercontent.com";
    public static final String OAUTH_REDIRECT = "wickedgram://login-callback";
    /**
     * Hoka release number, compared with updates/latest.json on the update
     * server. Bump this (and the CI buildNumber, which becomes the Android
     * versionCode suffix) for every published update; a higher number on
     * the server forces the in-app update dialog on every open.
     */
    public static final int VERSION = 10;
    public static final String VERSION_NAME = "10.0-hoka";
    /**
     * Forced-update manifest, checked on every app open (GitHub = server).
     * The GitHub API contents endpoint is used instead of
     * raw.githubusercontent.com because the raw CDN caches for minutes,
     * which would delay the forced dialog after publishing.
     */
    public static final String UPDATE_MANIFEST_URL =
            "https://api.github.com/repos/sasahussein01/wickedgram-hoka-build/contents/updates/latest.json";
    private HokaConfig() {}
}
