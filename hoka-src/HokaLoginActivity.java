package org.telegram.messenger.hoka;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.credentials.Credential;
import androidx.credentials.CredentialManager;
import androidx.credentials.CredentialManagerCallback;
import androidx.credentials.GetCredentialRequest;
import androidx.credentials.GetCredentialResponse;
import androidx.credentials.exceptions.GetCredentialException;
import androidx.credentials.exceptions.NoCredentialException;

import com.google.android.libraries.identity.googleid.GetGoogleIdOption;
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential;

import java.util.concurrent.Executors;

/**
 * Replacement for Telegram's "Your phone number" page in this build.
 * Phone-number / MTProto login is removed from the runtime path; sign-in is
 * Google (Credential Manager account picker -> Supabase Auth ID-token grant,
 * with a browser OAuth fallback) or email + password, all against the real
 * hoka-chat Supabase project.
 */
public class HokaLoginActivity extends Activity {
    private TextView status;
    private ProgressBar progress;
    private EditText emailInput;
    private EditText passwordInput;
    private Button googleButton;
    private Button browserGoogleButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Log.d(HokaApi.TAG, "HokaLoginActivity opened; Telegram MTProto is disabled in this build");
        buildUi();
        handleDeepLink(getIntent());

        HokaApi.Session existing = HokaApi.loadSession(this);
        if (existing != null && existing.userId != null) {
            if (existing.expiresAtMs > System.currentTimeMillis() + 60_000) {
                goToChats(existing);
            } else if (existing.refreshToken != null) {
                setBusy(true, "جارٍ استعادة الجلسة…");
                HokaApi.refresh(existing, (s, err) -> runOnUiThread(() -> {
                    setBusy(false, null);
                    if (s != null) {
                        HokaApi.saveSession(this, s);
                        goToChats(s);
                    } else {
                        HokaApi.clearSession(this);
                        setStatus("انتهت الجلسة، سجّل الدخول من جديد.");
                    }
                }));
            }
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleDeepLink(intent);
    }

    /** wickedgram://login-callback#access_token=...&refresh_token=... */
    private void handleDeepLink(Intent intent) {
        if (intent == null || intent.getData() == null) return;
        Uri data = intent.getData();
        if (!"wickedgram".equals(data.getScheme())) return;
        String fragment = data.getFragment();
        if (fragment == null) return;
        String access = null, refresh = null;
        long expiresIn = 3600;
        for (String part : fragment.split("&")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            String k = part.substring(0, eq);
            String v = Uri.decode(part.substring(eq + 1));
            if (k.equals("access_token")) access = v;
            else if (k.equals("refresh_token")) refresh = v;
            else if (k.equals("expires_in")) {
                try { expiresIn = Long.parseLong(v); } catch (Exception ignored) {}
            }
        }
        if (access == null) return;
        setBusy(true, "جارٍ إكمال تسجيل الدخول بحساب Google…");
        HokaApi.Session s = HokaApi.sessionFromTokens(access, refresh, expiresIn);
        HokaApi.fetchUser(s, (full, err) -> runOnUiThread(() -> {
            if (full != null) finishLogin(full, null);
            else { setBusy(false, null); setStatus("فشل إكمال الدخول: " + err); }
        }));
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.WHITE);
        LinearLayout root = HokaUi.column(this);
        int pad = HokaUi.dp(this, 28);
        root.setPadding(pad, HokaUi.dp(this, 56), pad, pad);
        scroll.addView(root);

        TextView logo = HokaUi.text(this, "✈", 44, Color.WHITE, true);
        logo.setGravity(Gravity.CENTER);
        android.graphics.drawable.GradientDrawable circle = new android.graphics.drawable.GradientDrawable();
        circle.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        circle.setColor(HokaUi.BLUE);
        logo.setBackground(circle);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(HokaUi.dp(this, 92), HokaUi.dp(this, 92));
        logoLp.gravity = Gravity.CENTER_HORIZONTAL;
        logo.setLayoutParams(logoLp);
        root.addView(logo);

        TextView title = HokaUi.text(this, "رقم هاتفك", 24, HokaUi.TEXT, true);
        HokaUi.center(title);
        LinearLayout.LayoutParams titleLp = HokaUi.matchWrap();
        titleLp.topMargin = HokaUi.dp(this, 22);
        title.setLayoutParams(titleLp);
        root.addView(title);

        TextView subtitle = HokaUi.text(this,
                "تأكّد من رمز بلدك وأدخل رقم هاتفك.\nأو سجّل الدخول بحساب Google على خادم Hoka (Supabase).",
                15, HokaUi.MUTED, false);
        HokaUi.center(subtitle);
        LinearLayout.LayoutParams subLp = HokaUi.matchWrap();
        subLp.topMargin = HokaUi.dp(this, 10);
        subtitle.setLayoutParams(subLp);
        root.addView(subtitle);

        // --- Google sign-in: the requested button on the phone-number page ---
        googleButton = new Button(this);
        googleButton.setText("G   تسجيل الدخول بحساب Google");
        googleButton.setTextSize(16);
        googleButton.setTextColor(0xFF1F1F1F);
        googleButton.setAllCaps(false);
        googleButton.setBackground(HokaUi.roundedStroke(Color.WHITE, 0xFFDADCE0, 28, this));
        LinearLayout.LayoutParams gLp = HokaUi.matchWrap();
        gLp.height = HokaUi.dp(this, 54);
        gLp.topMargin = HokaUi.dp(this, 30);
        googleButton.setLayoutParams(gLp);
        googleButton.setOnClickListener(v -> signInWithGooglePicker());
        root.addView(googleButton);

        browserGoogleButton = new Button(this);
        browserGoogleButton.setText("تسجيل Google من المتصفح (بديل)");
        browserGoogleButton.setTextSize(14);
        browserGoogleButton.setTextColor(HokaUi.BLUE_DARK);
        browserGoogleButton.setAllCaps(false);
        browserGoogleButton.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout.LayoutParams bLp = HokaUi.matchWrap();
        bLp.topMargin = HokaUi.dp(this, 6);
        browserGoogleButton.setLayoutParams(bLp);
        browserGoogleButton.setOnClickListener(v -> {
            Log.d(HokaApi.TAG, "Opening Supabase Google OAuth in browser");
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(HokaApi.googleAuthorizeUrl())));
        });
        root.addView(browserGoogleButton);

        TextView divider = HokaUi.text(this, "— أو بالبريد الإلكتروني —", 13, HokaUi.MUTED, false);
        HokaUi.center(divider);
        LinearLayout.LayoutParams dLp = HokaUi.matchWrap();
        dLp.topMargin = HokaUi.dp(this, 18);
        divider.setLayoutParams(dLp);
        root.addView(divider);

        emailInput = input("البريد الإلكتروني", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        LinearLayout.LayoutParams eLp = HokaUi.matchWrap();
        eLp.topMargin = HokaUi.dp(this, 14);
        emailInput.setLayoutParams(eLp);
        root.addView(emailInput);

        passwordInput = input("كلمة المرور", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout.LayoutParams pLp = HokaUi.matchWrap();
        pLp.topMargin = HokaUi.dp(this, 12);
        passwordInput.setLayoutParams(pLp);
        root.addView(passwordInput);

        Button loginButton = new Button(this);
        loginButton.setText("تسجيل الدخول");
        loginButton.setTextSize(16);
        loginButton.setTextColor(Color.WHITE);
        loginButton.setAllCaps(false);
        loginButton.setBackground(HokaUi.rounded(HokaUi.BLUE, 12, this));
        LinearLayout.LayoutParams lLp = HokaUi.matchWrap();
        lLp.height = HokaUi.dp(this, 52);
        lLp.topMargin = HokaUi.dp(this, 18);
        loginButton.setLayoutParams(lLp);
        loginButton.setOnClickListener(v -> signInWithEmail(false));
        root.addView(loginButton);

        Button signUpButton = new Button(this);
        signUpButton.setText("إنشاء حساب جديد بالبريد");
        signUpButton.setTextSize(15);
        signUpButton.setTextColor(HokaUi.BLUE_DARK);
        signUpButton.setAllCaps(false);
        signUpButton.setBackgroundColor(Color.TRANSPARENT);
        signUpButton.setOnClickListener(v -> signInWithEmail(true));
        root.addView(signUpButton);

        progress = new ProgressBar(this);
        progress.setVisibility(View.GONE);
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        prLp.gravity = Gravity.CENTER_HORIZONTAL;
        prLp.topMargin = HokaUi.dp(this, 14);
        progress.setLayoutParams(prLp);
        root.addView(progress);

        status = HokaUi.text(this, "", 14, 0xFFD93025, false);
        HokaUi.center(status);
        LinearLayout.LayoutParams sLp = HokaUi.matchWrap();
        sLp.topMargin = HokaUi.dp(this, 12);
        status.setLayoutParams(sLp);
        root.addView(status);

        TextView footer = HokaUi.text(this,
                "الخادم: hoka-chat على Supabase — بدون سيرفرات Telegram",
                12, HokaUi.MUTED, false);
        HokaUi.center(footer);
        LinearLayout.LayoutParams fLp = HokaUi.matchWrap();
        fLp.topMargin = HokaUi.dp(this, 26);
        footer.setLayoutParams(fLp);
        root.addView(footer);

        setContentView(scroll);
    }

    private EditText input(String hint, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(type);
        e.setTextSize(16);
        e.setTextColor(HokaUi.TEXT);
        e.setHintTextColor(HokaUi.MUTED);
        e.setBackground(HokaUi.roundedStroke(Color.WHITE, 0xFFDADCE0, 12, this));
        int p = HokaUi.dp(this, 14);
        e.setPadding(p, p, p, p);
        e.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        return e;
    }

    private void setStatus(String s) {
        status.setText(s == null ? "" : s);
    }

    private void setBusy(boolean busy, String msg) {
        progress.setVisibility(busy ? View.VISIBLE : View.GONE);
        googleButton.setEnabled(!busy);
        if (msg != null) {
            status.setTextColor(HokaUi.MUTED);
            setStatus(msg);
        } else {
            status.setTextColor(0xFFD93025);
        }
    }

    // ------------------------------------------------------------- Google flow
    /** Native Google account picker (Credential Manager) -> ID token -> Supabase. */
    private void signInWithGooglePicker() {
        setBusy(true, "اختر حساب Google…");
        GetGoogleIdOption option = new GetGoogleIdOption.Builder()
                .setFilterByAuthorizedAccounts(false)
                .setServerClientId(HokaConfig.GOOGLE_WEB_CLIENT_ID)
                .setAutoSelectEnabled(false)
                .build();
        GetCredentialRequest request = new GetCredentialRequest.Builder()
                .addCredentialOption(option)
                .build();
        CredentialManager manager = CredentialManager.create(this);
        manager.getCredentialAsync(this, request, new CancellationSignal(),
                Executors.newSingleThreadExecutor(),
                new CredentialManagerCallback<GetCredentialResponse, GetCredentialException>() {
                    @Override
                    public void onResult(GetCredentialResponse result) {
                        Credential credential = result.getCredential();
                        if (GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL.equals(credential.getType())) {
                            try {
                                GoogleIdTokenCredential google = GoogleIdTokenCredential.createFrom(credential.getData());
                                String idToken = google.getIdToken();
                                String displayName = google.getDisplayName();
                                Log.d(HokaApi.TAG, "Google ID token received, exchanging with Supabase Auth");
                                HokaApi.signInWithGoogleIdToken(idToken, (s, err) -> runOnUiThread(() -> {
                                    if (s != null) finishLogin(s, displayName);
                                    else {
                                        setBusy(false, null);
                                        setStatus("رفض Supabase رمز Google: " + err);
                                    }
                                }));
                            } catch (Exception e) {
                                runOnUiThread(() -> {
                                    setBusy(false, null);
                                    setStatus("تعذر قراءة حساب Google: " + e.getMessage());
                                });
                            }
                        } else {
                            runOnUiThread(() -> {
                                setBusy(false, null);
                                setStatus("نوع بيانات اعتماد غير متوقع: " + credential.getType());
                            });
                        }
                    }

                    @Override
                    public void onError(GetCredentialException e) {
                        Log.w(HokaApi.TAG, "Credential Manager error: " + e.getType() + " " + e.getMessage());
                        runOnUiThread(() -> {
                            setBusy(false, null);
                            if (e instanceof NoCredentialException) {
                                setStatus("لا توجد حسابات Google على هذا الجهاز. أضف حسابًا من إعدادات Android، أو استخدم «تسجيل Google من المتصفح».");
                            } else {
                                setStatus("تعذر فتح اختيار حسابات Google (" + e.getType() + "). جرّب «تسجيل Google من المتصفح» بالأسفل.");
                            }
                        });
                    }
                });
    }

    private void signInWithEmail(boolean signUp) {
        String email = emailInput.getText().toString().trim();
        String password = passwordInput.getText().toString();
        if (email.isEmpty() || password.length() < 6) {
            setStatus("أدخل بريدًا صحيحًا وكلمة مرور من 6 أحرف على الأقل.");
            return;
        }
        setBusy(true, signUp ? "جارٍ إنشاء الحساب…" : "جارٍ تسجيل الدخول…");
        HokaApi.Callback<HokaApi.Session> cb = (s, err) -> runOnUiThread(() -> {
            if (s != null) finishLogin(s, null);
            else { setBusy(false, null); setStatus(err); }
        });
        if (signUp) HokaApi.signUp(email, password, email.split("@")[0], cb);
        else HokaApi.signInWithPassword(email, password, cb);
    }

    private void finishLogin(HokaApi.Session s, String displayName) {
        HokaApi.saveSession(this, s);
        setBusy(true, "تم الدخول، جارٍ تجهيز ملفك…");
        HokaApi.ensureProfile(s, displayName, (ok, err) -> runOnUiThread(() -> {
            setBusy(false, null);
            if (!Boolean.TRUE.equals(ok)) {
                Log.w(HokaApi.TAG, "ensureProfile failed: " + err);
            }
            goToChats(s);
        }));
    }

    private void goToChats(HokaApi.Session s) {
        Intent i = new Intent(this, HokaChatsActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(i);
        finish();
    }
}
