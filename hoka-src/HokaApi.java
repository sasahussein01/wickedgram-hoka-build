package org.telegram.messenger.hoka;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Minimal Supabase client (Auth + PostgREST) for the real hoka-chat project.
 * This replaces the Telegram MTProto transport in this build: every network
 * call made by the Hoka screens goes to HokaConfig.SUPABASE_URL only.
 *
 * Chat data uses the tables that already exist on the server:
 *   public.profiles        (id, username, display_name, avatar_url, email, ...)
 *   public.direct_messages (id, sender_id, receiver_id, body, is_encrypted, created_at)
 * The conversations/conversation_members/messages schema in
 * ~/workspace/wickedgram/supabase/schema.sql is NOT applied on the server yet
 * (verified by REST probe), so it is not used here.
 */
public final class HokaApi {
    public static final String TAG = "HokaSupabase";
    private static String prefsName() {
        return prefsNameFor(org.telegram.messenger.UserConfig.selectedAccount);
    }
    public static String prefsNameFor(int acc) {
        return acc == 0 ? "hoka_session" : "hoka_session_" + acc;
    }
    public static final ExecutorService IO = Executors.newCachedThreadPool();

    private HokaApi() {}

    public interface Callback<T> {
        void onResult(T value, String error);
    }

    public static final class Session {
        public String accessToken;
        public String refreshToken;
        public String userId;
        public String email;
        public long expiresAtMs;
    }

    // ---------------------------------------------------------------- session
    public static Session loadSession(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(prefsName(), Context.MODE_PRIVATE);
        String at = p.getString("access_token", null);
        if (at == null) return null;
        Session s = new Session();
        s.accessToken = at;
        s.refreshToken = p.getString("refresh_token", null);
        s.userId = p.getString("user_id", null);
        s.email = p.getString("email", null);
        s.expiresAtMs = p.getLong("expires_at", 0);
        return s;
    }

    public static void saveSession(Context ctx, Session s) {
        ctx.getSharedPreferences(prefsName(), Context.MODE_PRIVATE).edit()
                .putString("access_token", s.accessToken)
                .putString("refresh_token", s.refreshToken)
                .putString("user_id", s.userId)
                .putString("email", s.email)
                .putLong("expires_at", s.expiresAtMs)
                .apply();
    }

    public static void clearSession(Context ctx) {
        ctx.getSharedPreferences(prefsName(), Context.MODE_PRIVATE).edit().clear().apply();
    }

    /** Multi-account: save/load a session in a specific account slot,
     *  not whichever account is currently selected (v9 bug: adding a
     *  second account overwrote the first and never showed/switchable). */
    public static void saveSessionForAccount(Context ctx, Session s, int account) {
        ctx.getSharedPreferences(prefsNameFor(account), Context.MODE_PRIVATE).edit()
                .putString("access_token", s.accessToken)
                .putString("refresh_token", s.refreshToken)
                .putString("user_id", s.userId)
                .putString("email", s.email)
                .putLong("expires_at", s.expiresAtMs)
                .apply();
    }

    public static Session loadSessionForAccount(Context ctx, int account) {
        SharedPreferences p = ctx.getSharedPreferences(prefsNameFor(account),
                Context.MODE_PRIVATE);
        String at = p.getString("access_token", null);
        if (at == null) return null;
        Session s = new Session();
        s.accessToken = at;
        s.refreshToken = p.getString("refresh_token", null);
        s.userId = p.getString("user_id", null);
        s.email = p.getString("email", null);
        s.expiresAtMs = p.getLong("expires_at", 0);
        return s;
    }

    private static Session sessionFromJson(JSONObject d) throws Exception {
        Session s = new Session();
        s.accessToken = d.optString("access_token", null);
        s.refreshToken = d.optString("refresh_token", null);
        long expiresIn = d.optLong("expires_in", 3600);
        s.expiresAtMs = System.currentTimeMillis() + expiresIn * 1000L;
        JSONObject user = d.optJSONObject("user");
        if (user != null) {
            s.userId = user.optString("id", null);
            s.email = user.optString("email", null);
        }
        if (s.accessToken == null || s.userId == null) return null;
        return s;
    }

    /** Session built from an OAuth deep-link fragment (access_token=...&refresh_token=...). */
    public static Session sessionFromTokens(String accessToken, String refreshToken, long expiresInSec) {
        Session s = new Session();
        s.accessToken = accessToken;
        s.refreshToken = refreshToken;
        s.expiresAtMs = System.currentTimeMillis() + (expiresInSec > 0 ? expiresInSec : 3600) * 1000L;
        return s;
    }

    // ------------------------------------------------------------------- http
    private static final class Resp {
        int code;
        String body;
    }

    private static Resp http(String method, String pathAndQuery, String bearer, JSONObject json, boolean returnRepresentation) throws Exception {
        URL url = new URL(HokaConfig.SUPABASE_URL + pathAndQuery);
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("apikey", HokaConfig.SUPABASE_ANON_KEY);
        c.setRequestProperty("Authorization", "Bearer " + (bearer != null ? bearer : HokaConfig.SUPABASE_ANON_KEY));
        c.setRequestProperty("Accept", "application/json");
        if (returnRepresentation) c.setRequestProperty("Prefer", "return=representation");
        if (json != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = c.getOutputStream()) {
                os.write(json.toString().getBytes(StandardCharsets.UTF_8));
            }
        }
        Resp r = new Resp();
        r.code = c.getResponseCode();
        InputStream is = r.code >= 200 && r.code < 300 ? c.getInputStream() : c.getErrorStream();
        StringBuilder sb = new StringBuilder();
        if (is != null) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
        }
        r.body = sb.toString();
        Log.d(TAG, method + " " + pathAndQuery.split("\\?")[0] + " -> " + r.code);
        return r;
    }

    private static String errorOf(Resp r) {
        try {
            JSONObject d = new JSONObject(r.body);
            String m = d.optString("msg", "");
            if (m.isEmpty()) m = d.optString("message", "");
            if (m.isEmpty()) m = d.optString("error_description", "");
            if (m.isEmpty()) m = d.optString("error", "");
            if (!m.isEmpty()) return m + " (HTTP " + r.code + ")";
        } catch (Exception ignored) {}
        return "HTTP " + r.code + (r.body.isEmpty() ? "" : ": " + r.body.substring(0, Math.min(200, r.body.length())));
    }

    private static String enc(String v) throws Exception {
        return URLEncoder.encode(v, "UTF-8");
    }

    // ------------------------------------------------------------------- auth
    public static void signInWithPassword(String email, String password, Callback<Session> cb) {
        IO.execute(() -> {
            try {
                JSONObject body = new JSONObject().put("email", email).put("password", password);
                Resp r = http("POST", "/auth/v1/token?grant_type=password", null, body, false);
                if (r.code != 200) { cb.onResult(null, errorOf(r)); return; }
                Session s = sessionFromJson(new JSONObject(r.body));
                cb.onResult(s, s == null ? "رد غير متوقع من الخادم" : null);
            } catch (Exception e) {
                cb.onResult(null, String.valueOf(e.getMessage()));
            }
        });
    }

    public static void signUp(String email, String password, String displayName, Callback<Session> cb) {
        IO.execute(() -> {
            try {
                JSONObject meta = new JSONObject().put("display_name", displayName);
                JSONObject body = new JSONObject().put("email", email).put("password", password).put("data", meta);
                Resp r = http("POST", "/auth/v1/signup", null, body, false);
                if (r.code != 200 && r.code != 201) { cb.onResult(null, errorOf(r)); return; }
                JSONObject d = new JSONObject(r.body);
                Session s = sessionFromJson(d);
                if (s == null) {
                    // Confirm-email is enabled on hoka-chat: no session until the
                    // confirmation link in the mailbox is opened.
                    cb.onResult(null, "تم إنشاء الحساب. أكّد بريدك من رسالة التأكيد ثم سجّل الدخول.");
                    return;
                }
                cb.onResult(s, null);
            } catch (Exception e) {
                cb.onResult(null, String.valueOf(e.getMessage()));
            }
        });
    }

    /** Google ID token (from Credential Manager) -> Supabase session. */
    public static void signInWithGoogleIdToken(String idToken, Callback<Session> cb) {
        IO.execute(() -> {
            try {
                JSONObject body = new JSONObject().put("provider", "google").put("id_token", idToken);
                Resp r = http("POST", "/auth/v1/token?grant_type=id_token", null, body, false);
                if (r.code != 200) { cb.onResult(null, errorOf(r)); return; }
                Session s = sessionFromJson(new JSONObject(r.body));
                cb.onResult(s, s == null ? "رد غير متوقع من الخادم" : null);
            } catch (Exception e) {
                cb.onResult(null, String.valueOf(e.getMessage()));
            }
        });
    }

    public static void refresh(Session s, Callback<Session> cb) {
        IO.execute(() -> {
            try {
                JSONObject body = new JSONObject().put("refresh_token", s.refreshToken);
                Resp r = http("POST", "/auth/v1/token?grant_type=refresh_token", null, body, false);
                if (r.code != 200) { cb.onResult(null, errorOf(r)); return; }
                Session ns = sessionFromJson(new JSONObject(r.body));
                cb.onResult(ns, ns == null ? "رد غير متوقع من الخادم" : null);
            } catch (Exception e) {
                cb.onResult(null, String.valueOf(e.getMessage()));
            }
        });
    }

    /**
     * Return a session whose access token is valid for at least 5 more
     * minutes, refreshing (and persisting) it first when needed. v7 never
     * refreshed during polling, so ~1h after login every sync failed with
     * 401 forever and the app looked permanently disconnected.
     */
    public static void ensureFreshSession(Context ctx, Callback<Session> cb) {
        Session s = loadSession(ctx);
        if (s == null || s.userId == null) { cb.onResult(null, "no session"); return; }
        if (s.expiresAtMs > System.currentTimeMillis() + 5 * 60_000L) {
            cb.onResult(s, null); return;
        }
        if (s.refreshToken == null || s.refreshToken.isEmpty()) {
            cb.onResult(null, "session expired, no refresh token"); return;
        }
        refresh(s, (ns, err) -> {
            if (ns != null) {
                if (ns.userId == null) ns.userId = s.userId;
                if (ns.email == null) ns.email = s.email;
                saveSession(ctx, ns);
                Log.d(TAG, "Hoka session refreshed before sync");
                cb.onResult(ns, null);
            } else {
                Log.w(TAG, "Hoka session refresh failed: " + err);
                cb.onResult(null, err);
            }
        });
    }

    /** Best-effort server sign-out; local session is cleared by caller. */
    public static void signOut(Session s) {
        if (s == null) return;
        IO.execute(() -> {
            try { http("POST", "/auth/v1/logout", s.accessToken, new JSONObject(), false); }
            catch (Exception ignored) {}
        });
    }

    /** Fill userId/email of a deep-link session from GET /auth/v1/user. */
    public static void fetchUser(Session s, Callback<Session> cb) {
        IO.execute(() -> {
            try {
                Resp r = http("GET", "/auth/v1/user", s.accessToken, null, false);
                if (r.code != 200) { cb.onResult(null, errorOf(r)); return; }
                JSONObject user = new JSONObject(r.body);
                s.userId = user.optString("id", null);
                s.email = user.optString("email", null);
                cb.onResult(s, s.userId == null ? "تعذر قراءة المستخدم" : null);
            } catch (Exception e) {
                cb.onResult(null, String.valueOf(e.getMessage()));
            }
        });
    }

    public static String googleAuthorizeUrl() {
        try {
            return HokaConfig.SUPABASE_URL + "/auth/v1/authorize?provider=google&redirect_to=" + enc(HokaConfig.OAUTH_REDIRECT);
        } catch (Exception e) {
            return HokaConfig.SUPABASE_URL + "/auth/v1/authorize?provider=google";
        }
    }

    // ------------------------------------------------------------------- data
    /** Make sure a profiles row exists for the signed-in user (FK target of direct_messages). */
    public static void ensureProfile(Session s, String displayName, Callback<Boolean> cb) {
        IO.execute(() -> {
            try {
                Resp r = http("GET", "/rest/v1/profiles?select=id&id=eq." + enc(s.userId), s.accessToken, null, false);
                if (r.code == 200 && new JSONArray(r.body).length() > 0) { cb.onResult(true, null); return; }
                String name = displayName != null && !displayName.isEmpty() ? displayName
                        : (s.email != null ? s.email.split("@")[0] : "user");
                String username = name.toLowerCase().replaceAll("[^a-z0-9_]", "_");
                if (username.length() < 3) username = username + "_hoka";
                if (username.length() > 30) username = username.substring(0, 30);
                JSONObject row = new JSONObject()
                        .put("id", s.userId)
                        .put("username", username + "_" + s.userId.substring(0, 4))
                        .put("display_name", name);
                if (s.email != null) row.put("email", s.email);
                Resp ins = http("POST", "/rest/v1/profiles", s.accessToken, row, true);
                if (ins.code == 200 || ins.code == 201) { cb.onResult(true, null); return; }
                // A trigger may have created it meanwhile; re-check once.
                Resp r2 = http("GET", "/rest/v1/profiles?select=id&id=eq." + enc(s.userId), s.accessToken, null, false);
                boolean ok = r2.code == 200 && new JSONArray(r2.body).length() > 0;
                cb.onResult(ok, ok ? null : errorOf(ins));
            } catch (Exception e) {
                cb.onResult(false, String.valueOf(e.getMessage()));
            }
        });
    }

    public static void fetchProfiles(Session s, Callback<JSONArray> cb) {
        IO.execute(() -> {
            try {
                Resp r = http("GET", "/rest/v1/profiles?select=id,username,display_name,avatar_url,bio,is_verified,is_premium,last_seen_at,status_text&order=created_at.asc&limit=500", s.accessToken, null, false);
                if (r.code != 200) { cb.onResult(null, errorOf(r)); return; }
                cb.onResult(new JSONArray(r.body), null);
            } catch (Exception e) {
                cb.onResult(null, String.valueOf(e.getMessage()));
            }
        });
    }

    public static void fetchMyMessages(Session s, Callback<JSONArray> cb) {
        IO.execute(() -> {
            try {
                String q = "/rest/v1/direct_messages?select=id,sender_id,receiver_id,body,is_encrypted,created_at,read_at,reply_to_id,reply_snippet,reply_sender_name,edited_at,deleted_at,is_forwarded"
                        + "&or=(sender_id.eq." + enc(s.userId) + ",receiver_id.eq." + enc(s.userId) + ")"
                        + "&order=created_at.desc&limit=500";
                Resp r = http("GET", q, s.accessToken, null, false);
                if (r.code != 200) { cb.onResult(null, errorOf(r)); return; }
                cb.onResult(new JSONArray(r.body), null);
            } catch (Exception e) {
                cb.onResult(null, String.valueOf(e.getMessage()));
            }
        });
    }

    public static void fetchThread(Session s, String peerId, Callback<JSONArray> cb) {
        IO.execute(() -> {
            try {
                String me = enc(s.userId), peer = enc(peerId);
                String q = "/rest/v1/direct_messages?select=id,sender_id,receiver_id,body,is_encrypted,created_at"
                        + "&or=(and(sender_id.eq." + me + ",receiver_id.eq." + peer + "),and(sender_id.eq." + peer + ",receiver_id.eq." + me + "))"
                        + "&order=created_at.asc&limit=300";
                Resp r = http("GET", q, s.accessToken, null, false);
                if (r.code != 200) { cb.onResult(null, errorOf(r)); return; }
                cb.onResult(new JSONArray(r.body), null);
            } catch (Exception e) {
                cb.onResult(null, String.valueOf(e.getMessage()));
            }
        });
    }

    public static void sendMessage(Session s, String peerId, String body, Callback<JSONObject> cb) {
        sendMessage(s, peerId, body, null, cb);
    }

    /** clientId: optional client-generated UUID stored as the row id, so the
     *  original Telegram UI local row and the server row share one identity. */
    public static void sendMessage(Session s, String peerId, String body, String clientId, Callback<JSONObject> cb) {
        sendMessage(s, peerId, body, clientId, null, null, null, cb);
    }

    public static void sendMessage(Session s, String peerId, String body, String clientId,
                                   String replyToId, String replySnippet, String replySender,
                                   Callback<JSONObject> cb) {
        IO.execute(() -> {
            try {
                JSONObject row = new JSONObject()
                        .put("sender_id", s.userId)
                        .put("receiver_id", peerId)
                        .put("body", body)
                        .put("is_encrypted", false);
                if (clientId != null) row.put("id", clientId);
                if (replyToId != null) {
                    row.put("reply_to_id", replyToId);
                    if (replySnippet != null) row.put("reply_snippet", replySnippet);
                    if (replySender != null) row.put("reply_sender_name", replySender);
                }
                Resp r = http("POST", "/rest/v1/direct_messages", s.accessToken, row, true);
                if (r.code != 200 && r.code != 201) { cb.onResult(null, errorOf(r)); return; }
                JSONArray arr = new JSONArray(r.body);
                cb.onResult(arr.length() > 0 ? arr.getJSONObject(0) : new JSONObject(), null);
            } catch (Exception e) {
                cb.onResult(null, String.valueOf(e.getMessage()));
            }
        });
    }

    /** PATCH a direct_messages row (edit/delete/read) on the real server. */
    public static void patchMessage(Session s, String messageUuid, JSONObject fields, Callback<Boolean> cb) {
        IO.execute(() -> {
            try {
                Resp r = http("PATCH", "/rest/v1/direct_messages?id=eq." + enc(messageUuid),
                        s.accessToken, fields, true);
                boolean ok = r.code >= 200 && r.code < 300;
                cb.onResult(ok, ok ? null : errorOf(r));
            } catch (Exception e) {
                cb.onResult(false, String.valueOf(e.getMessage()));
            }
        });
    }

    /** Update own profile row (last_seen_at presence, display_name, bio...). */
    public static void patchProfile(Session s, JSONObject fields, Callback<Boolean> cb) {
        IO.execute(() -> {
            try {
                Resp r = http("PATCH", "/rest/v1/profiles?id=eq." + enc(s.userId),
                        s.accessToken, fields, true);
                boolean ok = r.code >= 200 && r.code < 300;
                cb.onResult(ok, ok ? null : errorOf(r));
            } catch (Exception e) {
                cb.onResult(false, String.valueOf(e.getMessage()));
            }
        });
    }

    /** Mark all incoming messages from a peer as read on the server. */
    public static void markThreadRead(Session s, String peerId, Callback<Boolean> cb) {
        IO.execute(() -> {
            try {
                JSONObject fields = new JSONObject().put("read_at",
                        new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
                                .format(new java.util.Date()));
                String q = "/rest/v1/direct_messages?sender_id=eq." + enc(peerId)
                        + "&receiver_id=eq." + enc(s.userId) + "&read_at=is.null";
                Resp r = http("PATCH", q, s.accessToken, fields, false);
                boolean ok = r.code >= 200 && r.code < 300;
                cb.onResult(ok, ok ? null : errorOf(r));
            } catch (Exception e) {
                cb.onResult(false, String.valueOf(e.getMessage()));
            }
        });
    }

    // ---------------------------------------------------------------- groups
    public static void fetchGroups(Session s, Callback<JSONArray> cb) {
        IO.execute(() -> {
            try {
                Resp r = http("GET", "/rest/v1/groups?select=id,name,description,owner_id,created_at&order=created_at.asc&limit=200",
                        s.accessToken, null, false);
                if (r.code != 200) { cb.onResult(null, errorOf(r)); return; }
                cb.onResult(new JSONArray(r.body), null);
            } catch (Exception e) { cb.onResult(null, String.valueOf(e.getMessage())); }
        });
    }

    public static void fetchGroupMembers(Session s, Callback<JSONArray> cb) {
        IO.execute(() -> {
            try {
                Resp r = http("GET", "/rest/v1/group_members?select=group_id,user_id,role,joined_at&limit=1000",
                        s.accessToken, null, false);
                if (r.code != 200) { cb.onResult(null, errorOf(r)); return; }
                cb.onResult(new JSONArray(r.body), null);
            } catch (Exception e) { cb.onResult(null, String.valueOf(e.getMessage())); }
        });
    }

    public static void fetchGroupMessages(Session s, Callback<JSONArray> cb) {
        IO.execute(() -> {
            try {
                Resp r = http("GET", "/rest/v1/group_messages?select=id,group_id,sender_id,body,created_at,reply_to_id,edited_at,deleted_at&order=created_at.desc&limit=500",
                        s.accessToken, null, false);
                if (r.code != 200) { cb.onResult(null, errorOf(r)); return; }
                cb.onResult(new JSONArray(r.body), null);
            } catch (Exception e) { cb.onResult(null, String.valueOf(e.getMessage())); }
        });
    }

    public static void sendGroupMessage(Session s, String groupId, String body, String clientId,
                                        String replyToId, Callback<JSONObject> cb) {
        IO.execute(() -> {
            try {
                JSONObject row = new JSONObject()
                        .put("group_id", groupId)
                        .put("sender_id", s.userId)
                        .put("body", body);
                if (clientId != null) row.put("id", clientId);
                if (replyToId != null) row.put("reply_to_id", replyToId);
                Resp r = http("POST", "/rest/v1/group_messages", s.accessToken, row, true);
                if (r.code != 200 && r.code != 201) {
                    // v9 RLS fix (Ava 22:57): sender may lack a
                    // group_members row (legacy/owner groups), so the
                    // insert policy rejects. Self-join, then retry once.
                    JSONObject m = new JSONObject()
                            .put("group_id", groupId)
                            .put("user_id", s.userId)
                            .put("role", "member");
                    http("POST", "/rest/v1/group_members", s.accessToken, m, false);
                    r = http("POST", "/rest/v1/group_messages", s.accessToken, row, true);
                }
                if (r.code != 200 && r.code != 201) { cb.onResult(null, errorOf(r)); return; }
                JSONArray arr = new JSONArray(r.body);
                cb.onResult(arr.length() > 0 ? arr.getJSONObject(0) : new JSONObject(), null);
            } catch (Exception e) { cb.onResult(null, String.valueOf(e.getMessage())); }
        });
    }

    public static void createGroup(Session s, String name, String description,
                                   java.util.List<String> memberUuids, Callback<JSONObject> cb) {
        IO.execute(() -> {
            try {
                JSONObject row = new JSONObject()
                        .put("name", name)
                        .put("description", description == null ? "" : description)
                        .put("owner_id", s.userId);
                Resp r = http("POST", "/rest/v1/groups", s.accessToken, row, true);
                if (r.code != 200 && r.code != 201) { cb.onResult(null, errorOf(r)); return; }
                JSONObject group = new JSONArray(r.body).getJSONObject(0);
                String gid = group.optString("id");
                java.util.LinkedHashSet<String> members = new java.util.LinkedHashSet<>();
                members.add(s.userId);
                if (memberUuids != null) members.addAll(memberUuids);
                for (String member : members) {
                    JSONObject m = new JSONObject()
                            .put("group_id", gid)
                            .put("user_id", member)
                            .put("role", member.equals(s.userId) ? "owner" : "member");
                    http("POST", "/rest/v1/group_members", s.accessToken, m, false);
                }
                cb.onResult(group, null);
            } catch (Exception e) { cb.onResult(null, String.valueOf(e.getMessage())); }
        });
    }

    public static void patchGroupMessage(Session s, String messageUuid, JSONObject fields, Callback<Boolean> cb) {
        IO.execute(() -> {
            try {
                Resp r = http("PATCH", "/rest/v1/group_messages?id=eq." + enc(messageUuid),
                        s.accessToken, fields, true);
                boolean ok = r.code >= 200 && r.code < 300;
                cb.onResult(ok, ok ? null : errorOf(r));
            } catch (Exception e) { cb.onResult(false, String.valueOf(e.getMessage())); }
        });
    }

    /** Call a Postgres RPC (stars/gifts/admin) with the user session. */
    public static void rpc(Session s, String fn, JSONObject args,
                           Callback<JSONObject> cb) {
        IO.execute(() -> {
            try {
                Resp r = http("POST", "/rest/v1/rpc/" + fn, s.accessToken,
                        args != null ? args : new JSONObject(), false);
                if (r.code >= 200 && r.code < 300) {
                    JSONObject out = new JSONObject();
                    String body = r.body == null ? "" : r.body.trim();
                    if (body.startsWith("{")) out = new JSONObject(body);
                    else out.put("value", body);
                    cb.onResult(out, null);
                } else {
                    cb.onResult(null, "HTTP " + r.code + " " + r.body);
                }
            } catch (Exception e) {
                cb.onResult(null, String.valueOf(e.getMessage()));
            }
        });
    }

    /** Authenticated table read (catalog, own gifts, announcements). */
    public static void fetchTable(Session s, String path, Callback<JSONArray> cb) {
        IO.execute(() -> {
            try {
                Resp r = http("GET", path, s.accessToken, null, false);
                if (r.code >= 200 && r.code < 300) {
                    cb.onResult(new JSONArray(r.body), null);
                } else {
                    cb.onResult(null, "HTTP " + r.code + " " + r.body);
                }
            } catch (Exception e) {
                cb.onResult(null, String.valueOf(e.getMessage()));
            }
        });
    }
}
