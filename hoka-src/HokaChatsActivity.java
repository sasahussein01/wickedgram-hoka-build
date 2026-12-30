package org.telegram.messenger.hoka;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Chat list backed by the real hoka-chat Supabase project
 * (public.direct_messages grouped by peer + public.profiles for names).
 * Refreshes by polling every 5 seconds while visible (REST); the table is
 * also in the supabase_realtime publication, but this build does not open a
 * Realtime websocket yet.
 */
public class HokaChatsActivity extends Activity {
    private HokaApi.Session session;
    private LinearLayout list;
    private TextView headerSub;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean polling;
    private Map<String, JSONObject> profilesById = new HashMap<>();

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (!polling) return;
            load(false);
            handler.postDelayed(this, 5000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        session = HokaApi.loadSession(this);
        if (session == null || session.userId == null) {
            startActivity(new Intent(this, org.telegram.ui.LaunchActivity.class));
            finish();
            return;
        }
        buildUi();
        load(true);
        HokaUpdater.check(this); // forced-update check on every open
    }

    @Override
    protected void onResume() {
        super.onResume();
        HokaUpdater.onResume(this);
        polling = true;
        handler.postDelayed(poll, 5000);
    }

    @Override
    protected void onPause() {
        super.onPause();
        polling = false;
        handler.removeCallbacks(poll);
    }

    private void buildUi() {
        LinearLayout root = HokaUi.column(this);
        root.setBackgroundColor(Color.WHITE);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        header.setBackgroundColor(HokaUi.BLUE);
        header.setGravity(Gravity.CENTER_VERTICAL);
        int hp = HokaUi.dp(this, 16);
        header.setPadding(hp, HokaUi.dp(this, 14), hp, HokaUi.dp(this, 14));

        LinearLayout titles = HokaUi.column(this);
        TextView title = HokaUi.text(this, "Wickedgram — Hoka", 19, Color.WHITE, true);
        titles.addView(title);
        headerSub = HokaUi.text(this, session.email == null ? "" : session.email, 13, 0xFFD6EEFA, false);
        titles.addView(headerSub);
        LinearLayout.LayoutParams titlesLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        titles.setLayoutParams(titlesLp);
        header.addView(titles);

        Button newChat = headerButton("＋");
        newChat.setOnClickListener(v -> showNewChatDialog());
        header.addView(newChat);
        Button logout = headerButton("خروج");
        logout.setTextSize(14);
        logout.setOnClickListener(v -> {
            HokaApi.clearSession(this);
            Intent i = new Intent(this, org.telegram.ui.LaunchActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            startActivity(i);
            finish();
        });
        header.addView(logout);
        root.addView(header);

        ScrollView scroll = new ScrollView(this);
        list = HokaUi.column(this);
        scroll.addView(list);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        scroll.setLayoutParams(scrollLp);
        root.addView(scroll);

        setContentView(root);
    }

    private Button headerButton(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setTextSize(20);
        b.setTextColor(Color.WHITE);
        b.setAllCaps(false);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setMinWidth(0);
        b.setPadding(HokaUi.dp(this, 10), 0, HokaUi.dp(this, 10), 0);
        return b;
    }

    private void load(boolean showErrors) {
        HokaApi.fetchProfiles(session, (profiles, perr) -> {
            if (profiles != null) {
                Map<String, JSONObject> map = new HashMap<>();
                for (int i = 0; i < profiles.length(); i++) {
                    JSONObject p = profiles.optJSONObject(i);
                    if (p != null) map.put(p.optString("id"), p);
                }
                profilesById = map;
            }
            HokaApi.fetchMyMessages(session, (messages, merr) -> runOnUiThread(() -> {
                if (messages == null) {
                    if (showErrors) Toast.makeText(this, "تعذر تحميل المحادثات: " + merr, Toast.LENGTH_LONG).show();
                    Log.w(HokaApi.TAG, "fetchMyMessages failed: " + merr);
                    return;
                }
                render(messages);
            }));
        });
    }

    private String peerName(String peerId) {
        JSONObject p = profilesById.get(peerId);
        if (p != null) {
            String dn = p.optString("display_name", "");
            if (!dn.isEmpty() && !"null".equals(dn)) return dn;
            String un = p.optString("username", "");
            if (!un.isEmpty() && !"null".equals(un)) return un;
        }
        return "مستخدم " + peerId.substring(0, Math.min(6, peerId.length()));
    }

    private void render(JSONArray messages) {
        // messages arrive newest-first; keep first (latest) per peer, in order
        LinkedHashMap<String, JSONObject> latestByPeer = new LinkedHashMap<>();
        for (int i = 0; i < messages.length(); i++) {
            JSONObject m = messages.optJSONObject(i);
            if (m == null) continue;
            String sender = m.optString("sender_id");
            String receiver = m.optString("receiver_id");
            String peer = sender.equals(session.userId) ? receiver : sender;
            if (!latestByPeer.containsKey(peer)) latestByPeer.put(peer, m);
        }
        list.removeAllViews();
        if (latestByPeer.isEmpty()) {
            TextView empty = HokaUi.text(this,
                    "لا محادثات بعد.\nاضغط ＋ لبدء محادثة مع مستخدم مسجّل على خادم Hoka.",
                    15, HokaUi.MUTED, false);
            HokaUi.center(empty);
            empty.setPadding(HokaUi.dp(this, 24), HokaUi.dp(this, 48), HokaUi.dp(this, 24), 0);
            list.addView(empty);
            return;
        }
        for (Map.Entry<String, JSONObject> e : latestByPeer.entrySet()) {
            String peerId = e.getKey();
            JSONObject m = e.getValue();
            String name = peerName(peerId);
            String body = m.optString("body", "");
            boolean mine = session.userId.equals(m.optString("sender_id"));
            list.addView(chatRow(peerId, name, (mine ? "أنت: " : "") + body, shortTime(m.optString("created_at", ""))));
        }
    }

    private View chatRow(String peerId, String name, String preview, String time) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int p = HokaUi.dp(this, 14);
        row.setPadding(p, HokaUi.dp(this, 10), p, HokaUi.dp(this, 10));
        row.setBackgroundColor(Color.WHITE);
        row.setOnClickListener(v -> openChat(peerId, name));

        row.addView(HokaUi.avatar(this, name, peerId, 52));

        LinearLayout texts = HokaUi.column(this);
        LinearLayout.LayoutParams textsLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        textsLp.setMarginStart(HokaUi.dp(this, 12));
        texts.setLayoutParams(textsLp);
        texts.addView(HokaUi.text(this, name, 16, HokaUi.TEXT, true));
        TextView prev = HokaUi.text(this, preview, 14, HokaUi.MUTED, false);
        prev.setMaxLines(1);
        prev.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(prev);
        row.addView(texts);

        TextView t = HokaUi.text(this, time, 12, HokaUi.MUTED, false);
        row.addView(t);

        LinearLayout wrapper = HokaUi.column(this);
        wrapper.addView(row);
        View divider = new View(this);
        divider.setBackgroundColor(0xFFF0F0F0);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, HokaUi.dp(this, 1));
        dLp.setMarginStart(HokaUi.dp(this, 78));
        divider.setLayoutParams(dLp);
        wrapper.addView(divider);
        return wrapper;
    }

    private void showNewChatDialog() {
        List<String> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (Map.Entry<String, JSONObject> e : profilesById.entrySet()) {
            if (e.getKey().equals(session.userId)) continue;
            ids.add(e.getKey());
            names.add(peerName(e.getKey()));
        }
        if (ids.isEmpty()) {
            Toast.makeText(this, "لا مستخدمين آخرين على الخادم بعد", Toast.LENGTH_LONG).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("محادثة جديدة")
                .setItems(names.toArray(new String[0]), (dialog, which) ->
                        openChat(ids.get(which), names.get(which)))
                .show();
    }

    private void openChat(String peerId, String name) {
        Intent i = new Intent(this, HokaChatActivity.class);
        i.putExtra("peer_id", peerId);
        i.putExtra("peer_name", name);
        startActivity(i);
    }

    static String shortTime(String iso) {
        // 2026-12-30T15:04:05.123+00:00 -> 15:04 (server time as-is)
        if (iso != null && iso.length() >= 16 && iso.charAt(10) == 'T') {
            return iso.substring(11, 16);
        }
        return "";
    }
}
