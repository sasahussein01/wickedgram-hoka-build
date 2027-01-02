package org.telegram.messenger.hoka;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;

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
    private static String reactionsPrefs() {
        int acc = UserConfig.selectedAccount;
        return acc == 0 ? "hoka_reactions" : "hoka_reactions_" + acc;
    }
    private static String prefsName() {
        int acc = UserConfig.selectedAccount;
        return acc == 0 ? "hoka_bridge" : "hoka_bridge_" + acc;
    }
    private static final Map<Long, String> PEER_UUID = new ConcurrentHashMap<>();
    private static final Map<Integer, String> MESSAGE_UUID = new ConcurrentHashMap<>();
    private static final Map<Long, String> GROUP_UUID = new ConcurrentHashMap<>();
    private static final java.util.Set<String> SEEN_INCOMING =
            java.util.Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static boolean firstSyncDone;
    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static boolean polling;
    private static boolean syncing;
    // Telegram connection-state values shown by the original dialogs header:
    // 1 = connecting, 2 = waiting for network, 3 = connected.
    private static volatile int connectionState = 2;
    private static volatile int syncFailures = 0;
    private static volatile long lastSyncOkMs = 0;
    private static boolean networkCallbackRegistered = false;
    // v9 perf: signatures of rows already applied, so the 4s poll does not
    // re-decode/re-store/re-render the whole history on the UI thread.
    private static final Map<String, Integer> APPLIED_SIG = new ConcurrentHashMap<>();
    private static volatile int profilesSig = 0;
    private static volatile long lastPresenceMs = 0;
    private static volatile long lastStarsMs = 0;
    private static final java.util.concurrent.ExecutorService APPLY_IO =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    /** Supabase uuid for a Telegram peer id (users), or null. */
    public static String uuidForPeer(long peer) {
        Context ctx = ApplicationLoader.applicationContext;
        return ctx == null ? null : peerUuid(ctx, peer);
    }

    public static int getConnectionState() { return connectionState; }

    private static void setConnectionState(int state) {
        if (connectionState == state) return;
        connectionState = state;
        Log.d(HokaApi.TAG, "Hoka connection state -> " + state);
        AndroidUtilities.runOnUIThread(() -> {
            try {
                NotificationCenter.getInstance(UserConfig.selectedAccount)
                        .postNotificationName(NotificationCenter.didUpdateConnectionState);
            } catch (Exception ignored) {}
        });
    }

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
        ctx.getSharedPreferences(prefsName(), Context.MODE_PRIVATE).edit()
                .putString("peer_" + telegramId, uuid).apply();
    }

    public static long chatIdFor(String groupUuid) {
        return userIdFor(groupUuid);
    }

    private static void rememberGroup(Context ctx, long chatId, String uuid) {
        GROUP_UUID.put(chatId, uuid);
        ctx.getSharedPreferences(prefsName(), Context.MODE_PRIVATE).edit()
                .putString("group_" + chatId, uuid).apply();
    }

    private static String groupUuid(Context ctx, long chatId) {
        String uuid = GROUP_UUID.get(chatId);
        if (uuid == null && ctx != null) {
            uuid = ctx.getSharedPreferences(prefsName(), Context.MODE_PRIVATE)
                    .getString("group_" + chatId, null);
            if (uuid != null) GROUP_UUID.put(chatId, uuid);
        }
        return uuid;
    }

    private static void rememberMessage(Context ctx, int telegramId, String uuid) {
        MESSAGE_UUID.put(telegramId, uuid);
        ctx.getSharedPreferences(prefsName(), Context.MODE_PRIVATE).edit()
                .putString("msg_" + telegramId, uuid).apply();
    }

    private static String messageUuid(Context ctx, int telegramId) {
        String uuid = MESSAGE_UUID.get(telegramId);
        if (uuid == null && ctx != null) {
            uuid = ctx.getSharedPreferences(prefsName(), Context.MODE_PRIVATE)
                    .getString("msg_" + telegramId, null);
            if (uuid != null) MESSAGE_UUID.put(telegramId, uuid);
        }
        return uuid;
    }

    private static String peerUuid(Context ctx, long telegramId) {
        String uuid = PEER_UUID.get(telegramId);
        if (uuid == null && ctx != null) {
            uuid = ctx.getSharedPreferences(prefsName(), Context.MODE_PRIVATE)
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
        activateTelegramUser(ctx, session, displayName, UserConfig.selectedAccount);
    }

    /** Activate a specific account slot (multi-account add/switch). */
    public static void activateTelegramUser(Context ctx, HokaApi.Session session,
                                            String displayName, int account) {
        if (session == null || session.userId == null) return;
        String name = displayName;
        String prefs = account == 0 ? "hoka_session" : "hoka_session_" + account;
        if (name == null || name.isEmpty()) {
            name = ctx.getSharedPreferences(prefs, Context.MODE_PRIVATE)
                    .getString("self_name", null);
        }
        if (name == null || name.isEmpty()) {
            name = session.email != null ? session.email.split("@")[0] : "Hoka";
        }
        ctx.getSharedPreferences(prefs, Context.MODE_PRIVATE).edit()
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
        UserConfig config = UserConfig.getInstance(account);
        TLRPC.User current = config.getCurrentUser();
        if (current == null || current.id != self.id) {
            config.setCurrentUser(self);
            config.saveConfig(false);
            Log.d(HokaApi.TAG, "Original Telegram UI activated for Hoka user "
                    + self.id + " account=" + account);
        }
        MessagesController.getInstance(account).putUser(self, true);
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
        // Prewarm gift catalog + emoji packs off the UI thread so opening
        // gifts/panel never blocks (ANR fix).
        // Delayed prewarm: building packs/catalog at launch competed
        // with first frames (Ava ANR 91% CPU). Panel/gifts build async
        // on demand anyway; this just warms caches after settle.
        HANDLER.postDelayed(() -> {
            HokaGiftCatalog.prewarm();
            new Thread(HokaStickers::ensureEmojiPacksBuilt, "hoka-prewarm").start();
        }, 15000);
        registerNetworkCallback(ctx);
        syncNow(ctx);
        if (polling) return;
        polling = true;
        HANDLER.postDelayed(new Runnable() {
            @Override
            public void run() {
                Context app = ApplicationLoader.applicationContext;
                if (app != null) syncNow(app);
                // Fast while healthy, exponential backoff while failing so a
                // dead connection neither hammers the server nor stalls.
                long delay = syncFailures == 0 ? 4000
                        : Math.min(60_000L, 4000L << Math.min(syncFailures, 4));
                HANDLER.postDelayed(this, delay);
            }
        }, 4000);
    }

    /** Reconnect immediately when Android reports a network coming back. */
    private static void registerNetworkCallback(Context ctx) {
        if (networkCallbackRegistered || ctx == null) return;
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return;
            cm.registerDefaultNetworkCallback(new android.net.ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(android.net.Network network) {
                    Log.d(HokaApi.TAG, "Network available, Hoka reconnect sync");
                    syncFailures = 0;
                    Context app = ApplicationLoader.applicationContext;
                    if (app != null) syncNow(app);
                }
                @Override public void onLost(android.net.Network network) {
                    setConnectionState(2);
                }
            });
            networkCallbackRegistered = true;
        } catch (Exception e) {
            Log.w(HokaApi.TAG, "Network callback registration failed", e);
        }
    }

    private static void syncFailed(String where, String err) {
        syncing = false;
        syncFailures++;
        setConnectionState(2);
        Log.w(HokaApi.TAG, "Hoka sync " + where + " failed (#" + syncFailures + "): " + err);
    }

    public static void syncNow(Context ctx) {
        if (syncing || ctx == null) return;
        syncing = true;
        // Refresh the Supabase access token before it expires; v7 let it die
        // after ~1h and then every poll failed silently forever.
        HokaApi.ensureFreshSession(ctx, (session, sessionErr) -> {
            if (session == null) { syncFailed("session", sessionErr); return; }
            if (connectionState != 3) setConnectionState(1);
            HokaApi.fetchProfiles(session, (profiles, err1) -> {
                if (profiles == null) { syncFailed("profiles", err1); return; }
                HokaApi.fetchMyMessages(session, (messages, err2) -> {
                    if (messages == null) { syncFailed("messages", err2); return; }
                    HokaApi.fetchGroups(session, (groups, err3) ->
                        HokaApi.fetchGroupMembers(session, (members, err4) ->
                            HokaApi.fetchGroupMessages(session, (groupMessages, err5) -> {
                                syncing = false;
                                syncFailures = 0;
                                lastSyncOkMs = System.currentTimeMillis();
                                setConnectionState(3);
                                long nowMs = System.currentTimeMillis();
                                if (nowMs - lastStarsMs > 60_000L) {
                                    lastStarsMs = nowMs;
                                    HokaStars.refreshState(null);
                                    showNewAnnouncements(ctx);
                                }
                                // v9: decode/store off the UI thread; only
                                // interface notifications hop back to UI.
                                APPLY_IO.execute(() -> {
                                    applySync(ctx, session, profiles, messages);
                                    applyGroupSync(ctx, session, profiles,
                                            groups != null ? groups : new JSONArray(),
                                            members != null ? members : new JSONArray(),
                                            groupMessages != null ? groupMessages : new JSONArray());
                                });
                            })));
                });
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
        user.verified = p.optBoolean("is_verified", false);
        user.premium = p.optBoolean("is_premium", false);
        // Premium emoji beside the name + collectible profile background,
        // stored on the Hoka profile (status_text) so everyone sees it.
        user.emoji_status = emojiStatusFromProfile(p.optString("status_text", ""));
        int lastSeen = parseDate(p.optString("last_seen_at", ""));
        if (self || System.currentTimeMillis() / 1000 - lastSeen < 300) {
            user.status = new TLRPC.TL_userStatusOnline();
        } else {
            TLRPC.TL_userStatusOffline offline = new TLRPC.TL_userStatusOffline();
            offline.expires = lastSeen;
            user.status = offline;
        }
        return user;
    }

    /** Parse hoka1:emoji:<docId> / hoka1:collectible:... from status_text. */
    public static TLRPC.EmojiStatus emojiStatusFromProfile(String statusText) {
        try {
            if (statusText == null || !statusText.startsWith("hoka1:")) {
                return new TLRPC.TL_emojiStatusEmpty();
            }
            String[] parts = statusText.split(":", 9);
            if ("emoji".equals(parts[1]) && parts.length >= 3) {
                TLRPC.TL_emojiStatus status = new TLRPC.TL_emojiStatus();
                status.document_id = Long.parseLong(parts[2]);
                return status;
            }
            if ("collectible".equals(parts[1]) && parts.length >= 8) {
                TLRPC.TL_emojiStatusCollectible status =
                        new TLRPC.TL_emojiStatusCollectible();
                status.collectible_id = Long.parseLong(parts[2]);
                status.document_id = Long.parseLong(parts[3]);
                status.pattern_document_id = status.document_id;
                status.center_color = (int) Long.parseLong(parts[4]);
                status.edge_color = (int) Long.parseLong(parts[5]);
                status.pattern_color = (int) Long.parseLong(parts[6]);
                status.text_color = (int) Long.parseLong(parts[7]);
                status.title = parts.length >= 9 ? parts[8] : "";
                return status;
            }
        } catch (Exception ignored) {}
        return new TLRPC.TL_emojiStatusEmpty();
    }

    /** Persist emoji status / collectible background to the Hoka profile. */
    public static void saveEmojiStatus(TLRPC.EmojiStatus status) {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) return;
        String encoded = "";
        if (status instanceof TLRPC.TL_emojiStatusCollectible) {
            TLRPC.TL_emojiStatusCollectible c = (TLRPC.TL_emojiStatusCollectible) status;
            encoded = "hoka1:collectible:" + c.collectible_id + ":" + c.document_id
                    + ":" + c.center_color + ":" + c.edge_color + ":"
                    + c.pattern_color + ":" + c.text_color + ":"
                    + (c.title == null ? "" : c.title.replace(":", " "));
        } else if (status instanceof TLRPC.TL_emojiStatus) {
            encoded = "hoka1:emoji:" + ((TLRPC.TL_emojiStatus) status).document_id;
        }
        final String value = encoded;
        HokaApi.ensureFreshSession(ctx, (session, err) -> {
            if (session == null) return;
            try {
                HokaApi.patchProfile(session,
                        new JSONObject().put("status_text", value),
                        (ok, perr) -> Log.d(HokaApi.TAG,
                                "Emoji status saved to profile: " + ok + " " + value));
            } catch (Exception ignored) {}
        });
    }

    /** Username availability on the Hoka server (original check UI). */
    public static void checkUsernameAvailable(String username,
                                              java.util.function.Consumer<Boolean> done) {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) { done.accept(false); return; }
        HokaApi.ensureFreshSession(ctx, (session, err) -> {
            if (session == null) { done.accept(false); return; }
            HokaApi.fetchProfiles(session, (profiles, ferr) -> {
                boolean available = true;
                if (profiles != null) {
                    for (int i = 0; i < profiles.length(); i++) {
                        JSONObject p = profiles.optJSONObject(i);
                        if (p != null && username.equalsIgnoreCase(p.optString("username", ""))
                                && !session.userId.equals(p.optString("id"))) {
                            available = false;
                            break;
                        }
                    }
                }
                final boolean result = available;
                AndroidUtilities.runOnUIThread(() -> done.accept(result));
            });
        });
    }

    /** Save username to the Hoka profile; visible/searchable for everyone. */
    public static void updateUsername(String username,
                                      java.util.function.Consumer<Boolean> done) {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) { done.accept(false); return; }
        HokaApi.ensureFreshSession(ctx, (session, err) -> {
            if (session == null) {
                AndroidUtilities.runOnUIThread(() -> done.accept(false));
                return;
            }
            try {
                HokaApi.patchProfile(session,
                        new JSONObject().put("username", username),
                        (ok, perr) -> AndroidUtilities.runOnUIThread(() -> {
                            if (Boolean.TRUE.equals(ok)) {
                                try {
                                    TLRPC.User me = UserConfig.getInstance(
                                            UserConfig.selectedAccount).getCurrentUser();
                                    if (me != null) {
                                        me.username = username;
                                        MessagesController.getInstance(
                                                UserConfig.selectedAccount).putUser(me, true);
                                    }
                                    NotificationCenter.getInstance(
                                            UserConfig.selectedAccount).postNotificationName(
                                            NotificationCenter.updateInterfaces,
                                            org.telegram.messenger.MessagesController.UPDATE_MASK_NAME);
                                } catch (Exception ignored) {}
                                syncNow(ctx);
                            } else {
                                Toast.makeText(ctx, "تعذر حفظ اسم المستخدم: " + perr,
                                        Toast.LENGTH_LONG).show();
                            }
                            done.accept(Boolean.TRUE.equals(ok));
                        }));
            } catch (Exception e) {
                AndroidUtilities.runOnUIThread(() -> done.accept(false));
            }
        });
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
            int pSig = profiles.toString().hashCode();
            boolean profilesChanged = pSig != profilesSig;
            profilesSig = pSig;
            if (!users.isEmpty() && profilesChanged) {
                MessagesStorage.getInstance(UserConfig.selectedAccount).putUsersAndChats(users, new ArrayList<>(), true, true);
                MessagesController.getInstance(UserConfig.selectedAccount).putUsers(users, false);
                // Original Contacts tab / new-message search: every real
                // Hoka profile is a contact in the original UI.
                try {
                    org.telegram.messenger.ContactsController contacts =
                            org.telegram.messenger.ContactsController.getInstance(UserConfig.selectedAccount);
                    for (TLRPC.User u : users) {
                        if (u.self) continue;
                        TLRPC.TL_contact contact = new TLRPC.TL_contact();
                        contact.user_id = u.id;
                        contact.mutual = true;
                        contacts.contactsDict.put(u.id, contact);
                    }
                    NotificationCenter.getInstance(UserConfig.selectedAccount)
                            .postNotificationName(NotificationCenter.contactsDidLoad);
                } catch (Exception e) {
                    Log.w(HokaApi.TAG, "contacts seeding failed", e);
                }
            }
            // Presence heartbeat (throttled: was a PATCH every 4s poll).
            try {
                if (System.currentTimeMillis() - lastPresenceMs < 60_000L) {
                    throw new Exception("presence throttled");
                }
                lastPresenceMs = System.currentTimeMillis();
                SimpleDateFormat presenceFmt =
                        new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
                presenceFmt.setTimeZone(TimeZone.getTimeZone("UTC"));
                JSONObject presence = new JSONObject().put("last_seen_at",
                        presenceFmt.format(new java.util.Date()));
                HokaApi.patchProfile(session, presence, (ok, err) -> {});
            } catch (Exception ignored) {}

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
                if (!m.isNull("deleted_at") && !m.optString("deleted_at").isEmpty()) continue;
                String sigKey = "d:" + m.optString("id");
                int sig = (m.optString("body", "") + "|" + m.optString("read_at", "")
                        + "|" + m.optString("edited_at", "")).hashCode();
                if (Integer.valueOf(sig).equals(APPLIED_SIG.get(sigKey))) continue;
                APPLIED_SIG.put(sigKey, sig);
                long peerId = userIdFor(peerUuid);
                rememberPeer(ctx, peerId, peerUuid);
                TLRPC.TL_message msg = new TLRPC.TL_message();
                msg.id = messageIdFor(m.optString("id"));
                msg.dialog_id = peerId;
                msg.date = parseDate(m.optString("created_at"));
                msg.out = out;
                msg.unread = !out && (m.isNull("read_at") || m.optString("read_at").isEmpty());
                msg.message = m.optString("body", "");
                decodeMedia(ctx, msg);
                applyLocalReactions(ctx, msg);
                if (!m.isNull("edited_at") && !m.optString("edited_at").isEmpty()) {
                    msg.edit_date = parseDate(m.optString("edited_at"));
                }
                String replyTo = m.optString("reply_to_id", "");
                if (!replyTo.isEmpty() && !"null".equals(replyTo)) {
                    TLRPC.TL_messageReplyHeader header = new TLRPC.TL_messageReplyHeader();
                    header.reply_to_msg_id = messageIdFor(replyTo);
                    msg.reply_to = header;
                }
                rememberMessage(ctx, msg.id, m.optString("id"));
                if (!out && firstSyncDone && SEEN_INCOMING.add(m.optString("id"))) {
                    notifyIncoming(ctx, byUuid.get(peerUuid),
                            msg.message != null && msg.message.startsWith(MEDIA_PREFIX)
                                    ? "ملصق أو وسائط جديدة" : msg.message);
                } else if (!out) {
                    SEEN_INCOMING.add(m.optString("id"));
                }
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
                MessagesStorage.getInstance(UserConfig.selectedAccount).putMessages(rows, false, true, false, 0, 0, 0);
                for (Map.Entry<Long, ArrayList<MessageObject>> e : byDialog.entrySet()) {
                    MessagesController.getInstance(UserConfig.selectedAccount)
                            .updateInterfaceWithMessages(e.getKey(), e.getValue(), 0);
                }
            }
            boolean first = !firstSyncDone;
            firstSyncDone = true;
            if (first || profilesChanged || !rows.isEmpty()) {
                AndroidUtilities.runOnUIThread(() -> {
                    MessagesController.getInstance(UserConfig.selectedAccount)
                            .loadDialogs(0, 0, 100, true);
                    NotificationCenter.getInstance(UserConfig.selectedAccount)
                            .postNotificationName(NotificationCenter.dialogsNeedReload);
                });
            }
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
        sendFromOriginalChat(peer, text, null);
    }

    public static void sendFromOriginalChat(long peer, String text, MessageObject replyTo) {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) return;
        if (text == null || text.trim().isEmpty()) {
            Toast.makeText(ctx, "الوسائط غير مدعومة بعد على خادم Hoka — النص فقط حاليًا",
                    Toast.LENGTH_LONG).show();
            Log.w(HokaApi.TAG, "Hoka send blocked: non-text message not supported yet");
            return;
        }
        HokaApi.Session session = HokaApi.loadSession(ctx);
        boolean isGroup = peer < 0;
        String peerUuid = isGroup ? groupUuid(ctx, -peer) : peerUuid(ctx, peer);
        if (session == null || peerUuid == null) {
            Toast.makeText(ctx, "تعذر الإرسال: الجلسة أو المحادثة غير معروفة",
                    Toast.LENGTH_LONG).show();
            Log.w(HokaApi.TAG, "Hoka send blocked: session=" + (session != null)
                    + " peerKnown=" + (peerUuid != null));
            return;
        }
        String clientId = UUID.randomUUID().toString();
        rememberMessage(ctx, messageIdFor(clientId), clientId);
        String replyUuid = null, replySnippet = null, replySender = null;
        if (replyTo != null && replyTo.messageOwner != null) {
            replyUuid = messageUuid(ctx, replyTo.messageOwner.id);
            replySnippet = replyTo.messageOwner.message;
            if (replySnippet != null && replySnippet.length() > 120) {
                replySnippet = replySnippet.substring(0, 120);
            }
        }
        TLRPC.TL_message msg = new TLRPC.TL_message();
        msg.id = messageIdFor(clientId);
        msg.dialog_id = peer;
        msg.date = (int) (System.currentTimeMillis() / 1000);
        msg.out = true;
        msg.unread = false;
        msg.message = text;
        if (text.startsWith(MEDIA_PREFIX)) decodeMedia(ctx, msg);
        applyLocalReactions(ctx, msg);
        if (replyTo != null && replyTo.messageOwner != null) {
            TLRPC.TL_messageReplyHeader header = new TLRPC.TL_messageReplyHeader();
            header.reply_to_msg_id = replyTo.messageOwner.id;
            msg.reply_to = header;
        }
        if (isGroup) {
            TLRPC.TL_peerChat peerChat = new TLRPC.TL_peerChat();
            peerChat.chat_id = -peer;
            msg.peer_id = peerChat;
        } else {
            TLRPC.TL_peerUser peerPeer = new TLRPC.TL_peerUser();
            peerPeer.user_id = peer;
            msg.peer_id = peerPeer;
        }
        TLRPC.TL_peerUser from = new TLRPC.TL_peerUser();
        from.user_id = userIdFor(session.userId);
        msg.from_id = from;
        ArrayList<TLRPC.Message> rows = new ArrayList<>();
        rows.add(msg);
        MessagesStorage.getInstance(UserConfig.selectedAccount).putMessages(rows, false, true, false, 0, 0, 0);
        ArrayList<MessageObject> objects = new ArrayList<>();
        objects.add(new MessageObject(0, msg, false, false));
        MessagesController.getInstance(UserConfig.selectedAccount).updateInterfaceWithMessages(peer, objects, 0);
        NotificationCenter.getInstance(UserConfig.selectedAccount)
                .postNotificationName(NotificationCenter.dialogsNeedReload);
        if (isGroup) {
            HokaApi.sendGroupMessage(session, peerUuid, text, clientId, replyUuid, (row, err) ->
                AndroidUtilities.runOnUIThread(() -> {
                    if (row != null) {
                        Log.d(HokaApi.TAG, "Hoka group message sent to Supabase from original ChatActivity");
                    } else {
                        Toast.makeText(ctx, "فشل إرسال رسالة المجموعة إلى خادم Hoka: " + err,
                                Toast.LENGTH_LONG).show();
                    }
                }));
            return;
        }
        HokaApi.sendMessage(session, peerUuid, text, clientId, replyUuid, replySnippet, replySender, (row, err) ->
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

    /** Edit from the original ChatActivity -> PATCH direct_messages. */
    public static void editFromOriginalChat(MessageObject messageObject) {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null || messageObject == null || messageObject.messageOwner == null) return;
        String newText = messageObject.editingMessage != null ? messageObject.editingMessage.toString() : null;
        if (newText == null || newText.trim().isEmpty()) return;
        HokaApi.Session session = HokaApi.loadSession(ctx);
        String uuid = messageUuid(ctx, messageObject.messageOwner.id);
        messageObject.messageOwner.message = newText;
        messageObject.messageOwner.edit_date = (int) (System.currentTimeMillis() / 1000);
        ArrayList<TLRPC.Message> rows = new ArrayList<>();
        rows.add(messageObject.messageOwner);
        MessagesStorage.getInstance(UserConfig.selectedAccount).putMessages(rows, false, true, false, 0, 0, 0);
        ArrayList<MessageObject> objects = new ArrayList<>();
        objects.add(messageObject);
        MessagesController.getInstance(UserConfig.selectedAccount).updateInterfaceWithMessages(
                messageObject.getDialogId(), objects, 0);
        if (session == null || uuid == null) {
            Log.w(HokaApi.TAG, "Hoka edit local only: session/uuid missing");
            return;
        }
        try {
            JSONObject fields = new JSONObject()
                    .put("body", newText)
                    .put("edited_at", new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
                            .format(new java.util.Date()));
            HokaApi.patchMessage(session, uuid, fields, (ok, err) -> {
                    Log.d(HokaApi.TAG, "Hoka edit on server: " + ok + (ok ? "" : " " + err));
                    if (!ok) HokaApi.patchGroupMessage(session, uuid, fields, (ok2, err2) ->
                            Log.d(HokaApi.TAG, "Hoka group edit on server: " + ok2));
            });
        } catch (Exception e) {
            Log.w(HokaApi.TAG, "Hoka edit failed", e);
        }
    }

    /** Delete from the original UI -> soft-delete on the server. */
    public static void deleteFromOriginalChat(ArrayList<Integer> messageIds, long dialogId) {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null || messageIds == null) return;
        HokaApi.Session session = HokaApi.loadSession(ctx);
        if (session == null) return;
        for (Integer id : messageIds) {
            String uuid = messageUuid(ctx, id);
            if (uuid == null) continue;
            try {
                JSONObject fields = new JSONObject().put("deleted_at",
                        new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
                                .format(new java.util.Date()));
                HokaApi.patchMessage(session, uuid, fields, (ok, err) -> {
                        Log.d(HokaApi.TAG, "Hoka delete on server: " + ok + (ok ? "" : " " + err));
                        if (!ok) HokaApi.patchGroupMessage(session, uuid, fields, (ok2, err2) ->
                                Log.d(HokaApi.TAG, "Hoka group delete on server: " + ok2));
                });
            } catch (Exception e) {
                Log.w(HokaApi.TAG, "Hoka delete failed", e);
            }
        }
    }

    /** Opening a chat in the original UI marks the thread read on the server. */
    public static void markThreadRead(long peer) {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null || peer <= 0) return;
        HokaApi.Session session = HokaApi.loadSession(ctx);
        String peerUuid = peerUuid(ctx, peer);
        if (session == null || peerUuid == null) return;
        HokaApi.markThreadRead(session, peerUuid, (ok, err) ->
                Log.d(HokaApi.TAG, "Hoka mark read: " + ok));
    }

    private static void notifyIncoming(Context ctx, JSONObject peerProfile, String body) {
        try {
            String name = peerProfile != null ? peerProfile.optString("display_name", "Hoka") : "Hoka";
            android.app.NotificationManager nm =
                    (android.app.NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            String channelId = "hoka_messages";
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                android.app.NotificationChannel channel = new android.app.NotificationChannel(
                        channelId, "رسائل Hoka", android.app.NotificationManager.IMPORTANCE_HIGH);
                nm.createNotificationChannel(channel);
            }
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(ctx, 0,
                    new Intent(ctx, LaunchActivity.class),
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT
                            | android.app.PendingIntent.FLAG_IMMUTABLE);
            android.app.Notification notification =
                    new android.app.Notification.Builder(ctx, channelId)
                            .setSmallIcon(android.R.drawable.sym_action_chat)
                            .setContentTitle(name)
                            .setContentText(body)
                            .setContentIntent(pi)
                            .setAutoCancel(true)
                            .build();
            nm.notify((int) (System.currentTimeMillis() % 100000), notification);
            Log.d(HokaApi.TAG, "Hoka local notification for incoming message");
        } catch (Exception e) {
            Log.w(HokaApi.TAG, "Hoka notification failed", e);
        }
    }

    // ---------------------------------------------------------------- groups
    private static void applyGroupSync(Context ctx, HokaApi.Session session, JSONArray profiles,
                                       JSONArray groups, JSONArray members, JSONArray groupMessages) {
        try {
            Map<String, Integer> memberCounts = new HashMap<>();
            java.util.Set<String> myGroups = new java.util.HashSet<>();
            for (int i = 0; i < members.length(); i++) {
                JSONObject m = members.optJSONObject(i);
                if (m == null) continue;
                memberCounts.merge(m.optString("group_id"), 1, Integer::sum);
                if (session.userId.equals(m.optString("user_id"))) {
                    myGroups.add(m.optString("group_id"));
                }
            }
            ArrayList<TLRPC.Chat> chats = new ArrayList<>();
            for (int i = 0; i < groups.length(); i++) {
                JSONObject g = groups.optJSONObject(i);
                if (g == null) continue;
                String gid = g.optString("id");
                boolean mine = myGroups.contains(gid)
                        || session.userId.equals(g.optString("owner_id"));
                if (!mine) continue;
                TLRPC.TL_chat chat = new TLRPC.TL_chat();
                chat.id = chatIdFor(gid);
                chat.title = g.optString("name", "مجموعة Hoka");
                chat.date = parseDate(g.optString("created_at", ""));
                chat.creator = session.userId.equals(g.optString("owner_id"));
                chat.participants_count = memberCounts.getOrDefault(gid, 1);
                chat.photo = new TLRPC.TL_chatPhotoEmpty();
                chats.add(chat);
                rememberGroup(ctx, chat.id, gid);
            }
            if (!chats.isEmpty()) {
                MessagesStorage.getInstance(UserConfig.selectedAccount).putUsersAndChats(new ArrayList<>(), chats, true, true);
                MessagesController.getInstance(UserConfig.selectedAccount).putChats(chats, false);
            }
            ArrayList<TLRPC.Message> rows = new ArrayList<>();
            Map<Long, ArrayList<MessageObject>> byDialog = new HashMap<>();
            long selfId = userIdFor(session.userId);
            for (int i = 0; i < groupMessages.length(); i++) {
                JSONObject m = groupMessages.optJSONObject(i);
                if (m == null) continue;
                String gid = m.optString("group_id");
                if (!myGroups.contains(gid)) continue;
                if (!m.isNull("deleted_at") && !m.optString("deleted_at").isEmpty()) continue;
                String gSigKey = "g:" + m.optString("id");
                int gSig = (m.optString("body", "") + "|"
                        + m.optString("edited_at", "")).hashCode();
                if (Integer.valueOf(gSig).equals(APPLIED_SIG.get(gSigKey))) continue;
                APPLIED_SIG.put(gSigKey, gSig);
                long chatId = chatIdFor(gid);
                rememberGroup(ctx, chatId, gid);
                boolean out = session.userId.equals(m.optString("sender_id"));
                TLRPC.TL_message msg = new TLRPC.TL_message();
                msg.id = messageIdFor(m.optString("id"));
                msg.dialog_id = -chatId;
                msg.date = parseDate(m.optString("created_at", ""));
                msg.out = out;
                msg.unread = false;
                msg.message = m.optString("body", "");
                decodeMedia(ctx, msg);
                applyLocalReactions(ctx, msg);
                if (!m.isNull("edited_at") && !m.optString("edited_at").isEmpty()) {
                    msg.edit_date = parseDate(m.optString("edited_at"));
                }
                String replyTo = m.optString("reply_to_id", "");
                if (!replyTo.isEmpty() && !"null".equals(replyTo)) {
                    TLRPC.TL_messageReplyHeader header = new TLRPC.TL_messageReplyHeader();
                    header.reply_to_msg_id = messageIdFor(replyTo);
                    msg.reply_to = header;
                }
                TLRPC.TL_peerChat peer = new TLRPC.TL_peerChat();
                peer.chat_id = chatId;
                msg.peer_id = peer;
                TLRPC.TL_peerUser from = new TLRPC.TL_peerUser();
                from.user_id = out ? selfId : userIdFor(m.optString("sender_id"));
                msg.from_id = from;
                rememberMessage(ctx, msg.id, m.optString("id"));
                rows.add(msg);
                byDialog.computeIfAbsent(-chatId, k -> new ArrayList<>())
                        .add(new MessageObject(0, msg, false, false));
            }
            if (!rows.isEmpty()) {
                MessagesStorage.getInstance(UserConfig.selectedAccount).putMessages(rows, false, true, false, 0, 0, 0);
                for (Map.Entry<Long, ArrayList<MessageObject>> e : byDialog.entrySet()) {
                    MessagesController.getInstance(UserConfig.selectedAccount)
                            .updateInterfaceWithMessages(e.getKey(), e.getValue(), 0);
                }
            }
            if (!rows.isEmpty()) {
                AndroidUtilities.runOnUIThread(() -> {
                    MessagesController.getInstance(UserConfig.selectedAccount)
                            .loadDialogs(0, 0, 100, true);
                    NotificationCenter.getInstance(UserConfig.selectedAccount)
                            .postNotificationName(NotificationCenter.dialogsNeedReload);
                });
                Log.d(HokaApi.TAG, "Hoka group sync applied: " + chats.size()
                        + " groups, " + rows.size() + " group messages");
            }
        } catch (Exception e) {
            Log.w(HokaApi.TAG, "Hoka group sync failed", e);
        }
    }

    /** Create group from the original Telegram create-group flow. */
    public static void createGroupFromOriginalUi(String title, ArrayList<Long> selectedContacts,
                                                 String about) {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) return;
        HokaApi.Session session = HokaApi.loadSession(ctx);
        if (session == null) return;
        ArrayList<String> memberUuids = new ArrayList<>();
        if (selectedContacts != null) {
            for (Long id : selectedContacts) {
                String uuid = peerUuid(ctx, id);
                if (uuid != null) memberUuids.add(uuid);
            }
        }
        HokaApi.createGroup(session, title, about, memberUuids, (group, err) ->
                AndroidUtilities.runOnUIThread(() -> {
                    if (group == null) {
                        Toast.makeText(ctx, "فشل إنشاء المجموعة على خادم Hoka: " + err,
                                Toast.LENGTH_LONG).show();
                        NotificationCenter.getInstance(UserConfig.selectedAccount)
                                .postNotificationName(NotificationCenter.chatDidFailCreate);
                        return;
                    }
                    long chatId = chatIdFor(group.optString("id"));
                    rememberGroup(ctx, chatId, group.optString("id"));
                    TLRPC.TL_chat chat = new TLRPC.TL_chat();
                    chat.id = chatId;
                    chat.title = title;
                    chat.date = (int) (System.currentTimeMillis() / 1000);
                    chat.creator = true;
                    chat.participants_count = memberUuids.size() + 1;
                    chat.photo = new TLRPC.TL_chatPhotoEmpty();
                    ArrayList<TLRPC.Chat> chats = new ArrayList<>();
                    chats.add(chat);
                    MessagesStorage.getInstance(UserConfig.selectedAccount).putUsersAndChats(new ArrayList<>(), chats, true, true);
                    MessagesController.getInstance(UserConfig.selectedAccount).putChats(chats, false);
                    Log.d(HokaApi.TAG, "Hoka group created on Supabase: " + title);
                    NotificationCenter.getInstance(UserConfig.selectedAccount)
                            .postNotificationName(NotificationCenter.chatDidCreated, chatId);
                    syncNow(ctx);
                }));
    }

    // ------------------------------------------------------------------ media
    // Storage bucket creation is denied by RLS on hoka-chat, so small media
    // (photos compressed, voice, small files) travel base64-encoded in the
    // message body with a HOKA1 marker, stored on the real Supabase server,
    // and are decoded back into the ORIGINAL Telegram media UI on sync.
    private static final String MEDIA_PREFIX = "HOKA1:";
    private static final int MEDIA_MAX_RAW = 700 * 1024;

    private static TLRPC.TL_document emojiDocument(long id, int date, String mime,
                                                   java.io.File file, String alt) {
        TLRPC.TL_document doc = new TLRPC.TL_document();
        doc.id = id;
        doc.access_hash = id;
        doc.file_reference = new byte[0];
        doc.date = date;
        doc.mime_type = mime;
        doc.size = file.length();
        doc.dc_id = 2;
        doc.localPath = file.getAbsolutePath();
        TLRPC.TL_documentAttributeCustomEmoji emoji =
                new TLRPC.TL_documentAttributeCustomEmoji();
        emoji.alt = alt;
        emoji.free = true;
        emoji.stickerset = new TLRPC.TL_inputStickerSetEmpty();
        doc.attributes.add(emoji);
        TLRPC.TL_documentAttributeImageSize img =
                new TLRPC.TL_documentAttributeImageSize();
        img.w = 512; img.h = 512;
        doc.attributes.add(img);
        TLRPC.TL_documentAttributeFilename fn =
                new TLRPC.TL_documentAttributeFilename();
        fn.file_name = file.getName();
        doc.attributes.add(fn);
        // Same loader-location copies that made the panel render; without
        // dc_id/thumbs/MEDIA-dir files the sent message emoji was invisible.
        // Register in BY_ID too: span rendering may resolve by document_id.
        HokaStickers.registerDocument(doc, file);
        return doc;
    }

    private static void decodeMedia(Context ctx, TLRPC.TL_message msg) {
        try {
            String body = msg.message;
            if (body == null || !body.startsWith(MEDIA_PREFIX)) return;
            int nl = body.indexOf('\n');
            if (nl < 0) return;
            String header = body.substring(MEDIA_PREFIX.length(), nl);
            String[] parts = header.split(":", 5);
            if (parts.length < 5) return;
            String kind = parts[0];
            String mime = parts[1];
            String name = parts[2];
            int w = 0, h = 0, duration = 0;
            try {
                String[] wh = parts[3].split("x");
                w = Integer.parseInt(wh[0]); h = Integer.parseInt(wh[1]);
                duration = Integer.parseInt(parts[4]);
            } catch (Exception ignored) {}
            String caption = "";
            String payload = body.substring(nl + 1);
            int capEnd = payload.indexOf('\n');
            if (capEnd >= 0) {
                caption = payload.substring(0, capEnd);
                payload = payload.substring(capEnd + 1);
            }
            java.io.File dir = new java.io.File(ctx.getCacheDir(), "hoka_media");
            if (!dir.exists()) dir.mkdirs();
            String ext = name.contains(".") ? name.substring(name.lastIndexOf('.')) : ".bin";
            java.io.File file = new java.io.File(dir, "hoka_" + msg.id + ext);
            if (!file.exists() || file.length() == 0) {
                byte[] data = Base64.decode(payload, Base64.DEFAULT);
                try (java.io.FileOutputStream fos = new java.io.FileOutputStream(file)) {
                    fos.write(data);
                }
            }
            msg.message = caption;
            msg.attachPath = file.getAbsolutePath();
            if ("emojis".equals(kind)) {
                // Text with premium/custom emoji: caption is the full text,
                // payload is a JSON array of {alt,mime,name,b64,offset}.
                msg.message = caption;
                JSONArray arr = new JSONArray(new String(
                        Base64.decode(payload, Base64.DEFAULT), "UTF-8"));
                if (msg.entities == null) msg.entities = new ArrayList<>();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    String alt = o.optString("alt", "😀");
                    String ename = o.optString("name", "emoji.webp");
                    String eext = ename.contains(".")
                            ? ename.substring(ename.lastIndexOf('.')) : ".webp";
                    java.io.File efile = new java.io.File(dir,
                            "hoka_" + msg.id + "_" + i + eext);
                    String b64 = o.optString("b64", "");
                    TLRPC.Document doc = null;
                    if (!b64.isEmpty()) {
                        if (!efile.exists() || efile.length() == 0) {
                            try (java.io.FileOutputStream fos =
                                         new java.io.FileOutputStream(efile)) {
                                fos.write(Base64.decode(b64, Base64.DEFAULT));
                            }
                        }
                        // v9: ALWAYS render from the decoded file that
                        // travelled with the message. Reusing the panel
                        // document broke receivers whose pack file was not
                        // downloaded yet (normal emoji fallback, Ava v8).
                        doc = emojiDocument(msg.id * 100L + i, msg.date,
                                o.optString("mime", "image/webp"), efile, alt);
                    } else {
                        // docId-only entry: resolve from local packs,
                        // building them first if this device never opened
                        // the panel.
                        doc = HokaStickers.documentById(o.optLong("docId", 0));
                        if (doc == null) {
                            HokaStickers.ensureEmojiPacksBuilt();
                            doc = HokaStickers.documentById(o.optLong("docId", 0));
                        }
                    }
                    if (doc == null) continue;
                    int eoff = o.optInt("offset", 0);
                    int elen = o.optInt("length", alt.length());
                    if (eoff < 0 || eoff >= msg.message.length()) continue;
                    elen = Math.min(elen, msg.message.length() - eoff);
                    if (elen <= 0) continue;
                    TLRPC.TL_messageEntityCustomEmoji entity =
                            new TLRPC.TL_messageEntityCustomEmoji();
                    entity.offset = eoff;
                    entity.length = elen;
                    entity.document_id = doc.id;
                    entity.document = doc;
                    entity.local = true;
                    msg.entities.add(entity);
                }
                return;
            }
            if ("emoji".equals(kind)) {
                // Premium/custom emoji: original entity rendering in chat.
                if (msg.message == null || msg.message.isEmpty()) msg.message = "😀";
                TLRPC.TL_document doc = emojiDocument(
                        msg.id, msg.date, mime, file, msg.message);
                TLRPC.TL_messageEntityCustomEmoji entity =
                        new TLRPC.TL_messageEntityCustomEmoji();
                entity.offset = 0;
                entity.length = msg.message.length();
                entity.document_id = doc.id;
                entity.document = doc;
                entity.local = true;
                if (msg.entities == null) msg.entities = new ArrayList<>();
                msg.entities.add(entity);
                return;
            }
            if ("photo".equals(kind)) {
                TLRPC.TL_messageMediaPhoto media = new TLRPC.TL_messageMediaPhoto();
                TLRPC.TL_photo photo = new TLRPC.TL_photo();
                photo.id = msg.id;
                photo.date = msg.date;
                photo.file_reference = new byte[0];
                TLRPC.TL_photoSize size = new TLRPC.TL_photoSize();
                size.type = "x";
                size.w = w > 0 ? w : 800;
                size.h = h > 0 ? h : 600;
                size.size = (int) file.length();
                TLRPC.TL_fileLocationToBeDeprecated loc = new TLRPC.TL_fileLocationToBeDeprecated();
                loc.volume_id = msg.id;
                loc.local_id = 1;
                size.location = loc;
                photo.sizes.add(size);
                media.photo = photo;
                msg.media = media;
            } else {
                TLRPC.TL_messageMediaDocument media = new TLRPC.TL_messageMediaDocument();
                TLRPC.TL_document doc = new TLRPC.TL_document();
                doc.id = msg.id;
                doc.access_hash = msg.id;
                doc.dc_id = 2;
                doc.date = msg.date;
                doc.file_reference = new byte[0];
                doc.mime_type = mime;
                doc.size = file.length();
                doc.localPath = file.getAbsolutePath();
                TLRPC.TL_documentAttributeFilename fn = new TLRPC.TL_documentAttributeFilename();
                fn.file_name = name;
                doc.attributes.add(fn);
                if ("sticker".equals(kind)) {
                    TLRPC.TL_documentAttributeSticker sticker =
                            new TLRPC.TL_documentAttributeSticker();
                    sticker.alt = caption;
                    doc.attributes.add(sticker);
                }
                if ("gif".equals(kind)) {
                    doc.attributes.add(new TLRPC.TL_documentAttributeAnimated());
                    TLRPC.TL_documentAttributeVideo video =
                            new TLRPC.TL_documentAttributeVideo();
                    video.w = w > 0 ? w : 320;
                    video.h = h > 0 ? h : 240;
                    video.supports_streaming = true;
                    doc.attributes.add(video);
                }
                if ("voice".equals(kind) || "audio".equals(kind)) {
                    TLRPC.TL_documentAttributeAudio audio = new TLRPC.TL_documentAttributeAudio();
                    audio.voice = "voice".equals(kind);
                    audio.duration = duration;
                    doc.attributes.add(audio);
                }
                if (w > 0 && h > 0) {
                    TLRPC.TL_documentAttributeImageSize img = new TLRPC.TL_documentAttributeImageSize();
                    img.w = w; img.h = h;
                    doc.attributes.add(img);
                }
                // Same loader-location copies + JPEG thumb as the panel:
                // without them the sent sticker was invisible in chat.
                HokaStickers.registerDocument(doc, file);
                media.document = doc;
                msg.media = media;
            }
        } catch (Exception e) {
            Log.w(HokaApi.TAG, "Hoka media decode failed", e);
        }
    }

    /** Send photo/voice/file from the original ChatActivity attach/voice UI. */
    public static void sendMediaFromOriginalChat(long peer, String path, String caption,
                                                 MessageObject replyTo,
                                                 java.util.HashMap<String, String> params) {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null || path == null) return;
        new Thread(() -> {
            try {
                java.io.File file = new java.io.File(path);
                if (!file.exists()) {
                    AndroidUtilities.runOnUIThread(() -> Toast.makeText(ctx,
                            "الملف غير موجود", Toast.LENGTH_LONG).show());
                    return;
                }
                String name = file.getName();
                String lower = name.toLowerCase(Locale.US);
                boolean isImage = lower.endsWith(".jpg") || lower.endsWith(".jpeg")
                        || lower.endsWith(".png") || lower.endsWith(".webp");
                boolean isVoice = lower.endsWith(".ogg") || lower.endsWith(".opus")
                        || (params != null && params.containsKey("duration"));
                String kind = isImage ? "photo" : (isVoice ? "voice" : "file");
                String mime = isImage ? "image/jpeg"
                        : isVoice ? "audio/ogg" : "application/octet-stream";
                byte[] data;
                int w = 0, h = 0, duration = 0;
                if (params != null && params.get("duration") != null) {
                    try { duration = Integer.parseInt(params.get("duration")); } catch (Exception ignored) {}
                }
                if (isImage) {
                    Bitmap bmp = BitmapFactory.decodeFile(path);
                    if (bmp == null) throw new Exception("decode image failed");
                    int max = 1280;
                    if (bmp.getWidth() > max || bmp.getHeight() > max) {
                        float scale = Math.min((float) max / bmp.getWidth(), (float) max / bmp.getHeight());
                        bmp = Bitmap.createScaledBitmap(bmp,
                                Math.max(1, (int) (bmp.getWidth() * scale)),
                                Math.max(1, (int) (bmp.getHeight() * scale)), true);
                    }
                    w = bmp.getWidth(); h = bmp.getHeight();
                    java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
                    bmp.compress(Bitmap.CompressFormat.JPEG, 80, baos);
                    data = baos.toByteArray();
                    if (!lower.endsWith(".jpg") && !lower.endsWith(".jpeg")) name = name + ".jpg";
                } else {
                    data = java.nio.file.Files.readAllBytes(file.toPath());
                }
                if (data.length > MEDIA_MAX_RAW) {
                    AndroidUtilities.runOnUIThread(() -> Toast.makeText(ctx,
                            "الملف كبير على خادم Hoka حاليًا (الحد حوالي 700KB للوسائط)",
                            Toast.LENGTH_LONG).show());
                    return;
                }
                String safeName = name.replace(":", "_").replace("\n", "_");
                String safeCaption = caption == null ? "" : caption.replace("\n", " ");
                String body = MEDIA_PREFIX + kind + ":" + mime + ":" + safeName + ":"
                        + w + "x" + h + ":" + duration + "\n" + safeCaption + "\n"
                        + Base64.encodeToString(data, Base64.NO_WRAP);
                AndroidUtilities.runOnUIThread(() ->
                        sendFromOriginalChat(peer, body, replyTo));
            } catch (Exception e) {
                Log.w(HokaApi.TAG, "Hoka media send failed", e);
                AndroidUtilities.runOnUIThread(() -> Toast.makeText(ctx,
                        "فشل إرسال الوسائط إلى خادم Hoka: " + e.getMessage(),
                        Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    /** Send a bundled Hoka sticker tapped in the original sticker panel. */
    public static void sendStickerFromOriginalChat(long peer, TLRPC.Document document,
                                                   MessageObject replyTo) {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null || document == null) return;
        new Thread(() -> {
            try {
                String path = document.localPath;
                java.io.File file = path != null ? new java.io.File(path) : null;
                if (file == null || !file.exists()) {
                    file = org.telegram.messenger.FileLoader.getInstance(UserConfig.selectedAccount)
                            .getPathToAttach(document);
                }
                if (file == null || !file.exists()) {
                    AndroidUtilities.runOnUIThread(() -> Toast.makeText(ctx,
                            "الملصق غير موجود على الجهاز", Toast.LENGTH_LONG).show());
                    return;
                }
                String label = "";
                for (TLRPC.DocumentAttribute attr : document.attributes) {
                    if (attr instanceof TLRPC.TL_documentAttributeSticker) {
                        label = ((TLRPC.TL_documentAttributeSticker) attr).alt;
                    }
                }
                byte[] data = java.nio.file.Files.readAllBytes(file.toPath());
                String name = file.getName().replace(":", "_").replace("\n", "_");
                String safeLabel = label == null ? "" : label.replace("\n", " ");
                boolean isGif = document.mime_type != null
                        && (document.mime_type.startsWith("video/")
                        || "image/gif".equals(document.mime_type));
                int gw = 512, gh = 512;
                for (TLRPC.DocumentAttribute attr : document.attributes) {
                    if (attr instanceof TLRPC.TL_documentAttributeVideo) {
                        gw = ((TLRPC.TL_documentAttributeVideo) attr).w;
                        gh = ((TLRPC.TL_documentAttributeVideo) attr).h;
                    }
                }
                String body = isGif
                        ? MEDIA_PREFIX + "gif:" + document.mime_type + ":" + name
                                + ":" + gw + "x" + gh + ":0\n" + safeLabel + "\n"
                                + Base64.encodeToString(data, Base64.NO_WRAP)
                        : MEDIA_PREFIX + "sticker:image/webp:" + name
                                + ":512x512:0\n" + safeLabel + "\n"
                                + Base64.encodeToString(data, Base64.NO_WRAP);
                AndroidUtilities.runOnUIThread(() ->
                        sendFromOriginalChat(peer, body, replyTo));
            } catch (Exception e) {
                Log.w(HokaApi.TAG, "Hoka sticker send failed", e);
                AndroidUtilities.runOnUIThread(() -> Toast.makeText(ctx,
                        "فشل إرسال الملصق إلى خادم Hoka", Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    /** Save name/bio from the original UserInfoActivity to Supabase profiles. */
    public static void updateProfileFromOriginalChat(String firstName, String lastName,
                                                     String bio, Runnable done) {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) { if (done != null) done.run(); return; }
        String display = ((firstName == null ? "" : firstName.trim()) + " "
                + (lastName == null ? "" : lastName.trim())).trim();
        HokaApi.ensureFreshSession(ctx, (session, err) -> {
            if (session == null) {
                AndroidUtilities.runOnUIThread(() -> {
                    Toast.makeText(ctx, "تعذر حفظ الملف الشخصي: الجلسة منتهية",
                            Toast.LENGTH_LONG).show();
                    if (done != null) done.run();
                });
                return;
            }
            try {
                JSONObject fields = new JSONObject()
                        .put("display_name", display)
                        .put("bio", bio == null ? "" : bio);
                HokaApi.patchProfile(session, fields, (ok, perr) ->
                        AndroidUtilities.runOnUIThread(() -> {
                            if (Boolean.TRUE.equals(ok)) {
                                try {
                                    TLRPC.User me = UserConfig.getInstance(UserConfig.selectedAccount).getCurrentUser();
                                    if (me != null) {
                                        me.first_name = firstName;
                                        me.last_name = lastName;
                                        MessagesController.getInstance(UserConfig.selectedAccount).putUser(me, true);
                                    }
                                    NotificationCenter.getInstance(UserConfig.selectedAccount).postNotificationName(
                                            NotificationCenter.updateInterfaces,
                                            org.telegram.messenger.MessagesController.UPDATE_MASK_NAME);
                                } catch (Exception ignored) {}
                                Toast.makeText(ctx, "تم حفظ الملف الشخصي على خادم Hoka",
                                        Toast.LENGTH_SHORT).show();
                                syncNow(ctx);
                            } else {
                                Toast.makeText(ctx, "تعذر حفظ الملف الشخصي: " + perr,
                                        Toast.LENGTH_LONG).show();
                            }
                            if (done != null) done.run();
                        }));
            } catch (Exception e) {
                AndroidUtilities.runOnUIThread(() -> { if (done != null) done.run(); });
            }
        });
    }

    /** Clear the Supabase session (called from patched performLogout). */
    public static void onLogout(Context ctx) {
        try {
            HokaApi.Session s = HokaApi.loadSession(ctx);
            HokaApi.signOut(s);
            HokaApi.clearSession(ctx);
            setConnectionState(2);
            Log.d(HokaApi.TAG, "Hoka session cleared on logout");
        } catch (Exception e) {
            Log.w(HokaApi.TAG, "Hoka logout cleanup failed", e);
        }
    }

    /** Original send path entry: plain text, or premium/custom emoji. */
    public static void sendTextOrEmoji(long peer, String text,
                                       ArrayList<TLRPC.MessageEntity> entities,
                                       MessageObject replyTo) {
        ArrayList<TLRPC.TL_messageEntityCustomEmoji> customs = new ArrayList<>();
        if (entities != null) {
            for (TLRPC.MessageEntity e : entities) {
                if (e instanceof TLRPC.TL_messageEntityCustomEmoji) {
                    customs.add((TLRPC.TL_messageEntityCustomEmoji) e);
                }
            }
        }
        if (customs.isEmpty()) {
            sendFromOriginalChat(peer, text, replyTo);
            return;
        }
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) return;
        String fullText = text == null ? "" : text;
        new Thread(() -> {
            try {
                JSONArray arr = new JSONArray();
                for (TLRPC.TL_messageEntityCustomEmoji ce : customs) {
                    TLRPC.Document doc = ce.document != null ? ce.document
                            : HokaStickers.documentById(ce.document_id);
                    if (doc == null) continue;
                    java.io.File file = HokaStickers.resolveDocumentFile(doc);
                    String alt = ce.offset >= 0
                            && ce.offset + ce.length <= fullText.length()
                            ? fullText.substring(ce.offset, ce.offset + ce.length)
                            : "😀";
                    JSONObject entry = new JSONObject()
                            .put("alt", alt)
                            .put("docId", doc.id)
                            .put("offset", ce.offset)
                            .put("length", ce.length)
                            .put("mime", doc.mime_type != null
                                    ? doc.mime_type : "image/webp")
                            .put("name", file != null ? file.getName() : "emoji.webp");
                    if (file != null && file.exists() && file.length() > 0
                            && file.length() <= 512 * 1024) {
                        entry.put("b64", Base64.encodeToString(
                                java.nio.file.Files.readAllBytes(file.toPath()),
                                Base64.NO_WRAP));
                    } else {
                        // v9: never silently downgrade to normal emoji.
                        // Send the stable docId; receiver resolves it from
                        // the same packs (bundled or on-demand).
                        Log.w(HokaApi.TAG, "Hoka emoji file missing, docId-only "
                                + doc.id);
                    }
                    arr.put(entry);
                }
                if (arr.length() == 0) {
                    AndroidUtilities.runOnUIThread(() ->
                            sendFromOriginalChat(peer, fullText, replyTo));
                    return;
                }
                String payload = Base64.encodeToString(
                        arr.toString().getBytes("UTF-8"), Base64.NO_WRAP);
                String body = MEDIA_PREFIX + "emojis:application/json:emoji.json:0x0:0\n"
                        + fullText.replace("\n", " ") + "\n" + payload;
                AndroidUtilities.runOnUIThread(() ->
                        sendFromOriginalChat(peer, body, replyTo));
            } catch (Exception e) {
                Log.w(HokaApi.TAG, "Hoka custom emoji send failed", e);
                AndroidUtilities.runOnUIThread(() ->
                        sendFromOriginalChat(peer, fullText, replyTo));
            }
        }).start();
    }

    private static void sendEmojiDocument(long peer, TLRPC.Document document,
                                          String alt, MessageObject replyTo) {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) return;
        new Thread(() -> {
            try {
                java.io.File file = document.localPath != null
                        ? new java.io.File(document.localPath) : null;
                if (file == null || !file.exists()) {
                    file = org.telegram.messenger.FileLoader.getInstance(UserConfig.selectedAccount)
                            .getPathToAttach(document);
                }
                if (file == null || !file.exists()) {
                    AndroidUtilities.runOnUIThread(() ->
                            sendFromOriginalChat(peer, alt, replyTo));
                    return;
                }
                byte[] data = java.nio.file.Files.readAllBytes(file.toPath());
                String name = file.getName().replace(":", "_").replace("\n", "_");
                String mime = document.mime_type != null ? document.mime_type : "image/webp";
                String safeAlt = alt == null || alt.trim().isEmpty() ? "😀"
                        : alt.trim().replace("\n", " ");
                String body = MEDIA_PREFIX + "emoji:" + mime + ":" + name
                        + ":512x512:0\n" + safeAlt + "\n"
                        + Base64.encodeToString(data, Base64.NO_WRAP);
                AndroidUtilities.runOnUIThread(() ->
                        sendFromOriginalChat(peer, body, replyTo));
            } catch (Exception e) {
                Log.w(HokaApi.TAG, "Hoka emoji send failed", e);
                AndroidUtilities.runOnUIThread(() ->
                        sendFromOriginalChat(peer, alt, replyTo));
            }
        }).start();
    }

    /** Admin announcements / anonymous messages appear once, in-app. */
    private static void showNewAnnouncements(Context ctx) {
        HokaStars.fetchAnnouncements(rows -> {
            if (rows == null) return;
            SharedPreferences prefs = ctx.getSharedPreferences(
                    "hoka_stars", Context.MODE_PRIVATE);
            java.util.Set<String> seen = new java.util.HashSet<>(
                    prefs.getStringSet("seen_announcements", new java.util.HashSet<>()));
            boolean changed = false;
            for (int i = rows.length() - 1; i >= 0; i--) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                String id = row.optString("id");
                if (seen.contains(id)) continue;
                seen.add(id);
                changed = true;
                String body = row.optString("body", "");
                boolean anon = row.optBoolean("is_anonymous", false);
                AndroidUtilities.runOnUIThread(() -> Toast.makeText(ctx,
                        (anon ? "رسالة مجهولة: " : "إعلان Hoka: ") + body,
                        Toast.LENGTH_LONG).show());
            }
            if (changed) {
                prefs.edit().putStringSet("seen_announcements", seen).apply();
            }
        });
    }

    // ---------------------------------------------------------- reactions
    // Normal reactions + paid star counts are kept locally per message
    // (dialog:mid) so sync rebuilds keep the original bubble badges.
    // Star stars themselves move on the Supabase ledger (HokaStars).
    public static void saveLocalReactions(long dialogId, int mid,
                                          java.util.List<String> emojicons) {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) return;
        StringBuilder sb = new StringBuilder();
        if (emojicons != null) {
            for (String e : emojicons) {
                if (e == null || e.isEmpty()) continue;
                if (sb.length() > 0) sb.append('\u0001');
                sb.append(e);
            }
        }
        ctx.getSharedPreferences(reactionsPrefs(), Context.MODE_PRIVATE).edit()
                .putString(dialogId + ":" + mid, sb.toString()).apply();
        Log.d(HokaApi.TAG, "Hoka local reactions saved " + dialogId + ":" + mid
                + " = " + sb);
    }

    public static void savePaidReaction(long dialogId, int mid, long amount) {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null || amount <= 0) return;
        SharedPreferences prefs =
                ctx.getSharedPreferences(reactionsPrefs(), Context.MODE_PRIVATE);
        String key = "paid:" + dialogId + ":" + mid;
        long total = prefs.getLong(key, 0) + amount;
        prefs.edit().putLong(key, total).apply();
        Log.d(HokaApi.TAG, "Hoka paid reaction saved " + key + " total=" + total);
    }

    static void applyLocalReactions(Context ctx, TLRPC.TL_message msg) {
        try {
            if (ctx == null || msg == null) return;
            SharedPreferences prefs =
                    ctx.getSharedPreferences(reactionsPrefs(), Context.MODE_PRIVATE);
            String saved = prefs.getString(msg.dialog_id + ":" + msg.id, "");
            long paid = prefs.getLong("paid:" + msg.dialog_id + ":" + msg.id, 0);
            if ((saved == null || saved.isEmpty()) && paid <= 0) return;
            if (msg.reactions == null) {
                msg.reactions = new TLRPC.TL_messageReactions();
            }
            msg.reactions.can_see_list = true;
            if (paid > 0) {
                TLRPC.TL_reactionCount paidCount = new TLRPC.TL_reactionCount();
                paidCount.reaction = new TLRPC.TL_reactionPaid();
                paidCount.count = (int) paid;
                paidCount.chosen = true;
                paidCount.chosen_order = 0;
                msg.reactions.results.add(paidCount);
            }
            if (saved != null && !saved.isEmpty()) {
                int order = 0;
                for (String e : saved.split("\u0001")) {
                    if (e.isEmpty()) continue;
                    TLRPC.TL_reactionCount rc = new TLRPC.TL_reactionCount();
                    TLRPC.TL_reactionEmoji re = new TLRPC.TL_reactionEmoji();
                    re.emoticon = e;
                    rc.reaction = re;
                    rc.count = 1;
                    rc.chosen = true;
                    rc.chosen_order = order++;
                    msg.reactions.results.add(rc);
                }
            }
        } catch (Exception e) {
            Log.w(HokaApi.TAG, "Hoka apply local reactions failed", e);
        }
    }
}
