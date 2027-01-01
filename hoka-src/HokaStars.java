package org.telegram.messenger.hoka;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;

/**
 * Stars economy, gifts and developer-admin client for Ava's Hoka server.
 * All privileged work is server-side RPCs (see
 * supabase/hoka-v8-stars-gifts-admin.sql): balance is a ledger sum,
 * admin is checked by auth.uid() on the server, bans are enforced by
 * restrictive RLS on message inserts. The client only displays state.
 *
 * Admin account: tg://user?id=15053536673956278, which the bridge id
 * derivation maps to Supabase uid cf82983a-d4fc-4a0e-b177-e32676eccbb8
 * (verified: userIdFor(that uuid) == 15053536673956278).
 */
public class HokaStars {

    public static final long ADMIN_TELEGRAM_ID = 15053536673956278L;
    public static final String ADMIN_SUPABASE_UID =
            "cf82983a-d4fc-4a0e-b177-e32676eccbb8";

    private static volatile long balance = -1;
    private static volatile boolean isAdmin = false;
    private static volatile boolean isBanned = false;
    private static volatile String banReason = null;
    private static volatile int giftsReceived = 0;
    private static volatile boolean serverReady = false;

    public static long balance() { return Math.max(0, balance); }
    public static boolean balanceKnown() { return balance >= 0; }
    public static boolean isAdmin() { return isAdmin; }
    public static boolean isBanned() { return isBanned; }
    public static String banReason() { return banReason; }
    public static int giftsReceived() { return giftsReceived; }
    public static boolean serverReady() { return serverReady; }

    /** Local identity check for showing the developer button (server still enforces). */
    public static boolean isAdminAccount(Context ctx) {
        HokaApi.Session s = HokaApi.loadSession(ctx);
        return s != null && (ADMIN_SUPABASE_UID.equals(s.userId)
                || HokaBridge.userIdFor(s.userId) == ADMIN_TELEGRAM_ID);
    }

    public interface Done { void run(boolean ok, String message); }

    private static void withSession(Done done,
                                    java.util.function.Consumer<HokaApi.Session> work) {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) { if (done != null) done.run(false, "no context"); return; }
        HokaApi.ensureFreshSession(ctx, (session, err) -> {
            if (session == null) {
                if (done != null) done.run(false, "الجلسة منتهية");
                return;
            }
            work.accept(session);
        });
    }

    /** Refresh balance/admin/ban state from the server. */
    public static void refreshState(Runnable after) {
        withSession(null, session ->
                HokaApi.rpc(session, "hoka_my_state", new JSONObject(), (out, err) -> {
                    if (out != null) {
                        serverReady = true;
                        balance = out.optLong("balance", 0);
                        isAdmin = out.optBoolean("is_admin", false);
                        isBanned = out.optBoolean("is_banned", false);
                        banReason = out.isNull("ban_reason")
                                ? null : out.optString("ban_reason", null);
                        giftsReceived = out.optInt("gifts_received", 0);
                        Log.d(HokaApi.TAG, "Hoka state balance=" + balance
                                + " admin=" + isAdmin + " banned=" + isBanned);
                        if (isBanned) showBannedNotice();
                    } else {
                        Log.w(HokaApi.TAG, "hoka_my_state failed (SQL not applied?): " + err);
                    }
                    if (after != null) AndroidUtilities.runOnUIThread(after);
                }));
    }

    private static void showBannedNotice() {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) return;
        SharedPreferences prefs = ctx.getSharedPreferences(org.telegram.messenger.UserConfig.selectedAccount == 0 ? "hoka_stars" : "hoka_stars_" + org.telegram.messenger.UserConfig.selectedAccount, Context.MODE_PRIVATE);
        long last = prefs.getLong("ban_notice_at", 0);
        if (System.currentTimeMillis() - last < 10 * 60_000L) return;
        prefs.edit().putLong("ban_notice_at", System.currentTimeMillis()).apply();
        AndroidUtilities.runOnUIThread(() -> Toast.makeText(ctx,
                "حسابك محظور من Hoka" + (banReason != null ? ": " + banReason : ""),
                Toast.LENGTH_LONG).show());
    }

    private static JSONObject args(Object... kv) {
        JSONObject o = new JSONObject();
        try {
            for (int i = 0; i + 1 < kv.length; i += 2) o.put(String.valueOf(kv[i]), kv[i + 1] == null ? JSONObject.NULL : kv[i + 1]);
        } catch (Exception ignored) {}
        return o;
    }

    private static void rpcDone(String fn, JSONObject a, Done done, String okMsg) {
        withSession(done, session -> HokaApi.rpc(session, fn, a, (out, err) -> {
            if (out != null) {
                if (out.has("balance")) balance = out.optLong("balance", balance);
                refreshState(null);
                if (done != null) AndroidUtilities.runOnUIThread(() -> done.run(true, okMsg));
            } else {
                String msg = friendlyError(err);
                if (done != null) AndroidUtilities.runOnUIThread(() -> done.run(false, msg));
            }
        }));
    }

    public static String friendlyError(String err) {
        if (err == null) return "خطأ غير معروف";
        if (err.contains("insufficient stars")) return "رصيد النجوم مش كفاية";
        if (err.contains("admin only")) return "العملية دي للمطور فقط";
        if (err.contains("banned")) return "حسابك محظور من Hoka";
        if (err.contains("gift not found")) return "الهدية غير موجودة";
        if (err.contains("404") || err.contains("PGRST202")
                || err.contains("Could not find the function")) {
            return "سيرفر النجوم لسه مش مفعّل: شغّلي سكربت SQL مرة واحدة في Supabase";
        }
        return err.length() > 160 ? err.substring(0, 160) : err;
    }

    // ---- user operations ----
    public static void sendGift(String receiverUuid, String giftId, String message,
                                boolean anonymous, Done done) {
        rpcDone("hoka_send_gift", args("p_receiver", receiverUuid, "p_gift", giftId,
                "p_message", message, "p_anonymous", anonymous), done, "تم إرسال الهدية ⭐");
    }

    public static void sendStars(String receiverUuid, long amount, Done done) {
        rpcDone("hoka_send_stars", args("p_receiver", receiverUuid,
                "p_amount", amount, "p_ref", "chat"), done, "تم إرسال النجوم ⭐");
    }

    public static void starReaction(String messageRef, String receiverUuid,
                                    long amount, boolean showInTop, Done done) {
        rpcDone("hoka_star_reaction", args("p_message_ref", messageRef,
                "p_receiver", receiverUuid, "p_amount", amount,
                "p_show_top", showInTop), done,
                "تم إرسال النجوم على المنشور ⭐");
    }

    /** Gold star badge total + top supporters for a post, from the server. */
    public static void messageStars(String messageRef,
                                    java.util.function.Consumer<JSONObject> done) {
        withSession(null, session -> HokaApi.rpc(session, "hoka_message_stars",
                args("p_message_ref", messageRef), (out, err) -> {
                    if (done != null) {
                        AndroidUtilities.runOnUIThread(() -> done.accept(out));
                    }
                }));
    }

    /**
     * Honest top-up on her server (no real payment exists): the developer
     * charges her own account for real via the admin RPC; everyone else
     * sends a charge request that reaches the developer panel/inbox.
     */
    public static void topUp(long stars, Done done) {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx != null && isAdminAccount(ctx)) {
            adminGrantStars(ADMIN_SUPABASE_UID, stars, done);
        } else {
            rpcDone("hoka_request_stars", args("p_amount", stars), done,
                    "تم إرسال طلب شحن النجوم للمطور ⭐");
        }
    }

    /**
     * Buy a collectible on Ava's server: stars move buyer -> owner (Ava)
     * and the gift lands in the buyer's profile. Falls back to the plain
     * gift-send RPC if the buy RPC is not applied on the server yet, so
     * the original buy button never dead-ends.
     */
    public static void buyCollectible(String slug, String receiverUuid, Done done) {
        String dbId = HokaGiftCatalog.dbIdForSlug(slug);
        withSession(done, session -> HokaApi.rpc(session, "hoka_buy_collectible",
                args("p_gift", dbId, "p_receiver", receiverUuid), (out, err) -> {
                    if (out != null) {
                        if (out.has("balance")) balance = out.optLong("balance", balance);
                        refreshState(null);
                        if (done != null) AndroidUtilities.runOnUIThread(
                                () -> done.run(true, "تم شراء الهدية ⭐"));
                    } else if (err != null && (err.contains("404") || err.contains("PGRST202")
                            || err.contains("Could not find the function"))) {
                        sendGift(receiverUuid, dbId, null, false, done);
                    } else {
                        String msg = friendlyError(err);
                        if (done != null) AndroidUtilities.runOnUIThread(
                                () -> done.run(false, msg));
                    }
                }));
    }

    /**
     * Transfer an owned collectible to another user on Ava's server.
     * Ava herself can always grant via the admin RPC; other owners use
     * the transfer RPC (falls back to an honest message if not applied).
     */
    public static void transferGift(String slug, String receiverUuid, Done done) {
        String dbId = HokaGiftCatalog.dbIdForSlug(slug);
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx != null && isAdminAccount(ctx)) {
            adminGrantGift(receiverUuid, dbId, done);
            return;
        }
        rpcDone("hoka_transfer_gift", args("p_gift", dbId, "p_receiver", receiverUuid),
                done, "تم نقل الهدية 🎁");
    }

    public static void openGift(String giftRowId, Done done) {
        rpcDone("hoka_open_gift", args("p_gift_row", giftRowId), done, "تم فتح الهدية 🎁");
    }

    // ---- admin operations (server checks admin on every call) ----
    public static void adminGrantStars(String targetUuid, long amount, Done done) {
        rpcDone("hoka_admin_grant_stars", args("p_target", targetUuid,
                "p_amount", amount, "p_reason", "developer_panel"), done,
                "تم شحن النجوم ⭐");
    }

    public static void adminGrantGift(String targetUuid, String giftId, Done done) {
        rpcDone("hoka_admin_grant_gift", args("p_target", targetUuid,
                "p_gift", giftId, "p_message", "هدية من المطور"), done,
                "تم منح الهدية 🎁");
    }

    public static void adminBan(String targetUuid, boolean banned, String reason,
                                Done done) {
        rpcDone("hoka_admin_ban", args("p_target", targetUuid,
                "p_banned", banned, "p_reason", reason), done,
                banned ? "تم حظر المستخدم" : "تم فك الحظر");
    }

    public static void adminMessage(String receiverUuid, String body,
                                    boolean anonymous, Done done) {
        rpcDone("hoka_admin_message", args("p_receiver", receiverUuid,
                "p_body", body, "p_anonymous", anonymous), done,
                receiverUuid == null ? "تم إرسال الإعلان لكل المستخدمين"
                        : "تم إرسال الرسالة");
    }

    public static void adminStats(java.util.function.Consumer<JSONObject> cb) {
        withSession(null, session -> HokaApi.rpc(session, "hoka_admin_stats",
                new JSONObject(), (out, err) ->
                        AndroidUtilities.runOnUIThread(() -> cb.accept(out))));
    }

    // ---- catalog / received gifts / announcements ----
    public static void fetchCatalog(java.util.function.Consumer<JSONArray> cb) {
        withSession(null, session -> HokaApi.fetchTable(session,
                "/rest/v1/gift_catalog?select=*&active=eq.true&order=sort.asc",
                (rows, err) -> AndroidUtilities.runOnUIThread(() -> cb.accept(rows))));
    }

    public static void fetchMyGifts(java.util.function.Consumer<JSONArray> cb) {
        Context ctx = ApplicationLoader.applicationContext;
        HokaApi.Session s = ctx != null ? HokaApi.loadSession(ctx) : null;
        if (s == null) { cb.accept(null); return; }
        withSession(null, session -> HokaApi.fetchTable(session,
                "/rest/v1/user_gifts?select=*,gift_catalog(title_ar,emoji_alt,asset_name)"
                        + "&receiver_id=eq." + s.userId
                        + "&order=created_at.desc&limit=100",
                (rows, err) -> AndroidUtilities.runOnUIThread(() -> cb.accept(rows))));
    }

    public static void fetchAnnouncements(java.util.function.Consumer<JSONArray> cb) {
        withSession(null, session -> HokaApi.fetchTable(session,
                "/rest/v1/system_announcements?select=*&order=created_at.desc&limit=20",
                (rows, err) -> cb.accept(rows)));
    }

    /** Local gift catalog mirror so the sheet renders instantly, server prices win. */
    public static final String[][] LOCAL_CATALOG = {
            // Original Telegram star gifts: real gift IDs, real star prices,
            // original .tgs animations bundled in assets/hoka_gifts.
            {"5170145012310081615", "قلب الحب", "💝", "gift_5170145012310081615.tgs", "15"},
            {"5170250947678437525", "صندوق هدايا", "🎁", "gift_5170250947678437525.tgs", "25"},
            {"5168103777563050263", "وردة حمراء", "🌹", "gift_5168103777563050263.tgs", "25"},
            {"5884084605446784134", "دب بابا نويل", "🧸", "gift_5884084605446784134.tgs", "50"},
            {"5170144170496491616", "كعكة عيد ميلاد", "🎂", "gift_5170144170496491616.tgs", "50"},
            {"5170314324215857265", "باقة ورد", "💐", "gift_5170314324215857265.tgs", "50"},
            {"5170564780938756245", "صاروخ", "🚀", "gift_5170564780938756245.tgs", "50"},
            {"6028601630662853006", "زجاجة شمبين", "🍾", "gift_6028601630662853006.tgs", "50"},
            {"5168043875654172773", "كأس ذهبي", "🏆", "gift_5168043875654172773.tgs", "100"},
            {"5170690322832818290", "خاتم ألماس", "💍", "gift_5170690322832818290.tgs", "100"},
            {"5170521118301225164", "جوهرة", "💎", "gift_5170521118301225164.tgs", "100"},
            // Original Telegram collectible gift (t.me/nft/ViceCream-219304):
            // Model Ube Cream 2%, Backdrop Light Olive 1.5%, Symbol Spellbook 0.2%.
            // Original .tgs fetched from Fragment CDN at build time.
            {"vicecream-219304", "Vice Cream #219304", "🍦", "gift_vicecream-219304.tgs", "75"},
            // Plush Pepe collectibles Ava sent (original .tgs via Fragment CDN):
            // #1622 Princess/Fandango/Narcissus, #858 Pink Galaxy/Cyberpunk,
            // #375 Gucci Leap/Khaki Green/Scarab, #1852 Hue Jester/Sapphire/Lion Head.
            {"plushpepe-1622", "Plush Pepe #1622", "🐸", "gift_plushpepe-1622.tgs", "2000"},
            {"plushpepe-858", "Plush Pepe #858", "🐸", "gift_plushpepe-858.tgs", "2000"},
            {"plushpepe-375", "Plush Pepe #375", "🐸", "gift_plushpepe-375.tgs", "2000"},
            {"plushpepe-1852", "Plush Pepe #1852", "🐸", "gift_plushpepe-1852.tgs", "2000"},
    };
}
