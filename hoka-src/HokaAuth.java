package org.telegram.messenger.hoka;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.CancellationSignal;
import android.util.Log;

import androidx.credentials.Credential;
import androidx.credentials.CredentialManager;
import androidx.credentials.CredentialManagerCallback;
import androidx.credentials.GetCredentialRequest;
import androidx.credentials.GetCredentialResponse;
import androidx.credentials.exceptions.GetCredentialException;
import androidx.credentials.exceptions.NoCredentialException;

import com.google.android.libraries.identity.googleid.GetGoogleIdOption;
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential;

import org.telegram.ui.LaunchActivity;

import java.util.concurrent.Executors;

/**
 * Google / Supabase sign-in logic for the original Telegram phone-number
 * page (org.telegram.ui.LoginActivity.PhoneView). There is no fabricated
 * login screen anymore: the original page hosts the Google button and
 * delegates here. All networking goes to the real hoka-chat Supabase
 * project; Telegram MTProto is never touched.
 */
public final class HokaAuth {
    private HokaAuth() {}

    public interface Callback {
        /** session != null on success; error is a user-facing Arabic message. */
        void onResult(HokaApi.Session session, String displayName, String error);
    }

    /** Native Google account picker (Credential Manager) -> ID token -> Supabase Auth. */
    public static void signInWithGooglePicker(Activity activity, Callback callback) {
        GetGoogleIdOption option = new GetGoogleIdOption.Builder()
                .setFilterByAuthorizedAccounts(false)
                .setServerClientId(HokaConfig.GOOGLE_WEB_CLIENT_ID)
                .setAutoSelectEnabled(false)
                .build();
        GetCredentialRequest request = new GetCredentialRequest.Builder()
                .addCredentialOption(option)
                .build();
        CredentialManager manager = CredentialManager.create(activity);
        manager.getCredentialAsync(activity, request, new CancellationSignal(),
                Executors.newSingleThreadExecutor(),
                new CredentialManagerCallback<GetCredentialResponse, GetCredentialException>() {
                    @Override
                    public void onResult(GetCredentialResponse result) {
                        Credential credential = result.getCredential();
                        if (GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL.equals(credential.getType())) {
                            try {
                                GoogleIdTokenCredential google = GoogleIdTokenCredential.createFrom(credential.getData());
                                String displayName = google.getDisplayName();
                                Log.d(HokaApi.TAG, "Google ID token received, exchanging with Supabase Auth (hoka-chat)");
                                HokaApi.signInWithGoogleIdToken(google.getIdToken(), (s, err) ->
                                        activity.runOnUiThread(() -> callback.onResult(s, displayName,
                                                s != null ? null : "رفض خادم Hoka رمز Google: " + err)));
                            } catch (Exception e) {
                                activity.runOnUiThread(() -> callback.onResult(null, null,
                                        "تعذر قراءة حساب Google: " + e.getMessage()));
                            }
                        } else {
                            activity.runOnUiThread(() -> callback.onResult(null, null,
                                    "نوع بيانات اعتماد غير متوقع: " + credential.getType()));
                        }
                    }

                    @Override
                    public void onError(GetCredentialException e) {
                        Log.w(HokaApi.TAG, "Credential Manager error: " + e.getType() + " " + e.getMessage());
                        activity.runOnUiThread(() -> {
                            if (e instanceof NoCredentialException) {
                                callback.onResult(null, null,
                                        "لا توجد حسابات Google على هذا الجهاز. أضف حسابًا من إعدادات Android، أو استخدم تسجيل Google من المتصفح.");
                            } else {
                                callback.onResult(null, null,
                                        "تعذر فتح اختيار حسابات Google (" + e.getType() + "). جرّب تسجيل Google من المتصفح.");
                            }
                        });
                    }
                });
    }

    /** Browser OAuth fallback: Supabase authorize -> wickedgram://login-callback. */
    public static void openBrowserOAuth(Activity activity) {
        Log.d(HokaApi.TAG, "Opening Supabase Google OAuth in browser (hoka-chat)");
        activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(HokaApi.googleAuthorizeUrl())));
    }

    /** Returns true if the intent was a wickedgram://login-callback deep link. */
    public static boolean handleDeepLink(Activity activity, Intent intent, Callback callback) {
        if (intent == null || intent.getData() == null) return false;
        Uri data = intent.getData();
        if (!"wickedgram".equals(data.getScheme()) || !"login-callback".equals(data.getHost())) return false;
        String fragment = data.getFragment();
        if (fragment == null) return true;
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
        if (access == null) {
            callback.onResult(null, null, "رجع المتصفح بدون جلسة. حاول مرة أخرى.");
            return true;
        }
        HokaApi.Session s = HokaApi.sessionFromTokens(access, refresh, expiresIn);
        HokaApi.fetchUser(s, (full, err) -> activity.runOnUiThread(() ->
                callback.onResult(full, null, full != null ? null : "فشل إكمال الدخول: " + err)));
        return true;
    }

    /** If a saved Supabase session exists (refreshing if needed), open the
     *  ORIGINAL Telegram dialogs page (MainTabsActivity/DialogsActivity). */
    public static void restoreSession(Activity activity) {
        HokaApi.Session existing = HokaApi.loadSession(activity);
        if (existing == null || existing.userId == null) return;
        if (existing.expiresAtMs > System.currentTimeMillis() + 60_000) {
            Log.d(HokaApi.TAG, "Saved Hoka session restored");
            goToOriginalDialogs(activity, existing, null);
        } else if (existing.refreshToken != null) {
            HokaApi.refresh(existing, (s, err) -> activity.runOnUiThread(() -> {
                if (s != null) {
                    HokaApi.saveSession(activity, s);
                    goToOriginalDialogs(activity, s, null);
                } else {
                    HokaApi.clearSession(activity);
                    Log.w(HokaApi.TAG, "Saved Hoka session expired: " + err);
                }
            }));
        }
    }

    /** Save session, make sure a profiles row exists, then open the
     *  ORIGINAL Telegram dialogs page with Supabase data fed into it. */
    public static void finishLogin(Activity activity, HokaApi.Session session, String displayName) {
        finishLogin(activity, session, displayName,
                org.telegram.messenger.UserConfig.selectedAccount);
    }

    /** Finish login into a specific account slot (multi-account): the
     *  session and Telegram user are saved for THAT slot, then the app
     *  switches to it so it appears in Settings accounts and is switchable. */
    public static void finishLogin(Activity activity, HokaApi.Session session,
                                   String displayName, int account) {
        HokaApi.saveSessionForAccount(activity, session, account);
        HokaApi.ensureProfile(session, displayName, (ok, err) -> activity.runOnUiThread(() -> {
            if (!Boolean.TRUE.equals(ok)) {
                Log.w(HokaApi.TAG, "ensureProfile failed: " + err);
            }
            HokaBridge.activateTelegramUser(activity, session, displayName, account);
            if (account != org.telegram.messenger.UserConfig.selectedAccount
                    && activity instanceof LaunchActivity) {
                Log.d(HokaApi.TAG, "Switching to added account slot " + account);
                ((LaunchActivity) activity).switchToAccount(account, true);
                HokaBridge.startSync(activity);
            } else {
                goToOriginalDialogs(activity, session, displayName);
            }
        }));
    }

    /**
     * Activate the original Telegram UI for this Hoka user, sync Supabase
     * profiles/messages into the original Telegram storage, and land on the
     * original DialogsActivity. The fabricated HokaChatsActivity /
     * HokaChatActivity screens are deleted; no handmade chat page remains.
     * If the original dialogs are already the root (session restore on
     * relaunch), just sync in place instead of restarting.
     */
    public static void goToOriginalDialogs(Activity activity, HokaApi.Session session, String displayName) {
        boolean wasActivated = org.telegram.messenger.UserConfig.getInstance(org.telegram.messenger.UserConfig.selectedAccount).isClientActivated();
        HokaBridge.activateTelegramUser(activity, session, displayName);
        HokaBridge.startSync(activity);
        boolean alreadyActivated = wasActivated && activity instanceof LaunchActivity
                && !((LaunchActivity) activity).hokaIsLoginRoot();
        if (alreadyActivated) {
            Log.d(HokaApi.TAG, "Original Telegram dialogs already root; syncing in place");
            return;
        }
        Log.d(HokaApi.TAG, "Opening original Telegram DialogsActivity (Hoka data)");
        HokaBridge.openOriginalDialogs(activity);
    }

    /** Back to the original Telegram phone-number page (LaunchActivity hosts it). */
    public static void goToLogin(Activity activity) {
        Intent i = new Intent(activity, LaunchActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        activity.startActivity(i);
        activity.finish();
    }
}
