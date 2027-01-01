package org.telegram.messenger.hoka;

import android.content.Context;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalRecyclerView;
import org.telegram.ui.SettingsActivity;

import java.util.ArrayList;

/**
 * Developer panel for Ava only (tg://user?id=15053536673956278), built from
 * the ORIGINAL Telegram settings components (UniversalRecyclerView +
 * SettingCell rows, same style/layout as SettingsActivity). The button is
 * only shown to her account, and every action is an RPC that re-checks
 * admin server-side by auth.uid(), so a patched client gains nothing.
 */
public class HokaDeveloperActivity extends BaseFragment {

    private UniversalRecyclerView listView;
    private JSONArray users = new JSONArray();
    private JSONObject stats;

    @Override
    public boolean onFragmentCreate() {
        super.onFragmentCreate();
        HokaStars.refreshState(() -> {
            if (listView != null) listView.adapter.update(true);
        });
        loadUsers();
        HokaStars.adminStats(s -> {
            stats = s;
            if (listView != null) listView.adapter.update(true);
        });
        return true;
    }

    private void loadUsers() {
        Context ctx = ApplicationLoader.applicationContext;
        HokaApi.Session session = HokaApi.loadSession(ctx);
        if (session == null) return;
        HokaApi.fetchTable(session,
                "/rest/v1/profiles?select=id,username,display_name,is_admin,is_banned,ban_reason"
                        + "&order=created_at.asc&limit=200",
                (rows, err) -> AndroidUtilities.runOnUIThread(() -> {
                    if (rows != null) users = rows;
                    if (listView != null) listView.adapter.update(true);
                }));
    }

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setTitle("المطور ⭐");
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) finishFragment();
            }
        });
        listView = new UniversalRecyclerView(this, this::fillItems,
                this::onClick, this::onLongClick);
        fragmentView = new FrameLayout(context);
        ((FrameLayout) fragmentView).addView(listView);
        return fragmentView;
    }

    private void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(SettingsActivity.SettingCell.Factory.of(1,
                0xFF8774E1, 0xFF6C5CE7, R.drawable.settings_premium,
                "رصيد نجومي", HokaStars.balanceKnown()
                        ? HokaStars.balance() + " ⭐" : "جارٍ التحميل من سيرفر Hoka…"));
        items.add(SettingsActivity.SettingCell.Factory.of(2,
                0xFFF6B73C, 0xFFF39C12, R.drawable.settings_stars,
                "شحن نجوم لحسابي", "أضيفي أي عدد نجوم فورًا"));
        items.add(SettingsActivity.SettingCell.Factory.of(3,
                0xFF8774E1, 0xFF6C5CE7, R.drawable.settings_gift,
                "هدية لنفسي", "امنحي نفسك هدية من الكتالوج"));
        items.add(UItem.asShadow(null));
        items.add(SettingsActivity.SettingCell.Factory.of(4,
                0xFF2AABEE, 0xFF229ED9, R.drawable.settings_account,
                "إعلان لكل المستخدمين", "رسالة احترافية من الإدارة"));
        items.add(SettingsActivity.SettingCell.Factory.of(5,
                0xFF708499, 0xFF5B6B7C, R.drawable.msg_leave,
                "إعلان مجهول", "رسالة بدون اسم المرسل"));
        items.add(UItem.asShadow(stats == null ? "إحصائيات السيرفر: جارٍ التحميل…"
                : "المستخدمون: " + stats.optInt("users")
                + " • محظورون: " + stats.optInt("banned")
                + " • نجوم متداولة: " + stats.optLong("stars_in_circulation")
                + " • هدايا: " + stats.optInt("gifts_sent")
                + " • رسائل: " + stats.optInt("messages")));
        for (int i = 0; i < users.length(); i++) {
            JSONObject u = users.optJSONObject(i);
            if (u == null) continue;
            String name = u.optString("display_name", u.optString("username", "مستخدم"));
            String sub = "@" + u.optString("username", "")
                    + (u.optBoolean("is_admin") ? " • مطور" : "")
                    + (u.optBoolean("is_banned") ? " • محظور 🚫" : "");
            UItem item = SettingsActivity.SettingCell.Factory.of(1000 + i,
                    u.optBoolean("is_banned") ? 0xFFD92D20 : 0xFF2AABEE,
                    0xFF229ED9, R.drawable.settings_account, name, sub);
            item.object = u;
            items.add(item);
        }
        items.add(UItem.asShadow(
                "كل العمليات تتم على سيرفر Hoka وتتسجل في سجل تدقيق المطور."));
    }

    private boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }

    private void onClick(UItem item, View view, int position, float x, float y) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        switch (item.id) {
            case 1:
                HokaStars.refreshState(() -> listView.adapter.update(true));
                break;
            case 2:
                inputDialog(ctx, "شحن نجوم لحسابي ⭐", "عدد النجوم", true, value -> {
                    long amount = parseLong(value);
                    if (amount == 0) return;
                    HokaStars.adminGrantStars(HokaStars.ADMIN_SUPABASE_UID, amount,
                            (ok, msg) -> toast(ctx, ok
                                    ? "تم شحن " + amount + " نجمة ⭐" : msg));
                });
                break;
            case 3:
                giftPicker(ctx, HokaStars.ADMIN_SUPABASE_UID, true);
                break;
            case 4:
                inputDialog(ctx, "إعلان لكل المستخدمين", "نص الإعلان", false, value -> {
                    if (value.trim().isEmpty()) return;
                    HokaStars.adminMessage(null, value, false,
                            (ok, msg) -> toast(ctx, msg));
                });
                break;
            case 5:
                inputDialog(ctx, "إعلان مجهول", "نص الرسالة", false, value -> {
                    if (value.trim().isEmpty()) return;
                    HokaStars.adminMessage(null, value, true,
                            (ok, msg) -> toast(ctx, msg));
                });
                break;
            default:
                if (item.object instanceof JSONObject) {
                    userActions(ctx, (JSONObject) item.object);
                }
                break;
        }
    }

    private void userActions(Context ctx, JSONObject user) {
        String uid = user.optString("id");
        String name = user.optString("display_name", user.optString("username", "مستخدم"));
        boolean banned = user.optBoolean("is_banned");
        String[] actions = {
                "شحن نجوم ⭐", "منح هدية 🎁",
                banned ? "فك الحظر ✅" : "حظر من التطبيق 🚫",
                "إرسال رسالة احترافية", "إرسال رسالة مجهولة",
        };
        new AlertDialog.Builder(ctx)
                .setTitle(name)
                .setItems(actions, (dialog, which) -> {
                    switch (which) {
                        case 0:
                            inputDialog(ctx, "شحن نجوم لـ " + name, "عدد النجوم", true,
                                    value -> {
                                        long amount = parseLong(value);
                                        if (amount == 0) return;
                                        HokaStars.adminGrantStars(uid, amount,
                                                (ok, msg) -> toast(ctx, ok
                                                        ? "تم شحن " + amount + " نجمة لـ " + name
                                                        : msg));
                                    });
                            break;
                        case 1:
                            giftPicker(ctx, uid, true);
                            break;
                        case 2:
                            if (banned) {
                                HokaStars.adminBan(uid, false, null, (ok, msg) -> {
                                    toast(ctx, msg);
                                    loadUsers();
                                });
                            } else {
                                inputDialog(ctx, "حظر " + name, "سبب الحظر (اختياري)",
                                        false, value -> HokaStars.adminBan(uid, true,
                                                value.trim().isEmpty() ? null : value,
                                                (ok, msg) -> {
                                                    toast(ctx, msg);
                                                    loadUsers();
                                                }));
                            }
                            break;
                        case 3:
                            inputDialog(ctx, "رسالة إلى " + name, "نص الرسالة", false,
                                    value -> {
                                        if (value.trim().isEmpty()) return;
                                        HokaStars.adminMessage(uid, value, false,
                                                (ok, msg) -> toast(ctx, msg));
                                    });
                            break;
                        case 4:
                            inputDialog(ctx, "رسالة مجهولة إلى " + name, "نص الرسالة",
                                    false, value -> {
                                        if (value.trim().isEmpty()) return;
                                        HokaStars.adminMessage(uid, value, true,
                                                (ok, msg) -> toast(ctx, msg));
                                    });
                            break;
                    }
                })
                .setNegativeButton(LocaleController.getString(R.string.Cancel), null)
                .show();
    }

    private void giftPicker(Context ctx, String targetUid, boolean adminGrant) {
        // All gifts: 11 regular + Ava collectibles + 126 collections.
        java.util.ArrayList<String[]> rows = new java.util.ArrayList<>(
                java.util.Arrays.asList(HokaStars.LOCAL_CATALOG));
        for (String[] col : HokaGiftCatalog.collectibleCollections()) {
            rows.add(new String[]{col[0], col[1] + " #" + col[2], "🎁", col[3], "100"});
        }
        String[][] catalog = rows.toArray(new String[0][]);
        String[] titles = new String[catalog.length];
        for (int i = 0; i < catalog.length; i++) {
            titles[i] = catalog[i][2] + " " + catalog[i][1]
                    + " — " + catalog[i][4] + " ⭐";
        }
        new AlertDialog.Builder(ctx)
                .setTitle("اختاري هدية 🎁")
                .setItems(titles, (dialog, which) -> {
                    if (adminGrant) {
                        HokaStars.adminGrantGift(targetUid, catalog[which][0],
                                (ok, msg) -> toast(ctx, msg));
                    } else {
                        HokaStars.sendGift(targetUid, catalog[which][0], null, false,
                                (ok, msg) -> toast(ctx, msg));
                    }
                })
                .setNegativeButton(LocaleController.getString(R.string.Cancel), null)
                .show();
    }

    private interface InputDone { void run(String value); }

    private void inputDialog(Context ctx, String title, String hint,
                             boolean numeric, InputDone done) {
        EditText edit = new EditText(ctx);
        edit.setHint(hint);
        if (numeric) edit.setInputType(InputType.TYPE_CLASS_NUMBER);
        edit.setPadding(AndroidUtilities.dp(20), AndroidUtilities.dp(12),
                AndroidUtilities.dp(20), AndroidUtilities.dp(12));
        new AlertDialog.Builder(ctx)
                .setTitle(title)
                .setView(edit)
                .setPositiveButton("تنفيذ", (dialog, which) ->
                        done.run(edit.getText().toString()))
                .setNegativeButton(LocaleController.getString(R.string.Cancel), null)
                .show();
    }

    private long parseLong(String value) {
        try {
            return Long.parseLong(value.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private void toast(Context ctx, String msg) {
        AndroidUtilities.runOnUIThread(() ->
                Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show());
        HokaStars.refreshState(() -> {
            if (listView != null) listView.adapter.update(true);
        });
    }
}
