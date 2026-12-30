package org.telegram.messenger.hoka;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * One direct conversation on the real hoka-chat Supabase project.
 * Send = POST /rest/v1/direct_messages; receive = poll the thread every
 * 3 seconds while visible (REST). No Telegram MTProto involved.
 */
public class HokaChatActivity extends Activity {
    private HokaApi.Session session;
    private String peerId;
    private String peerName;
    private LinearLayout messagesLayout;
    private ScrollView scroll;
    private EditText input;
    private String lastRenderedKey = "";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean polling;

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (!polling) return;
            load(false);
            handler.postDelayed(this, 3000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        session = HokaApi.loadSession(this);
        peerId = getIntent().getStringExtra("peer_id");
        peerName = getIntent().getStringExtra("peer_name");
        if (session == null || peerId == null) {
            finish();
            return;
        }
        if (peerName == null) peerName = "محادثة";
        buildUi();
        load(true);
    }

    @Override
    protected void onResume() {
        super.onResume();
        polling = true;
        handler.postDelayed(poll, 3000);
    }

    @Override
    protected void onPause() {
        super.onPause();
        polling = false;
        handler.removeCallbacks(poll);
    }

    private void buildUi() {
        LinearLayout root = HokaUi.column(this);
        root.setBackgroundColor(HokaUi.CHAT_BG);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        header.setBackgroundColor(0xFF17212B);
        header.setGravity(Gravity.CENTER_VERTICAL);
        int hp = HokaUi.dp(this, 12);
        header.setPadding(hp, HokaUi.dp(this, 10), hp, HokaUi.dp(this, 10));

        Button back = new Button(this);
        back.setText("→");
        back.setTextSize(20);
        back.setTextColor(Color.WHITE);
        back.setBackgroundColor(Color.TRANSPARENT);
        back.setMinWidth(0);
        back.setOnClickListener(v -> finish());
        header.addView(back);
        header.addView(HokaUi.avatar(this, peerName, peerId, 42));

        LinearLayout titles = HokaUi.column(this);
        LinearLayout.LayoutParams titlesLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        titlesLp.setMarginStart(HokaUi.dp(this, 10));
        titles.setLayoutParams(titlesLp);
        titles.addView(HokaUi.text(this, peerName, 17, Color.WHITE, true));
        titles.addView(HokaUi.text(this, "على خادم Hoka (Supabase)", 12, 0xFF7F91A4, false));
        header.addView(titles);
        root.addView(header);

        scroll = new ScrollView(this);
        messagesLayout = HokaUi.column(this);
        int mp = HokaUi.dp(this, 10);
        messagesLayout.setPadding(mp, mp, mp, mp);
        scroll.addView(messagesLayout);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        scroll.setLayoutParams(scrollLp);
        root.addView(scroll);

        LinearLayout composer = new LinearLayout(this);
        composer.setOrientation(LinearLayout.HORIZONTAL);
        composer.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        composer.setBackgroundColor(0xFF17212B);
        composer.setGravity(Gravity.CENTER_VERTICAL);
        int cp = HokaUi.dp(this, 8);
        composer.setPadding(cp, cp, cp, cp);

        input = new EditText(this);
        input.setHint("رسالة");
        input.setTextSize(16);
        input.setTextColor(Color.WHITE);
        input.setHintTextColor(0xFF7F91A4);
        input.setBackgroundColor(Color.TRANSPARENT);
        input.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        input.setLayoutParams(inputLp);
        composer.addView(input);

        Button send = new Button(this);
        send.setText("➤");
        send.setTextSize(18);
        send.setTextColor(HokaUi.BLUE);
        send.setBackgroundColor(Color.TRANSPARENT);
        send.setMinWidth(0);
        send.setOnClickListener(v -> sendMessage());
        composer.addView(send);
        root.addView(composer);

        setContentView(root);
    }

    private void load(boolean showErrors) {
        HokaApi.fetchThread(session, peerId, (messages, err) -> runOnUiThread(() -> {
            if (messages == null) {
                if (showErrors) Toast.makeText(this, "تعذر تحميل الرسائل: " + err, Toast.LENGTH_LONG).show();
                Log.w(HokaApi.TAG, "fetchThread failed: " + err);
                return;
            }
            render(messages);
        }));
    }

    private void render(JSONArray messages) {
        StringBuilder key = new StringBuilder();
        key.append(messages.length());
        if (messages.length() > 0) {
            key.append(':').append(messages.optJSONObject(messages.length() - 1).optString("id"));
        }
        if (key.toString().equals(lastRenderedKey)) return;
        lastRenderedKey = key.toString();

        messagesLayout.removeAllViews();
        if (messages.length() == 0) {
            TextView empty = HokaUi.text(this, "لا رسائل بعد — ابدأ المحادثة", 14, 0xFF7F91A4, false);
            HokaUi.center(empty);
            messagesLayout.addView(empty);
            return;
        }
        for (int i = 0; i < messages.length(); i++) {
            JSONObject m = messages.optJSONObject(i);
            if (m == null) continue;
            boolean mine = session.userId.equals(m.optString("sender_id"));
            messagesLayout.addView(bubble(m.optString("body", ""),
                    HokaChatsActivity.shortTime(m.optString("created_at", "")), mine));
        }
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    private View bubble(String body, String time, boolean mine) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        row.setGravity(mine ? Gravity.END : Gravity.START);

        LinearLayout box = HokaUi.column(this);
        box.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        box.setBackground(HokaUi.rounded(mine ? 0xFF2B5278 : 0xFF182533, 14, this));
        int p = HokaUi.dp(this, 10);
        box.setPadding(p, HokaUi.dp(this, 7), p, HokaUi.dp(this, 5));
        TextView bodyView = HokaUi.text(this, body, 16, Color.WHITE, false);
        bodyView.setMaxWidth(HokaUi.dp(this, 280));
        box.addView(bodyView);
        TextView timeView = HokaUi.text(this, time, 11, 0xFF7F91A4, false);
        timeView.setGravity(Gravity.END);
        box.addView(timeView);

        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        boxLp.topMargin = HokaUi.dp(this, 4);
        boxLp.bottomMargin = HokaUi.dp(this, 4);
        box.setLayoutParams(boxLp);
        row.addView(box);
        return row;
    }

    private void sendMessage() {
        String body = input.getText().toString().trim();
        if (body.isEmpty()) return;
        input.setText("");
        HokaApi.sendMessage(session, peerId, body, (row, err) -> runOnUiThread(() -> {
            if (row == null) {
                Toast.makeText(this, "فشل الإرسال: " + err, Toast.LENGTH_LONG).show();
                input.setText(body);
            } else {
                lastRenderedKey = "";
                load(false);
            }
        }));
    }
}
