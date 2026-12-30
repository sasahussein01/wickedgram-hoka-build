package org.telegram.messenger.hoka;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.LaunchActivity;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bridges the real hoka-chat Supabase data into the ORIGINAL Telegram UI.
 *
 * No fabricated chat screens: after sign-in the user lands in the original
 * MainTabsActivity / DialogsActivity, opens the original ChatActivity, and
 * sends from its original input field. This class only feeds data:
 *   profiles        -> TLRPC.User rows in MessagesStorage/MessagesController
 *   direct_messages -> TLRPC.Message rows (dialogs are created by storage)
 * Sending is intercepted in SendMessagesHelper and written to Supabase with
 * a client-generated UUID, so the local row and the server row share one
 * derived message id and sync never duplicates it.
 * MTProto stays disabled; no Telegram server is contacted.
 */
public final class HokaBridge {
    private static final String PREFS = "hoka_bridge";
    private static final Map<Long, String> PEER_UUID = new ConcurrentHashMap<>();
    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static boolean polling;
    private static boolean syncing;

    private HokaBridge() {}

    // ------------------------------------------------------------ id mapping
    /** Stable positive Telegram user id for a Supabase profile UUID. */
    public static long userIdFor(String uuid) {
        try {
            UUID u = UUID.fromString(uuid);
            long v = (u.getMostSignificantBits() ^ u.getLeastSignificantBits()) & 0x3FFFFFFFFFFFFFL;
            return v < 1000000L ? v + 1000000L : v;
        } catch (Exception e) {
            return (uuid.hashCode() & 0x3FFFFFFFL) + 1000000L;
        }
    }

    /** Stable positive Telegram message id for a Supabase message UUID. */
    public static int messageIdFor(String uuid) {
        try {
            UUID u = UUID.fromString(uuid);
            int v = (int) ((u.getMostSignificantBits() ^ u.getLeastSignificantBits()) & 0x3FFFFFFFL);
            return v == 0 ? 1 : v;
        } catch (Exception e) {
            int v = uuid.hashCode() & 0x3FFFFFFF;
            return v == 0 ? 1 : v;
        }
    }

    private static void rememberPeer(Context ctx, long telegramId, String uuid) {
        PEER_UUID.put(telegramId, uuid);
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("peer_" + telegramId, uuid).apply();
    }

    private static String peerUuid(Context ctx, long telegramId) {
        String uuid = PEER_UUID.get(telegramId);
        if (uuid == null && ctx != null) {
            uuid = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString("peer_" + telegramId, null);
            if (uuid != null) PEER_UUID.put(telegramId, uuid);
        }
        return uuid;
    }

    // ------------------------------------------------------------- activation
    /**
     * Make the original Telegram UI consider the client activated with the
     * real Hoka user, so LaunchActivity opens MainTabsActivity (original
     * DialogsActivity) instead of the login page.
     */
    public static void activateTelegramUser(Context ctx, HokaApi.Session session, String displayName) {
        if (session == null || session.userId == null) return;
        String name = displayName;
        if (name == null || name.isEmpty()) {
            name = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString("self_name", null);
        }
        if (name == null || name.isEmpty()) {
            name = session.email != null ? session.email.split("@")[0] : "Hoka";
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("self_name", name).apply();
        TLRPC.TL_user self = new TLRPC.TL_user();
        self.id = userIdFor(session.userId);
        self.first_name = name;
        self.self = true;
        self.contact = true;
        self.mutual_contact = true;
        self.phone = "";
        self.status = new TLRPC.TL_userStatusOnline();
        rememberPeer(ctx, self.id, session.userId);
        UserConfig config = UserConfig.getInstance(0);
        TLRPC.User current = config.getCurrentUser();
        if (current == null || current.id != self.id) {
            config.setCurrentUser(self);
            config.saveConfig(false);
            Log.d(HokaApi.TAG, "Original Telegram UI activated for Hoka user " + self.id);
        }
        MessagesController.getInstance(0).putUser(self, true);
    }

    /** Restart into LaunchActivity so the original dialogs page is the root. */
    public static void openOriginalDialogs(Activity activity) {
        Intent i = new Intent(activity, LaunchActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        activity.startActivity(i);
        activity.finish();
    }

    // ------------------------------------------------------------------ sync
    public static void startSync(Context ctx) {
        syncNow(ctx);
        if (polling) return;
        polling = true;
        HANDLER.postDelayed(new Runnable() {
            @Override
            public void run() {
                Context app = ApplicationLoader.applicationContext;
                if (app != null) syncNow(app);
                HANDLER.postDelayed(this, 5000);
            }
        }, 5000);
    }

    public static void syncNow(Context ctx) {
        if (syncing || ctx == null) return;
        HokaApi.Session session = HokaApi.loadSession(ctx);
        if (session == null || session.userId == null) return;
        syncing = true;
        HokaApi.fetchProfiles(session, (profiles, err1) -> {
            if (profiles == null) {
                syncing = false;
                Log.w(HokaApi.TAG, "Hoka sync profiles failed: " + err1);
                return;
            }
            HokaApi.fetchMyMessages(session, (messages, err2) -> {
                syncing = false;
                if (messages == null) {
                    Log.w(HokaApi.TAG, "Hoka sync messages failed: " + err2);
                    return;
                }
                AndroidUtilities.runOnUIThread(() -> applySync(ctx, session, profiles, messages));
            });
        });
    }

    private static TLRPC.TL_user userFromProfile(JSONObject p, boolean self) {
        TLRPC.TL_user user = new TLRPC.TL_user();
        user.id = userIdFor(p.optString("id"));
        String name = p.optString("display_name", "");
        if (name.isEmpty()) name = p.optString("username", "Hoka");
        user.first_name = name;
        String username = p.optString("username", "");
        if (!username.isEmpty()) user.username = username;
        user.self = self;
        user.contact = true;
        user.mutual_contact = true;
        user.phone = "";
        user.status = new TLRPC.TL_userStatusOnline();
        return user;
    }

    private static int parseDate(String iso) {
        if (iso == null || iso.isEmpty()) return (int) (System.currentTimeMillis() / 1000);
        String[] patterns = {
                "yyyy-MM-dd'T'HH:mm:ss.SSSSSSXXX",
                "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
                "yyyy-MM-dd'T'HH:mm:ssXXX",
                "yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'",
                "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
                "yyyy-MM-dd'T'HH:mm:ss'Z'",
        };
        for (String pattern : patterns) {
            try {
                SimpleDateFormat f = new SimpleDateFormat(pattern, Locale.US);
                f.setTimeZone(TimeZone.getTimeZone("UTC"));
                return (int) (f.parse(iso).getTime() / 1000);
            } catch (Exception ignored) {}
        }
        return (int) (System.currentTimeMillis() / 1000);
    }

    private static void applySync(Context ctx, HokaApi.Session session,
                                  JSONArray profiles, JSONArray messages) {
        try {
            ArrayList<TLRPC.User> users = new ArrayList<>();
            Map<String, JSONObject> byUuid = new HashMap<>();
            for (int i = 0; i < profiles.length(); i++) {
                JSONObject p = profiles.optJSONObject(i);
                if (p == null || p.optString("id").isEmpty()) continue;
                byUuid.put(p.optString("id"), p);
                boolean self = session.userId.equals(p.optString("id"));
                TLRPC.TL_user user = userFromProfile(p, self);
                users.add(user);
                rememberPeer(ctx, user.id, p.optString("id"));
                if (self) activateTelegramUser(ctx, session, user.first_name);
            }
            if (!users.isEmpty()) {
                MessagesStorage.getInstance(0).putUsersAndChats(users, new ArrayList<>(), true, true);
                MessagesController.getInstance(0).putUsers(users, false);
            }

            ArrayList<TLRPC.Message> rows = new ArrayList<>();
            Map<Long, ArrayList<MessageObject>> byDialog = new HashMap<>();
            long selfId = userIdFor(session.userId);
            for (int i = 0; i < messages.length(); i++) {
                JSONObject m = messages.optJSONObject(i);
                if (m == null) continue;
                String sender = m.optString("sender_id");
                String receiver = m.optString("receiver_id");
                boolean out = session.userId.equals(sender);
                String peerUuid = out ? receiver : sender;
                if (peerUuid == null || peerUuid.isEmpty()) continue;
                long peerId = userIdFor(peerUuid);
                rememberPeer(ctx, peerId, peerUuid);
                TLRPC.TL_message msg = new TLRPC.TL_message();
                msg.id = messageIdFor(m.optString("id"));
                msg.date = parseDate(m.optString("created_at"));
                msg.out = out;
                msg.unread = false;
                msg.message = m.optString("body", "");
                TLRPC.TL_peerUser peer = new TLRPC.TL_peerUser();
                peer.user_id = peerId;
                msg.peer_id = peer;
                TLRPC.TL_peerUser from = new TLRPC.TL_peerUser();
                from.user_id = out ? selfId : peerId;
                msg.from_id = from;
                rows.add(msg);
                byDialog.computeIfAbsent(peerId, k -> new ArrayList<>())
                        .add(new MessageObject(0, msg, false, false));
            }
            if (!rows.isEmpty()) {
                MessagesStorage.getInstance(0).putMessages(rows, false, true, false, 0, 0, 0);
                for (Map.Entry<Long, ArrayList<MessageObject>> e : byDialog.entrySet()) {
                    MessagesController.getInstance(0)
                            .updateInterfaceWithMessages(e.getKey(), e.getValue(), 0);
                }
            }
            NotificationCenter.getInstance(0)
                    .postNotificationName(NotificationCenter.dialogsNeedReload);
            Log.d(HokaApi.TAG, "Hoka sync applied: " + users.size() + " profiles, "
                    + rows.size() + " messages into original Telegram storage");
        } catch (Exception e) {
            Log.w(HokaApi.TAG, "Hoka sync apply failed", e);
        }
    }

    // ------------------------------------------------------------------ send
    /**
     * Called from SendMessagesHelper (original ChatActivity input field).
     * Text messages go to Supabase; the local row appears immediately in the
     * original chat UI with the same derived id the server row will have.
     */
    public static void sendFromOriginalChat(long peer, String text) {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) return;
        if (text == null || text.trim().isEmpty()) {
            Toast.makeText(ctx, "الوسائط غير مدعومة بعد على خادم Hoka — النص فقط حاليًا",
                    Toast.LENGTH_LONG).show();
            Log.w(HokaApi.TAG, "Hoka send blocked: non-text message not supported yet");
            return;
        }
        HokaApi.Session session = HokaApi.loadSession(ctx);
        String peerUuid = peerUuid(ctx, peer);
        if (session == null || peerUuid == null) {
            Toast.makeText(ctx, "تعذر الإرسال: الجلسة أو المحادثة غير معروفة",
                    Toast.LENGTH_LONG).show();
            Log.w(HokaApi.TAG, "Hoka send blocked: session=" + (session != null)
                    + " peerKnown=" + (peerUuid != null));
            return;
        }
        String clientId = UUID.randomUUID().toString();
        TLRPC.TL_message msg = new TLRPC.TL_message();
        msg.id = messageIdFor(clientId);
        msg.date = (int) (System.currentTimeMillis() / 1000);
        msg.out = true;
        msg.unread = false;
        msg.message = text;
        TLRPC.TL_peerUser peerPeer = new TLRPC.TL_peerUser();
        peerPeer.user_id = peer;
        msg.peer_id = peerPeer;
        TLRPC.TL_peerUser from = new TLRPC.TL_peerUser();
        from.user_id = userIdFor(session.userId);
        msg.from_id = from;
        ArrayList<TLRPC.Message> rows = new ArrayList<>();
        rows.add(msg);
        MessagesStorage.getInstance(0).putMessages(rows, false, true, false, 0, 0, 0);
        ArrayList<MessageObject> objects = new ArrayList<>();
        objects.add(new MessageObject(0, msg, false, false));
        MessagesController.getInstance(0).updateInterfaceWithMessages(peer, objects, 0);
        NotificationCenter.getInstance(0)
                .postNotificationName(NotificationCenter.dialogsNeedReload);
        HokaApi.sendMessage(session, peerUuid, text, clientId, (row, err) ->
                AndroidUtilities.runOnUIThread(() -> {
                    if (row != null) {
                        Log.d(HokaApi.TAG, "Hoka message sent to Supabase from original ChatActivity");
                    } else {
                        Toast.makeText(ctx, "فشل إرسال الرسالة إلى خادم Hoka: " + err,
                                Toast.LENGTH_LONG).show();
                        Log.w(HokaApi.TAG, "Hoka send failed: " + err);
                    }
                }));
    }
}
