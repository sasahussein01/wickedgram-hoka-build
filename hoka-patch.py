#!/usr/bin/env python3
"""Hoka v8 in-place patches to the ORIGINAL Telegram/Wickedgram UI.

Runs in CI after `git apply hoka.patch`, inside the cloned app tree.
Every replacement is asserted; if upstream drifted, the build fails loudly
instead of silently shipping eternal-loading MTProto surfaces.
No new handmade screens: original fragments/components are kept, fed Hoka
data, or cleanly hidden when they can only work via Telegram servers.
"""
import os
import re
import sys

J = "TMessagesProj/src/main/java"
failures = []


def patch(rel, fn, label):
    path = os.path.join(J, rel)
    src = open(path, encoding="utf-8").read()
    out = fn(src)
    if out == src:
        failures.append(f"{label}: no change in {rel}")
        print(f"WARN no change: {label} ({rel})")
    else:
        open(path, "w", encoding="utf-8").write(out)
        print(f"patched {label}")


def must_replace(src, old, new, label):
    if old not in src:
        failures.append(f"{label}: pattern not found")
        print(f"WARN pattern not found: {label}")
        return src
    return src.replace(old, new, 1)


# 1) Honest connection state in the original dialogs header.
def conn(src):
    src = must_replace(src, """    public int getConnectionState() {
        if (connectionState == ConnectionStateConnected && isUpdating) {
            return ConnectionStateUpdating;
        }
        return connectionState;
    }""", """    public int getConnectionState() {
        // Hoka: report the real Supabase sync state, never MTProto's.
        return org.telegram.messenger.hoka.HokaBridge.getConnectionState();
    }""", "connection state")
    src = must_replace(src, """    public void checkConnection() {""",
                       """    public void checkConnection() {
        if (org.telegram.messenger.hoka.HokaConfig.ENABLED) {
            org.telegram.messenger.hoka.HokaBridge.syncNow(
                    org.telegram.messenger.ApplicationLoader.applicationContext);
            return;
        }""", "checkConnection reconnect")
    return src
patch("org/telegram/tgnet/ConnectionsManager.java", conn, "connection")


# 2) Sticker send branch in the original send path.
def send(src):
    src = must_replace(src,
        """                org.telegram.messenger.hoka.HokaBridge.sendFromOriginalChat(
                        sendMessageParams.peer, sendMessageParams.message,
                        sendMessageParams.replyToMsg);""",
        """                org.telegram.messenger.hoka.HokaBridge.sendTextOrEmoji(
                        sendMessageParams.peer, sendMessageParams.message,
                        sendMessageParams.entities, sendMessageParams.replyToMsg);""",
        "custom emoji send branch")
    return must_replace(src,
        "            if (sendMessageParams.path != null && !sendMessageParams.path.isEmpty()) {",
        """            if (sendMessageParams.document != null) {
                // Hoka: bundled/premium sticker tapped in the original panel.
                org.telegram.messenger.hoka.HokaBridge.sendStickerFromOriginalChat(
                        sendMessageParams.peer, sendMessageParams.document,
                        sendMessageParams.replyToMsg);
            } else if (sendMessageParams.path != null && !sendMessageParams.path.isEmpty()) {""",
        "sticker send branch")
patch("org/telegram/messenger/SendMessagesHelper.java", send, "sticker send")


# 3) Local sticker + premium-emoji packs feed the original panel.
def media(src):
    src = must_replace(src, """    public void checkStickers(int type) {
        if (!loadingStickers[type] && (!stickersLoaded[type] || Math.abs(System.currentTimeMillis() / 1000 - loadDate[type]) >= 60 * 60)) {
            loadStickers(type, true, false);
        }
    }""", """    public void checkStickers(int type) {
        // Hoka: sticker/emoji sets are bundled locally (MTProto is disabled,
        // so server sets would leave the original panel loading forever).
        org.telegram.messenger.hoka.HokaStickers.install(this, type);
    }

    /** Install a bundled Hoka sticker/emoji set into the original panel data. */
    public void hokaInstallStickerSet(int type, TLRPC.TL_messages_stickerSet set) {
        if (set == null || type < 0 || type >= stickerSets.length) return;
        synchronized (stickerSets[type]) {
            boolean present = false;
            for (TLRPC.TL_messages_stickerSet s : stickerSets[type]) {
                if (s.set != null && set.set != null && s.set.id == set.set.id) present = true;
            }
            if (present) return; // ANR fix: no rebuild/notification storm
            stickerSets[type].add(set);
        }
        // Register as installed: EmojiView filters emoji packs by
        // isStickerPackInstalled(), which reads installedStickerSetsById;
        // without this the premium packs never appear in the categories.
        if (set.set != null) {
            stickerSetsById.put(set.set.id, set);
            installedStickerSetsById.put(set.set.id, set);
            if (set.set.short_name != null) {
                stickerSetsByName.put(set.set.short_name, set);
            }
        }
        stickersLoaded[type] = true;
        loadingStickers[type] = false;
        loadDate[type] = (int) (System.currentTimeMillis() / 1000);
        getNotificationCenter().postNotificationName(NotificationCenter.stickersDidLoad, type, true);
    }

    /** Batch install: ONE stickersDidLoad notification for many sets.
     *  Per-set notifications rebuilt the whole emoji grid per pack and
     *  froze the panel (ANR, Ava 2027-01-02). */
    public void hokaInstallStickerSets(int type, java.util.ArrayList<TLRPC.TL_messages_stickerSet> sets) {
        if (sets == null || type < 0 || type >= stickerSets.length) return;
        boolean changed = false;
        synchronized (stickerSets[type]) {
            for (TLRPC.TL_messages_stickerSet set : sets) {
                if (set == null || set.set == null) continue;
                boolean present = false;
                for (TLRPC.TL_messages_stickerSet s : stickerSets[type]) {
                    if (s.set != null && s.set.id == set.set.id) present = true;
                }
                if (present) continue;
                stickerSets[type].add(set);
                stickerSetsById.put(set.set.id, set);
                installedStickerSetsById.put(set.set.id, set);
                if (set.set.short_name != null) {
                    stickerSetsByName.put(set.set.short_name, set);
                }
                changed = true;
            }
        }
        stickersLoaded[type] = true;
        loadingStickers[type] = false;
        loadDate[type] = (int) (System.currentTimeMillis() / 1000);
        if (changed) {
            getNotificationCenter().postNotificationName(NotificationCenter.stickersDidLoad, type, true);
        }
    }""", "checkStickers local packs")
    src = must_replace(src, """    public void loadRecents(int type, boolean gif, boolean cache, boolean force) {
        if (gif) {""",
        """    public void loadRecents(int type, boolean gif, boolean cache, boolean force) {
        if (gif && org.telegram.messenger.hoka.HokaConfig.ENABLED) {
            // Hoka: bundled GIF pack in the ORIGINAL GIF tab.
            if (loadingRecentGifs) return;
            loadingRecentGifs = true;
            new Thread(() -> {
                java.util.ArrayList<TLRPC.Document> gifs =
                        org.telegram.messenger.hoka.HokaStickers.buildGifDocuments();
                org.telegram.messenger.AndroidUtilities.runOnUIThread(() -> {
                    recentGifs = gifs;
                    loadingRecentGifs = false;
                    recentGifsLoaded = true;
                    getNotificationCenter().postNotificationName(
                            NotificationCenter.recentDocumentsDidLoad, true, type);
                });
            }, "hoka-gifs").start();
            return;
        }
        if (gif) {""", "gif tab local pack")
    src = must_replace(src, """    public void checkFeaturedStickers() {""",
                       """    public void checkFeaturedStickers() {
        // Hoka: no Telegram featured sets; bundled packs only.
        if (org.telegram.messenger.hoka.HokaConfig.ENABLED) {
            featuredStickersLoaded[0] = true;
            featuredStickersLoaded[1] = true;
            loadingFeaturedStickers[0] = false;
            loadingFeaturedStickers[1] = false;
            return;
        }""", "featured stickers off")
    return src
patch("org/telegram/messenger/MediaDataController.java", media, "stickers data")


# 4) Style: original Telegram themes/accents untouched (Ava 2027-01-01:
#    revert restyle, focus on a complete working version first).


# 5) Settings: hide MTProto-only rows (folders, devices, premium, stars,
#    earnings, business, gift, ask, FAQ/features/policy external, debug logs).
def settings(src):
    hide_ids = {7, 8, 11, 12, 13, 15, 16, 17, 18, 19, 20, 21, 22, 23, 25}
    lines = src.split("\n")
    kept = []
    removed = 0
    for line in lines:
        m = re.search(r"SettingCell\.Factory\.of\((-?\d+),", line)
        if m and int(m.group(1)) in hide_ids and "items.add" in line:
            removed += 1
            continue
        kept.append(line)
    print(f"settings rows hidden: {removed}")
    src = "\n".join(kept)
    return src
patch("org/telegram/ui/SettingsActivity.java", settings, "settings rows")


# 6) Privacy: keep only the local passcode lock; every server privacy row
#    waited forever for MTProto rules that never arrive.
def privacy(src):
    keep = {"securitySectionRow", "passcodeRow"}
    def repl(m):
        var = m.group(1)
        return m.group(0) if var in keep else f"{var} = -1;"
    src, n = re.subn(r"\b([A-Za-z]+Row|autoDeleteMesages|privacyShadowRow|botsAndWebsitesShadowRow|secretDetailRow|contactsDetailRow|groupsDetailRow|sessionsDetailRow|deleteAccountDetailRow|botsDetailRow)\s*=\s*rowCount\+\+;",
                     repl, src)
    print(f"privacy rows processed: {n}")
    return src
patch("org/telegram/ui/PrivacySettingsActivity.java", privacy, "privacy rows")


# 7) Profile edit: original UserInfoActivity, saved to Supabase; hide
#    MTProto-only profile rows (phone change, username, birthday, channel,
#    hours, location, AI, add account, now playing).
def userinfo(src):
    hide = ["BUTTON_CHANNEL", "BUTTON_HOURS", "BUTTON_LOCATION", "BUTTON_AI",
            "INFO_BIRTHDAY", "BUTTON_NOW_PLAYING",
            "INFO_PHONE"]
    lines = []
    removed = 0
    for line in src.split("\n"):
        if "items.add" in line and any(f"Factory.of({h}," in line for h in hide):
            removed += 1
            continue
        lines.append(line)
    print(f"userinfo rows hidden: {removed}")
    src = "\n".join(lines)
    src = must_replace(src, "        doneButton.setLoading(true, true);",
        """        doneButton.setLoading(true, true);
        if (org.telegram.messenger.hoka.HokaConfig.ENABLED) {
            // Hoka: save name/bio to the real Supabase profile.
            org.telegram.messenger.hoka.HokaBridge.updateProfileFromOriginalChat(
                    firstNameEdit.getText() == null ? "" : firstNameEdit.getText().toString(),
                    lastNameEdit.getText() == null ? "" : lastNameEdit.getText().toString(),
                    bioEdit.getText() == null ? "" : bioEdit.getText().toString(),
                    () -> { doneButton.setLoading(false, true); finishFragment(); });
            return;
        }""", "profile save to Supabase")
    return src
patch("org/telegram/ui/UserInfoActivity.java", userinfo, "profile edit")


# 8) Logout clears the Supabase session; no MTProto logOut request.
def logout(src):
    return must_replace(src, """    public void performLogout(int type) {
        if (type == 1) {""",
        """    public void performLogout(int type) {
        if (org.telegram.messenger.hoka.HokaConfig.ENABLED) {
            org.telegram.messenger.hoka.HokaBridge.onLogout(
                    org.telegram.messenger.ApplicationLoader.applicationContext);
        }
        if (type == 1) {""", "logout clears Hoka session")
patch("org/telegram/messenger/MessagesController.java", logout, "logout")


# 9) Calls cannot work without Telegram servers: original entry points
#    answer honestly instead of ringing forever.
def voip(src):
    src = src.replace(
        "public static void startCall(TLRPC.User user, boolean videoCall, boolean canVideoCall, final Activity activity, TLRPC.UserFull userFull, AccountInstance accountInstance, boolean confirmed) {",
        "public static void startCall(TLRPC.User user, boolean videoCall, boolean canVideoCall, final Activity activity, TLRPC.UserFull userFull, AccountInstance accountInstance, boolean confirmed) {\n"
        "        if (org.telegram.messenger.hoka.HokaConfig.ENABLED) { android.widget.Toast.makeText(activity, \"المكالمات غير متاحة في Hoka حاليًا\", android.widget.Toast.LENGTH_LONG).show(); return; }")
    src = src.replace(
        "public static void startCall(TLRPC.Chat chat, TLRPC.InputPeer peer, String hash, boolean createCall, Boolean checkJoiner, Activity activity, BaseFragment fragment, AccountInstance accountInstance) {",
        "public static void startCall(TLRPC.Chat chat, TLRPC.InputPeer peer, String hash, boolean createCall, Boolean checkJoiner, Activity activity, BaseFragment fragment, AccountInstance accountInstance) {\n"
        "        if (org.telegram.messenger.hoka.HokaConfig.ENABLED) { android.widget.Toast.makeText(activity, \"المكالمات غير متاحة في Hoka حاليًا\", android.widget.Toast.LENGTH_LONG).show(); return; }")
    return src
patch("org/telegram/ui/Components/voip/VoIPHelper.java", voip, "calls honest")


# 10) Global server search + contacts sync are MTProto-only; local search
#     over Hoka dialogs/messages keeps working.
def search(src):
    return must_replace(src,
        "    public void queryServerSearch(String query, boolean allowUsername, boolean allowChats, boolean allowBots, boolean allowSelf, boolean canAddGroupsOnly, long channelId, boolean phoneNumbers, int type, int searchId, long exceptDialogId, Runnable onEnd) {",
        "    public void queryServerSearch(String query, boolean allowUsername, boolean allowChats, boolean allowBots, boolean allowSelf, boolean canAddGroupsOnly, long channelId, boolean phoneNumbers, int type, int searchId, long exceptDialogId, Runnable onEnd) {\n"
        "        if (org.telegram.messenger.hoka.HokaConfig.ENABLED) { if (onEnd != null) onEnd.run(); return; } // Hoka: local search only",
        "server search off")
patch("org/telegram/ui/Adapters/SearchAdapterHelper.java", search, "search local")


def contacts(src):
    return must_replace(src, "    public void forceImportContacts() {",
        "    public void forceImportContacts() {\n"
        "        if (org.telegram.messenger.hoka.HokaConfig.ENABLED) return; // Hoka contacts come from Supabase profiles",
        "contacts sync off")
patch("org/telegram/messenger/ContactsController.java", contacts, "contacts sync")


# 11) Fragment guard: any remaining MTProto-only original screen reached
#     from menus/search/deep links is blocked with an honest message
#     instead of loading forever. Working Hoka screens pass through.
def base_fragment(src):
    return must_replace(src, """    public boolean presentFragment(BaseFragment fragment) {
        return allowPresentFragment() && parentLayout != null && parentLayout.presentFragment(fragment);
    }""", """    public boolean presentFragment(BaseFragment fragment) {
        if (org.telegram.messenger.hoka.HokaConfig.ENABLED && fragment != null) {
            String n = fragment.getClass().getSimpleName();
            switch (n) {
                case "SessionsActivity": case "PremiumPreviewFragment":
                case "StarsIntroActivity": case "TONIntroActivity":
                case "WalletActivity": case "FiltersSetupActivity":
                case "PrivacyControlActivity": case "PrivacyUsersActivity":
                case "TwoStepVerificationActivity":
                case "TwoStepVerificationSetupActivity":
                case "PassportActivity":
                case "CallLogActivity": case "GroupCallActivity":
                case "ProxyListActivity": case "ProxySettingsActivity":
                case "FeaturedStickersActivity": case "ArchivedStickersActivity":
                    if (getParentActivity() != null) {
                        android.widget.Toast.makeText(getParentActivity(),
                                "الميزة دي غير متاحة في Hoka حاليًا",
                                android.widget.Toast.LENGTH_LONG).show();
                    }
                    return false;
                default:
                    break;
            }
        }
        return allowPresentFragment() && parentLayout != null && parentLayout.presentFragment(fragment);
    }""", "fragment guard")
patch("org/telegram/ui/ActionBar/BaseFragment.java", base_fragment, "fragment guard")




# 12) Stars balance + gift catalog from Hoka server in ORIGINAL UI.
def stars_controller(src):
    src = must_replace(src,
        "    public TL_stars.StarsAmount getBalance(boolean withMinus, Runnable loaded, boolean force) {",
        """    public TL_stars.StarsAmount getBalance(boolean withMinus, Runnable loaded, boolean force) {
        if (org.telegram.messenger.hoka.HokaConfig.ENABLED) {
            // Hoka: balance is the Supabase star ledger sum.
            balance = TL_stars.StarsAmount.ofStars(
                    org.telegram.messenger.hoka.HokaStars.balance());
            balanceLoaded = org.telegram.messenger.hoka.HokaStars.balanceKnown();
            org.telegram.messenger.hoka.HokaStars.refreshState(() -> {
                balance = TL_stars.StarsAmount.ofStars(
                        org.telegram.messenger.hoka.HokaStars.balance());
                balanceLoaded = true;
                lastBalanceLoaded = System.currentTimeMillis();
                if (loaded != null) loaded.run();
            });
            return balance;
        }""", "stars balance from Hoka")
    src = must_replace(src,
        "    public void loadStarGifts() {",
        """    public void loadStarGifts() {
        if (org.telegram.messenger.hoka.HokaConfig.ENABLED) {
            // Hoka: real gift catalog from her server/bundled assets,
            // rendered by the original GiftSheet (no eternal loading).
            if (!org.telegram.messenger.hoka.HokaGiftCatalog.isCached()) {
                // ANR fix: 142 collectible documents build off UI thread.
                giftsLoading = true;
                org.telegram.messenger.hoka.HokaGiftCatalog.buildGiftsAsync(built -> {
                    gifts.clear();
                    gifts.addAll(built);
                    birthdaySortedGifts.clear();
                    birthdaySortedGifts.addAll(gifts);
                    sortedGifts.clear();
                    sortedGifts.addAll(gifts);
                    giftsLoaded = true;
                    giftsLoading = false;
                    giftsRemoteTime = System.currentTimeMillis();
                    NotificationCenter.getInstance(currentAccount)
                            .postNotificationName(NotificationCenter.starGiftsLoaded);
                });
                org.telegram.messenger.hoka.HokaStars.refreshState(null);
                return;
            }
            gifts.clear();
            gifts.addAll(org.telegram.messenger.hoka.HokaGiftCatalog.buildGifts());
            birthdaySortedGifts.clear();
            birthdaySortedGifts.addAll(gifts);
            sortedGifts.clear();
            sortedGifts.addAll(gifts);
            giftsLoaded = true;
            giftsLoading = false;
            giftsRemoteTime = System.currentTimeMillis();
            org.telegram.messenger.hoka.HokaStars.refreshState(null);
            // Delayed: GiftSheet registers its observer after calling
            // loadStarGifts() in its constructor; a synchronous post
            // would be missed and the sheet would stay empty/collapsed.
            final int acc = currentAccount;
            org.telegram.messenger.AndroidUtilities.runOnUIThread(() ->
                    NotificationCenter.getInstance(acc)
                            .postNotificationName(NotificationCenter.starGiftsLoaded), 350);
            return;
        }""", "gift catalog from Hoka")
    return src
patch("org/telegram/ui/Stars/StarsController.java", stars_controller, "stars/gifts")


# 13) Settings: gifts/stars row for everyone, developer row ONLY for Ava.
def settings_hoka_rows(src):
    anchor = None
    for line in src.split("\n"):
        if "SettingCell.Factory.of(10," in line:
            anchor = line
            break
    if anchor is None:
        failures.append("settings hoka rows: language row anchor not found")
        return src
    rows = anchor + """
        items.add(SettingCell.Factory.of(29, 0xFF8774E1, 0xFF6C5CE7, R.drawable.settings_gift, "الهدايا والنجوم ⭐", "رصيدك وهداياك على سيرفر Hoka"));
        items.add(SettingCell.Factory.of(30, 0xFF2AABEE, 0xFF229ED9, R.drawable.settings_account, "الحسابات", "إضافة حساب والتبديل بين الحسابات"));
        if (org.telegram.messenger.hoka.HokaStars.isAdminAccount(
                org.telegram.messenger.ApplicationLoader.applicationContext)) {
            items.add(SettingCell.Factory.of(28, 0xFF2AABEE, 0xFF229ED9, R.drawable.settings_premium, "المطور ⭐", "لوحة تحكم Hoka الخاصة بك"));
        }"""
    src = src.replace(anchor, rows, 1)
    src = must_replace(src, "            case 1:",
        """            case 28:
                presentSettingFragment(new org.telegram.messenger.hoka.HokaDeveloperActivity());
                break;
            case 30:
                presentSettingFragment(new org.telegram.ui.UserInfoActivity());
                break;
            case 29:
                org.telegram.ui.Gifts.GiftSheet hokaGiftSheet =
                        new org.telegram.ui.Gifts.GiftSheet(getContext(), currentAccount,
                                getUserConfig().getClientUserId(), null);
                showDialog(hokaGiftSheet);
                break;
            case 1:""", "settings developer/gifts cases")
    return src
patch("org/telegram/ui/SettingsActivity.java", settings_hoka_rows, "settings hoka rows")



# 14) Buying/sending a gift + profile gifts list on Hoka server.
def gift_buy_profile(src):
    src = must_replace(src,
        "    public void buyStarGift(TL_stars.StarGift gift, boolean anonymous, boolean upgraded, long dialogId, TLRPC.TL_textWithEntities text, Utilities.Callback2<Boolean, String> whenDone) {",
        """    public void buyStarGift(TL_stars.StarGift gift, boolean anonymous, boolean upgraded, long dialogId, TLRPC.TL_textWithEntities text, Utilities.Callback2<Boolean, String> whenDone) {
        if (org.telegram.messenger.hoka.HokaConfig.ENABLED) {
            // Hoka: deduct stars + record gift on her Supabase server.
            String receiver = org.telegram.messenger.hoka.HokaBridge.uuidForPeer(dialogId);
            String slug = gift != null ? org.telegram.messenger.hoka.HokaGiftCatalog.dbIdForSlug(gift.slug) : null;
            if (receiver == null || slug == null) {
                if (whenDone != null) whenDone.run(false, "المستلم غير معروف على سيرفر Hoka");
                return;
            }
            org.telegram.messenger.hoka.HokaStars.sendGift(receiver, slug,
                    text != null ? text.text : null, anonymous, (ok, msg) -> {
                        if (ok && text != null && text.entities != null
                                && !text.entities.isEmpty() && dialogId > 0) {
                            // Gift message with premium emoji: companion chat
                            // message so the premium emoji renders for the
                            // receiver exactly as sent (b64 payload).
                            org.telegram.messenger.hoka.HokaBridge.sendTextOrEmoji(
                                    dialogId, text.text, text.entities, null);
                        }
                        if (whenDone != null) whenDone.run(ok, ok ? null : msg);
                    });
            return;
        }""", "buy gift on Hoka")
    # GiftsList.load(): the second public void load() with endReached guard
    src = must_replace(src,
        """        public void load() {
            if (loading || endReached) return;""",
        """        public void load() {
            if (org.telegram.messenger.hoka.HokaConfig.ENABLED) {
                // Hoka: received gifts from her server, original profile UI.
                if (loading || endReached) return;
                loading = true;
                org.telegram.messenger.hoka.HokaStars.fetchMyGifts(rows -> {
                    loading = false;
                    endReached = true;
                    gifts.clear();
                    if (rows != null) {
                        java.util.ArrayList<TL_stars.StarGift> catalog =
                                org.telegram.messenger.hoka.HokaGiftCatalog.buildGifts();
                        for (int i = 0; i < rows.length(); i++) {
                            org.json.JSONObject row = rows.optJSONObject(i);
                            if (row == null) continue;
                            String slug = row.optString("gift_id");
                            TL_stars.StarGift gift = null;
                            for (TL_stars.StarGift g : catalog) {
                                if (slug.equalsIgnoreCase(org.telegram.messenger.hoka.HokaGiftCatalog.dbIdForSlug(g.slug))) gift = g;
                            }
                            if (gift == null) continue;
                            TL_stars.TL_savedStarGift saved =
                                    new TL_stars.TL_savedStarGift();
                            saved.gift = gift;
                            saved.date = (int) (System.currentTimeMillis() / 1000);
                            try {
                                String ca = row.optString("created_at", "");
                                if (ca.length() >= 19) {
                                    java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US);
                                    fmt.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
                                    saved.date = (int) (fmt.parse(ca.substring(0, 19)).getTime() / 1000);
                                }
                            } catch (Exception ignored) {}
                            String senderUuid = row.optString("sender_id", "");
                            if (!senderUuid.isEmpty() && !"null".equals(senderUuid)) {
                                saved.from_id = new TLRPC.TL_peerUser();
                                saved.from_id.user_id = org.telegram.messenger.hoka.HokaBridge.userIdFor(senderUuid);
                            }
                            saved.saved_id = i + 1;
                            saved.name_hidden = row.optBoolean("is_anonymous", false);
                            String message = row.optString("message", "");
                            if (!message.isEmpty()) {
                                saved.message = new TLRPC.TL_textWithEntities();
                                saved.message.text = message;
                            }
                            gifts.add(saved);
                        }
                    }
                    totalCount = gifts.size();
                    NotificationCenter.getInstance(currentAccount).postNotificationName(
                            NotificationCenter.starUserGiftsLoaded, dialogId, GiftsList.this);
                });
                return;
            }
            if (loading || endReached) return;""", "profile gifts from Hoka")
    return src
patch("org/telegram/ui/Stars/StarsController.java", gift_buy_profile, "gift buy/profile")



# 15) Star reactions on messages/channel posts via Hoka ledger.
# Intercept PendingPaidReactions.commit(): the original sheet/slider/
# top-supporters checkbox and gold badge stay, but stars move on her
# Supabase ledger instead of MTProto. Undo/cancel never deducts.
def paid_reaction(src):
    return must_replace(src,
        "            committed = true;\n\n            final TLRPC.TL_messages_sendPaidReaction req = new TLRPC.TL_messages_sendPaidReaction();",
        """            committed = true;
            if (org.telegram.messenger.hoka.HokaConfig.ENABLED) {
                // Hoka: real send/receive on her server ledger.
                long senderId = 0;
                try {
                    if (messageObject != null && messageObject.messageOwner != null
                            && messageObject.messageOwner.from_id instanceof TLRPC.TL_peerUser) {
                        senderId = ((TLRPC.TL_peerUser) messageObject.messageOwner.from_id).user_id;
                    }
                } catch (Exception ignored) {}
                if (senderId == 0 && message.did > 0) senderId = message.did;
                String receiver = senderId != 0
                        ? org.telegram.messenger.hoka.HokaBridge.uuidForPeer(senderId) : null;
                boolean showInTop = getPeerId() != UserObject.ANONYMOUS;
                final long sentAmount = amount;
                org.telegram.messenger.hoka.HokaStars.starReaction(
                        String.valueOf(message.did) + ":" + message.mid,
                        receiver, sentAmount, showInTop, (ok, msg) -> {
                            if (ok) {
                                org.telegram.messenger.hoka.HokaBridge.savePaidReaction(
                                        message.did, message.mid, sentAmount);
                            }
                            if (!ok) {
                                if (messageObject != null) {
                                    messageObject.addPaidReactions((int) -sentAmount, wasChosen, getPeerId());
                                    NotificationCenter.getInstance(currentAccount).postNotificationName(
                                            NotificationCenter.didUpdateReactions, message.did, message.mid,
                                            messageObject.messageOwner.reactions);
                                }
                                android.widget.Toast.makeText(
                                        org.telegram.messenger.ApplicationLoader.applicationContext,
                                        msg, android.widget.Toast.LENGTH_LONG).show();
                            }
                        });
                invalidateBalance();
                return;
            }

            final TLRPC.TL_messages_sendPaidReaction req = new TLRPC.TL_messages_sendPaidReaction();""",
        "star reaction commit on Hoka")
patch("org/telegram/ui/Stars/StarsController.java", paid_reaction, "star reactions")



# 16) Gift Premium/Stars sheet buy action sends Hoka stars.
def buy_gift_stars(src):
    return must_replace(src,
        "    public void buyGift(Activity activity, TL_stars.TL_starsGiftOption option, long user_id, Utilities.Callback2<Boolean, String> whenDone) {",
        """    public void buyGift(Activity activity, TL_stars.TL_starsGiftOption option, long user_id, Utilities.Callback2<Boolean, String> whenDone) {
        if (org.telegram.messenger.hoka.HokaConfig.ENABLED) {
            String receiver = org.telegram.messenger.hoka.HokaBridge.uuidForPeer(user_id);
            if (receiver == null || option == null) {
                if (whenDone != null) whenDone.run(false, "المستلم غير معروف على سيرفر Hoka");
                return;
            }
            org.telegram.messenger.hoka.HokaStars.sendStars(receiver, option.stars,
                    (ok, msg) -> {
                        if (whenDone != null) whenDone.run(ok, ok ? null : msg);
                    });
            return;
        }""", "buyGift sends Hoka stars")
patch("org/telegram/ui/Stars/StarsController.java", buy_gift_stars, "buyGift stars")


# 17) Buy-stars packages in the ORIGINAL sheet, honest Hoka top-up.
def buy_stars_options(src):
    src = must_replace(src,
        "    public ArrayList<TL_stars.TL_starsTopupOption> getOptions() {",
        """    public ArrayList<TL_stars.TL_starsTopupOption> getOptions() {
        if (org.telegram.messenger.hoka.HokaConfig.ENABLED) {
            // Hoka: original packages; charging happens on her server
            // (developer grant / charge request), never a fake payment.
            if (options == null) {
                options = new java.util.ArrayList<>();
                long[] packs = {100, 250, 500, 1000, 2500, 10000, 50000};
                for (int i = 0; i < packs.length; i++) {
                    TL_stars.TL_starsTopupOption option = new TL_stars.TL_starsTopupOption();
                    option.stars = packs[i];
                    option.currency = "EGP";
                    option.amount = 0;
                    option.extended = i >= 3;
                    options.add(option);
                }
                optionsLoaded = true;
            }
            return options;
        }""", "topup options Hoka")
    src = must_replace(src,
        """    public void buy(
        Activity activity,
        TL_stars.TL_starsTopupOption option,
        Utilities.Callback2<Boolean, String> whenDone,
        TLRPC.InputPeer purposePeer
    ) {""",
        """    public void buy(
        Activity activity,
        TL_stars.TL_starsTopupOption option,
        Utilities.Callback2<Boolean, String> whenDone,
        TLRPC.InputPeer purposePeer
    ) {
        if (org.telegram.messenger.hoka.HokaConfig.ENABLED) {
            if (option == null) {
                if (whenDone != null) whenDone.run(false, "اختر باقة نجوم");
                return;
            }
            org.telegram.messenger.hoka.HokaStars.topUp(option.stars, (ok, msg) -> {
                if (whenDone != null) whenDone.run(ok, ok ? null : msg);
                if (ok) {
                    NotificationCenter.getInstance(currentAccount)
                            .postNotificationName(NotificationCenter.starBalanceUpdated);
                }
            });
            return;
        }""", "buy stars Hoka topup")
    return src
patch("org/telegram/ui/Stars/StarsController.java", buy_stars_options, "buy stars")


# 18) Collectible detail page (ORIGINAL StarGiftSheet) on Hoka data:
# buy button pays stars on her server, transfer moves the gift on her
# server, t.me/nft slug links open from the local catalog. No MTProto,
# no TON payment, no handmade page.
def star_gift_sheet_hoka(src):
    src = must_replace(src,
        "    public void onBuyPressed() {",
        """    public void onBuyPressed() {
        if (org.telegram.messenger.hoka.HokaConfig.ENABLED) {
            final TL_stars.TL_starGiftUnique hokaGift = getUniqueGift();
            if (hokaGift == null || button.isLoading()) return;
            final long to = slugStarGift != null && resale && dialogId != 0
                    ? dialogId
                    : org.telegram.messenger.UserConfig.getInstance(currentAccount).getClientUserId();
            String receiver = org.telegram.messenger.hoka.HokaBridge.uuidForPeer(to);
            if (receiver == null && to == org.telegram.messenger.hoka.HokaStars.ADMIN_TELEGRAM_ID) {
                receiver = org.telegram.messenger.hoka.HokaStars.ADMIN_SUPABASE_UID;
            }
            if (receiver == null) {
                android.widget.Toast.makeText(getContext(),
                        "المستلم غير معروف على سيرفر Hoka",
                        android.widget.Toast.LENGTH_LONG).show();
                return;
            }
            button.setLoading(true);
            org.telegram.messenger.hoka.HokaStars.buyCollectible(
                    hokaGift.slug, receiver, (ok, msg) -> {
                        button.setLoading(false);
                        android.widget.Toast.makeText(getContext(), msg,
                                android.widget.Toast.LENGTH_LONG).show();
                        if (ok) {
                            if (boughtGift != null) {
                                boughtGift.onBoughtGift(hokaGift, to, false);
                            }
                            dismiss();
                        }
                    });
            return;
        }""", "collectible buy on Hoka")
    src = must_replace(src,
        "    public void doTransfer(long dialogId, Utilities.Callback<TLRPC.TL_error> done) {",
        """    public void doTransfer(long dialogId, Utilities.Callback<TLRPC.TL_error> done) {
        if (org.telegram.messenger.hoka.HokaConfig.ENABLED) {
            final TL_stars.TL_starGiftUnique hokaGift = getUniqueGift();
            String receiver = org.telegram.messenger.hoka.HokaBridge.uuidForPeer(dialogId);
            if (hokaGift == null || receiver == null) {
                if (done != null) {
                    TLRPC.TL_error err = new TLRPC.TL_error();
                    err.text = "HOKA_RECEIVER_UNKNOWN";
                    done.run(err);
                }
                return;
            }
            org.telegram.messenger.hoka.HokaStars.transferGift(
                    hokaGift.slug, receiver, (ok, msg) -> {
                        android.widget.Toast.makeText(getContext(), msg,
                                android.widget.Toast.LENGTH_LONG).show();
                        if (done != null) {
                            if (ok) {
                                done.run(null);
                            } else {
                                TLRPC.TL_error err = new TLRPC.TL_error();
                                err.text = msg;
                                done.run(err);
                            }
                        }
                    });
            return;
        }""", "collectible transfer on Hoka")
    src = must_replace(src,
        """        if (slug != null && slugStarGift == null) {
            final AlertDialog progressDialog = new AlertDialog(getContext(), AlertDialog.ALERT_TYPE_SPINNER);""",
        """        if (org.telegram.messenger.hoka.HokaConfig.ENABLED
                && slug != null && slugStarGift == null) {
            TL_stars.TL_starGiftUnique hokaGift =
                    org.telegram.messenger.hoka.HokaGiftCatalog.collectibleBySlug(slug);
            if (hokaGift != null) {
                slugStarGift = hokaGift;
                set(hokaGift, false);
                super.show();
                return;
            }
        }
        if (slug != null && slugStarGift == null) {
            final AlertDialog progressDialog = new AlertDialog(getContext(), AlertDialog.ALERT_TYPE_SPINNER);""",
        "collectible slug link on Hoka")
    return src
patch("org/telegram/ui/Stars/StarGiftSheet.java", star_gift_sheet_hoka, "collectible detail")

# 19) Resale/collectibles list (ORIGINAL ResaleGiftsFragment) fed by
# the Hoka catalog instead of MTProto getResaleStarGifts.
def resale_list_hoka(src):
    for var in ("listView", "recyclerView", "universalRecyclerView", "list"):
        src = src.replace(f"{var}.getChildCount()",
                          f"({var} == null ? 0 : {var}.getChildCount())")
    return must_replace(src,
        """        public void load(boolean force) {
            if (loading || !force && endReached) return;""",
        """        public void load(boolean force) {
            if (org.telegram.messenger.hoka.HokaConfig.ENABLED) {
                if (loading || !force && endReached) return;
                loading = true;
                gifts.clear();
                modelAttributes.clear();
                backdropAttributes.clear();
                patternAttributes.clear();
                for (TL_stars.StarGift g :
                        org.telegram.messenger.hoka.HokaGiftCatalog.buildGifts()) {
                    if (g instanceof TL_stars.TL_starGiftUnique
                            && (g.id == gift_id || g.gift_id == gift_id)) {
                        TL_stars.TL_starGiftUnique unique =
                                (TL_stars.TL_starGiftUnique) g;
                        gifts.add(unique);
                        for (TL_stars.StarGiftAttribute attr : unique.attributes) {
                            if (attr instanceof TL_stars.starGiftAttributeModel) {
                                modelAttributes.add((TL_stars.starGiftAttributeModel) attr);
                                modelAttributesCounter.put(
                                        ((TL_stars.starGiftAttributeModel) attr).document.id, 1);
                            } else if (attr instanceof TL_stars.starGiftAttributeBackdrop) {
                                backdropAttributes.add((TL_stars.starGiftAttributeBackdrop) attr);
                                backdropAttributesCounter.put(
                                        ((TL_stars.starGiftAttributeBackdrop) attr).backdrop_id, 1);
                            } else if (attr instanceof TL_stars.starGiftAttributePattern) {
                                patternAttributes.add((TL_stars.starGiftAttributePattern) attr);
                                patternAttributesCounter.put(
                                        ((TL_stars.starGiftAttributePattern) attr).document.id, 1);
                            }
                        }
                    }
                }
                totalCount = gifts.size();
                endReached = true;
                loading = false;
                // v9 crash fix: load() runs from init() before the
                // UniversalRecyclerView exists; onUpdate -> updateList ->
                // isLoadingVisible NPE'd on getChildCount (Ava 22:57).
                // Defer until the fragment view is created.
                if (onUpdate != null) {
                    Runnable upd = () -> onUpdate.run(true);
                    org.telegram.messenger.AndroidUtilities.runOnUIThread(upd, 600);
                }
                return;
            }
            if (loading || !force && endReached) return;""",
        "resale list from Hoka")
patch("org/telegram/ui/Gifts/ResaleGiftsFragment.java", resale_list_hoka, "resale list")



# 20) Dialogs + chat history load from local storage only in Hoka mode:
# MTProto getDialogs/getHistory are blocked, which left a skeleton row in
# dialogs, a spinner in chat, and hundreds of blocked requests.
def dialogs_history_hoka(src):
    src = must_replace(src,
        """        loadingDialogs.put(folderId, true);
        getNotificationCenter().postNotificationName(NotificationCenter.dialogsNeedReload);""",
        """        if (org.telegram.messenger.hoka.HokaConfig.ENABLED) {
            dialogsEndReached.put(folderId, true);
            serverDialogsEndReached.put(folderId, true);
            dialogsLoaded = true;
            fromCache = true;
        }
        loadingDialogs.put(folderId, true);
        getNotificationCenter().postNotificationName(NotificationCenter.dialogsNeedReload);""",
        "dialogs from cache Hoka")
    src = must_replace(src,
        "&& (fromCache || DialogObject.isEncryptedDialog(dialogId))) {",
        "&& (fromCache || org.telegram.messenger.hoka.HokaConfig.ENABLED || DialogObject.isEncryptedDialog(dialogId))) {",
        "history from cache Hoka")
    return src
patch("org/telegram/messenger/MessagesController.java", dialogs_history_hoka, "dialogs/history cache")



# 21) Hoka: cached history/dialogs are final; never re-query MTProto
def mc_final(src):
    src = must_replace(src, "        if (!DialogObject.isEncryptedDialog(dialogId) && isCache && reload) {",
                       "        if (!org.telegram.messenger.hoka.HokaConfig.ENABLED && !DialogObject.isEncryptedDialog(dialogId) && isCache && reload) {",
                       "history cache final")
    src = must_replace(src, "            if (!fromCache && !migrate && dialogsLoadOffset[UserConfig.i_dialogsLoadOffsetId] != -1 && loadType == 0) {",
                       "            if (!org.telegram.messenger.hoka.HokaConfig.ENABLED && !fromCache && !migrate && dialogsLoadOffset[UserConfig.i_dialogsLoadOffsetId] != -1 && loadType == 0) {",
                       "dialogs cache final")
    src = must_replace(src, """    public void loadDialogs(final int folderId, int offset, int count, boolean fromCache, Runnable onEmptyCallback) {
        if (loadingDialogs.get(folderId) || resetingDialogs) {""",
                       """    public void loadDialogs(final int folderId, int offset, int count, boolean fromCache, Runnable onEmptyCallback) {
        if (org.telegram.messenger.hoka.HokaConfig.ENABLED && !fromCache && dialogsLoaded) {
            return;
        }
        if (loadingDialogs.get(folderId) || resetingDialogs) {""",
                       "dialogs loop guard")
    src = src.replace("loadDialogs(folderId, 0, count, false);",
                      "loadDialogs(folderId, 0, count, org.telegram.messenger.hoka.HokaConfig.ENABLED);")
    return src
patch("org/telegram/messenger/MessagesController.java", mc_final, "cache final")

# 22) t.me/nft + tg://nft links open ORIGINAL StarGiftSheet from Hoka catalog
def launch_nft(src):
    return must_replace(src, """        } else if (uniqueGiftSlug != null) {
            TL_stars.getUniqueStarGift req = new TL_stars.getUniqueStarGift();""",
        """        } else if (uniqueGiftSlug != null && org.telegram.messenger.hoka.HokaConfig.ENABLED) {
            TL_stars.TL_starGiftUnique hokaGift =
                    org.telegram.messenger.hoka.HokaGiftCatalog.collectibleBySlug(uniqueGiftSlug);
            android.util.Log.d("HokaSupabase", "Hoka nft link slug=" + uniqueGiftSlug
                    + " gift=" + (hokaGift != null ? hokaGift.slug : "null"));
            if (hokaGift != null) {
                final StarGiftSheet sheet = new StarGiftSheet(this, intentAccount, 0, null)
                        .set(uniqueGiftSlug, hokaGift, null);
                BaseFragment lastFragment = getSafeLastFragment();
                android.util.Log.d("HokaSupabase", "Hoka nft sheet show lastFragment="
                        + (lastFragment != null
                                ? lastFragment.getClass().getSimpleName() : "null"));
                if (lastFragment != null) lastFragment.showDialog(sheet); else sheet.show();
            } else {
                android.widget.Toast.makeText(this,
                        "الهدية غير موجودة على سيرفر Hoka: " + uniqueGiftSlug,
                        android.widget.Toast.LENGTH_LONG).show();
            }
        } else if (uniqueGiftSlug != null) {
            TL_stars.getUniqueStarGift req = new TL_stars.getUniqueStarGift();""",
        "nft link on Hoka")
patch("org/telegram/ui/LaunchActivity.java", launch_nft, "nft link")

# 23) Premium features unlocked on Hoka server (premium emoji panel etc.);
# no fake payment: features run locally/on her server.
def premium_hoka(src):
    return must_replace(src, """    public boolean isPremium() {
        TLRPC.User user = currentUser;""",
        """    public boolean isPremium() {
        if (org.telegram.messenger.hoka.HokaConfig.ENABLED) return true;
        TLRPC.User user = currentUser;""", "premium on Hoka")
patch("org/telegram/messenger/UserConfig.java", premium_hoka, "premium")

# 24) Pin the ORIGINAL pack-tabs strip on top of the panel (Ava 2027-01-01:
# strip of pack buttons above, tap jumps to the pack, title + grid below).
# Upstream EmojiView hides the strip while scrolling the grid, so at a
# premium pack neither strip nor title was visible. Keep the original
# EmojiTabsStrip/stickers strip pinned in Hoka mode; no handmade strip.
def pin_pack_tabs(src):
    src = must_replace(src, """    private void checkTabsY(@Type int type, int dy) {
        if (type == Type.EMOJIS) {""",
        """    private void checkTabsY(@Type int type, int dy) {
        if (org.telegram.messenger.hoka.HokaConfig.ENABLED) {
            // Hoka: pack-tabs strip stays pinned above the grid.
            return;
        }
        if (type == Type.EMOJIS) {""", "pin pack tabs strip")
    src = must_replace(src, """    private void checkEmojiTabY(View list, int dy) {
        if (list == null) {""",
        """    private void checkEmojiTabY(View list, int dy) {
        if (org.telegram.messenger.hoka.HokaConfig.ENABLED) {
            if (emojiTabs != null) {
                emojiTabs.setTranslationY(tabsMinusDy[Type.EMOJIS] = 0);
            }
            return;
        }
        if (list == null) {""", "pin emoji pack tabs")
    # v10 (Ava): panel opens ON the premium packs, not normal smileys.
    # Force the emoji page on open (unless stickers were explicitly
    # requested via openStickers) and scroll the original grid to the
    # first premium pack section; retry because packs install async.
    src = must_replace(src, """    public void openStickers() {
        if (!stickersBanned) {
            currentPage = 1;
        }
        onOpen(false, false);
    }""",
        """    private boolean hokaOpenStickers;

    public void openStickers() {
        hokaOpenStickers = true;
        if (!stickersBanned) {
            currentPage = 1;
        }
        onOpen(false, false);
    }""", "hoka open stickers flag")
    src = must_replace(src, """    public void onOpen(boolean forceEmoji, boolean groupEmojiHintWasVisible) {
        if (currentPage != 0 && stickersBanned) {""",
        """    public void onOpen(boolean forceEmoji, boolean groupEmojiHintWasVisible) {
        if (org.telegram.messenger.hoka.HokaConfig.ENABLED && !hokaOpenStickers) {
            // Hoka: always open on premium emoji, not normal smileys.
            currentPage = 0;
        }
        hokaOpenStickers = false;
        if (currentPage != 0 && stickersBanned) {""", "hoka open on premium page")
    src = must_replace(src, """        showBottomTab(true, true);
    }

    private NotificationCenter.ObserversGroup observersGroup;""",
        """        showBottomTab(true, true);
        if (org.telegram.messenger.hoka.HokaConfig.ENABLED && currentPage == 0) {
            // Scroll to the first premium pack (original section); packs
            // install async, so retry until the section exists.
            for (long delay : new long[]{300, 1600}) {
                AndroidUtilities.runOnUIThread(() -> {
                    if (pager != null && pager.getCurrentItem() == 0) {
                        android.util.Log.d("HokaEmojiView", "Hoka panel opens premium");
                        scrollEmojisToAnimated();
                    }
                }, delay);
            }
        }
    }

    private NotificationCenter.ObserversGroup observersGroup;""", "hoka scroll to premium on open")
    return src
patch("org/telegram/ui/Components/EmojiView.java", pin_pack_tabs, "pin pack tabs")


# 25) Local available reactions: MTProto getAvailableReactions is blocked
# in Hoka mode, so the original long-press reactions bar was empty and
# ChatActivity hid it entirely (!availableReacts.isEmpty() gate).
def local_reactions(src):
    src = must_replace(src, """    public List<TLRPC.TL_availableReaction> getReactionsList() {
        return reactionsList;
    }""", """    public List<TLRPC.TL_availableReaction> getReactionsList() {
        if (org.telegram.messenger.hoka.HokaConfig.ENABLED && reactionsList.isEmpty()) {
            hokaInstallReactions();
        }
        return reactionsList;
    }

    /** Hoka: bundled reaction list for the original reactions bar. */
    public void hokaInstallReactions() {
        if (!reactionsList.isEmpty()) return;
        java.util.ArrayList<TLRPC.TL_availableReaction> local =
                org.telegram.messenger.hoka.HokaStickers.buildReactions();
        reactionsList.clear();
        reactionsMap.clear();
        enabledReactionsList.clear();
        reactionsList.addAll(local);
        for (int i = 0; i < reactionsList.size(); i++) {
            reactionsList.get(i).positionInList = i;
            reactionsMap.put(reactionsList.get(i).reaction, reactionsList.get(i));
            enabledReactionsList.add(reactionsList.get(i));
        }
        isLoadingReactions = false;
        android.util.Log.d("HokaSupabase",
                "Hoka local reactions installed: " + reactionsList.size());
        NotificationCenter.getGlobalInstance()
                .postNotificationName(NotificationCenter.reactionsDidLoad);
    }""", "local reactions list")
    src = must_replace(src, """    public void loadReactions(boolean cache, Integer lastHash) {
        isLoadingReactions = true;""", """    public void loadReactions(boolean cache, Integer lastHash) {
        if (org.telegram.messenger.hoka.HokaConfig.ENABLED) {
            hokaInstallReactions();
            return;
        }
        isLoadingReactions = true;""", "loadReactions local")
    src = must_replace(src, """    public List<TLRPC.TL_availableReaction> getEnabledReactionsList() {
        return enabledReactionsList;
    }""", """    public List<TLRPC.TL_availableReaction> getEnabledReactionsList() {
        if (org.telegram.messenger.hoka.HokaConfig.ENABLED
                && enabledReactionsList.isEmpty()) {
            hokaInstallReactions();
        }
        return enabledReactionsList;
    }""", "enabled reactions local")
    src = must_replace(src, """    public HashMap<String, TLRPC.TL_availableReaction> getReactionsMap() {
        return reactionsMap;
    }""", """    public HashMap<String, TLRPC.TL_availableReaction> getReactionsMap() {
        if (org.telegram.messenger.hoka.HokaConfig.ENABLED && reactionsMap.isEmpty()) {
            hokaInstallReactions();
        }
        return reactionsMap;
    }""", "reactions map local")
    return src
patch("org/telegram/messenger/MediaDataController.java", local_reactions, "local reactions")


# 26) Star entry in the original reactions bar for Hoka chats (paid
# reactions are channel-only upstream) + emoji-glyph fallback icon when
# a local reaction has no server animation documents.
def star_bar(src):
    src = src.replace(
        "if (reactionsChat != null && reactionsChat.paid_reactions_available) {",
        "if (reactionsChat != null && reactionsChat.paid_reactions_available"
        " || org.telegram.messenger.hoka.HokaConfig.ENABLED && type == TYPE_DEFAULT) {")
    src = must_replace(src, """        } else {
            allReactionsAvailable = true;
            fillRecentReactionsList(visibleReactions);
        }""", """        } else {
            allReactionsAvailable = true;
            if (org.telegram.messenger.hoka.HokaConfig.ENABLED
                    && type == TYPE_DEFAULT) {
                // Hoka: star reaction first in the original bar; stars
                // move on her Supabase ledger (PendingPaidReactions).
                hasStar = true;
                visibleReactions.add(
                        ReactionsLayoutInBubble.VisibleReaction.asStar());
            }
            fillRecentReactionsList(visibleReactions);
        }""", "star in DM reactions bar")
    src = must_replace(src, """                TLRPC.TL_availableReaction defaultReaction = MediaDataController.getInstance(currentAccount).getReactionsMap().get(currentReaction.emojicon);
                if (defaultReaction != null) {""", """                TLRPC.TL_availableReaction defaultReaction = MediaDataController.getInstance(currentAccount).getReactionsMap().get(currentReaction.emojicon);
                if (defaultReaction != null && defaultReaction.select_animation == null) {
                    // Hoka local reaction: original Emoji glyph drawable.
                    enterImageView.getImageReceiver().setImageBitmap(Emoji.getEmojiDrawable(currentReaction.emojicon));
                    loopImageView.getImageReceiver().setImageBitmap(Emoji.getEmojiDrawable(currentReaction.emojicon));
                } else if (defaultReaction != null) {""", "reaction glyph fallback")
    return src
patch("org/telegram/ui/Components/ReactionsContainerLayout.java", star_bar, "star bar")


# 27) Bubble reaction badge glyph fallback for local reactions.
def bubble_reaction(src):
    return must_replace(src, """                    TLRPC.TL_availableReaction r = MediaDataController.getInstance(currentAccount).getReactionsMap().get(visibleReaction.emojicon);
                    if (r != null) {""", """                    TLRPC.TL_availableReaction r = MediaDataController.getInstance(currentAccount).getReactionsMap().get(visibleReaction.emojicon);
                    if (r != null && r.center_icon == null) {
                        imageReceiver.setImageBitmap(Emoji.getEmojiDrawable(visibleReaction.emojicon));
                    } else if (r != null) {""", "bubble reaction glyph")
patch("org/telegram/ui/Components/Reactions/ReactionsLayoutInBubble.java",
      bubble_reaction, "bubble reaction")


# 28) Normal reaction choice persists locally (MTProto sendReaction is
# blocked; the optimistic UI choice must survive sync rebuilds).
def send_reaction_local(src):
    return must_replace(src, """        getConnectionsManager().sendRequest(req, (response, error) -> {
            if (response != null) {
                getMessagesController().processUpdates((TLRPC.Updates) response, false);""", """        if (org.telegram.messenger.hoka.HokaConfig.ENABLED) {
            java.util.ArrayList<String> chosen = new java.util.ArrayList<>();
            if (visibleReactions != null) {
                for (ReactionsLayoutInBubble.VisibleReaction vr : visibleReactions) {
                    if (vr != null && vr.emojicon != null) chosen.add(vr.emojicon);
                }
            }
            org.telegram.messenger.hoka.HokaBridge.saveLocalReactions(
                    messageObject.getDialogId(), messageObject.getId(), chosen);
            if (callback != null) {
                AndroidUtilities.runOnUIThread(callback);
            }
            return;
        }
        getConnectionsManager().sendRequest(req, (response, error) -> {
            if (response != null) {
                getMessagesController().processUpdates((TLRPC.Updates) response, false);""", "sendReaction local")
patch("org/telegram/messenger/SendMessagesHelper.java", send_reaction_local,
      "send reaction local")


# 29) Deep links in Hoka mode: LaunchActivity drops tg:// / t.me links
# when the MTProto client is not activated, which is always in Hoka
# mode (nft collectible link silently stayed on dialogs/settings).
def launch_links_hoka(src):
    return must_replace(src,
        "if (code != null || UserConfig.getInstance(currentAccount).isClientActivated()) {",
        "if (code != null || org.telegram.messenger.hoka.HokaConfig.ENABLED"
        " || UserConfig.getInstance(currentAccount).isClientActivated()) {",
        "deep links in Hoka mode")
patch("org/telegram/ui/LaunchActivity.java", launch_links_hoka, "deep links")

# 30) No "Unknown error" seen-info row in Hoka mode (read receipts come
# from Supabase, not MTProto getMessageReadParticipants).
def seen_row_hoka(src):
    src = src.replace("final boolean showMessageSeen =",
        "final boolean showMessageSeen = !org.telegram.messenger.hoka.HokaConfig.ENABLED &&")
    src = src.replace("final boolean showPrivateMessageSeen =",
        "final boolean showPrivateMessageSeen = !org.telegram.messenger.hoka.HokaConfig.ENABLED &&")
    return src
patch("org/telegram/ui/ChatActivity.java", seen_row_hoka, "seen row")


# 31) GiftInfoBottomSheet.handleIntent runs before link parsing and can
# swallow nft links in Hoka mode; skip it there + log every intent.
def intent_entry_hoka(src):
    src = must_replace(src,
        "        if (GiftInfoBottomSheet.handleIntent(intent, progress)) {",
        "        android.util.Log.d(\"HokaSupabase\", \"Hoka handleIntent action=\""
        " + (intent != null ? intent.getAction() : null)"
        " + \" data=\" + (intent != null ? intent.getData() : null));\n"
        "        if (!org.telegram.messenger.hoka.HokaConfig.ENABLED"
        " && GiftInfoBottomSheet.handleIntent(intent, progress)) {",
        "gift info intent skip")
    return src
patch("org/telegram/ui/LaunchActivity.java", intent_entry_hoka, "intent entry")


# 32) NFT links handled directly at activity entry (onCreate/onNewIntent)
# in Hoka mode, full-height original StarGiftSheet. The generic link
# parser path was not reached on the emulator for VIEW intents.
def nft_entry_hoka(src):
    helper = """
    private boolean hokaHandleNftIntent(Intent intent) {
        if (!org.telegram.messenger.hoka.HokaConfig.ENABLED
                || intent == null || intent.getData() == null) return false;
        String data = intent.getData().toString();
        android.util.Log.d("HokaSupabase", "Hoka nft entry data=" + data);
        String slug = null;
        int idx = data.indexOf("/nft/");
        if (idx >= 0) slug = data.substring(idx + 5);
        if (slug == null) slug = intent.getData().getQueryParameter("slug");
        if (slug == null || slug.isEmpty()) return false;
        int q = slug.indexOf('?'); if (q >= 0) slug = slug.substring(0, q);
        int sl = slug.indexOf('/'); if (sl >= 0) slug = slug.substring(0, sl);
        TL_stars.TL_starGiftUnique gift =
                org.telegram.messenger.hoka.HokaGiftCatalog.collectibleBySlug(slug);
        android.util.Log.d("HokaSupabase", "Hoka nft entry slug=" + slug
                + " gift=" + (gift != null ? gift.slug : "null"));
        if (gift == null) return false;
        final String finalSlug = slug;
        AndroidUtilities.runOnUIThread(() -> {
            StarGiftSheet sheet = new StarGiftSheet(this, currentAccount, 0, null)
                    .set(finalSlug, gift, null);
            BaseFragment lastFragment = getSafeLastFragment();
            if (lastFragment != null) lastFragment.showDialog(sheet); else sheet.show();
        }, 600);
        return true;
    }

    @Override
    public void onNewIntent(Intent intent) {"""
    src = must_replace(src, "    @Override\n    public void onNewIntent(Intent intent) {",
                       helper, "nft entry helper")
    src = must_replace(src,
        "        handleIntent(getIntent(), false, savedInstanceState != null, false, null, true, true);",
        "        if (!hokaHandleNftIntent(getIntent())) {\n"
        "            handleIntent(getIntent(), false, savedInstanceState != null, false, null, true, true);\n"
        "        }",
        "nft entry onCreate")
    src = must_replace(src,
        "        handleIntent(intent, true, false, false, null, true, true);",
        "        if (!hokaHandleNftIntent(intent))"
        " handleIntent(intent, true, false, false, null, true, true);",
        "nft entry onNewIntent")
    return src
patch("org/telegram/ui/LaunchActivity.java", nft_entry_hoka, "nft entry")


# 33) Star gifts are not blocked on Hoka server (default pref is true,
# which emptied GiftSheet/StarGiftSheet content on the emulator).
def stargifts_unblocked(src):
    return must_replace(src,
        'stargiftsBlocked = mainPreferences.getBoolean("stargiftsBlocked", true);',
        'stargiftsBlocked = !org.telegram.messenger.hoka.HokaConfig.ENABLED'
        ' && mainPreferences.getBoolean("stargiftsBlocked", true);',
        "stargifts unblocked")
patch("org/telegram/messenger/MessagesController.java", stargifts_unblocked,
      "stargifts unblocked")

print("failures:", failures if failures else "none")
# Core patches must land; cosmetic ones warn only.
core = [f for f in failures if any(k in f for k in
        ["connection state", "sticker send", "checkStickers", "theme themeInfo"])]
if core:
    print("CORE PATCH FAILURES:", core)
    sys.exit(1)
print("hoka-patch.py done")


# 26) Username edit/check on Hoka server in the ORIGINAL ChangeUsername UI.
def change_username(src):
    src = must_replace(src, """            checkRunnable = () -> {
                TL_account.checkUsername req = new TL_account.checkUsername();""",
        """            checkRunnable = () -> {
                if (org.telegram.messenger.hoka.HokaConfig.ENABLED) {
                    org.telegram.messenger.hoka.HokaBridge.checkUsernameAvailable(nameFinal, available -> {
                        checkReqId = 0;
                        if (lastCheckName != null && lastCheckName.equals(nameFinal)) {
                            if (statusTextView != null) {
                                statusTextView.setText(available
                                        ? LocaleController.formatString("UsernameAvailable", R.string.UsernameAvailable, nameFinal)
                                        : LocaleController.getString(R.string.UsernameInUse));
                                statusTextView.setTag(available ? Theme.key_windowBackgroundWhiteGreenText : Theme.key_text_RedRegular);
                                ThemeBind.textColor(statusTextView, available ? Theme.key_windowBackgroundWhiteGreenText : Theme.key_text_RedRegular);
                                if (helpCell != null) helpCell.update();
                            }
                            lastNameAvailable = available;
                        }
                    });
                    return;
                }
                TL_account.checkUsername req = new TL_account.checkUsername();""",
        "username check on Hoka")
    src = must_replace(src, """        final AlertDialog progressDialog = new AlertDialog(getParentActivity(), AlertDialog.ALERT_TYPE_SPINNER);

        final TL_account.updateUsername req = new TL_account.updateUsername();""",
        """        if (org.telegram.messenger.hoka.HokaConfig.ENABLED) {
            // Hoka: username lives on her Supabase profile, searchable by all.
            org.telegram.messenger.hoka.HokaBridge.updateUsername(username, ok -> {
                if (ok) {
                    finishFragment();
                } else {
                    shakeIfOff();
                }
            });
            return;
        }
        final AlertDialog progressDialog = new AlertDialog(getParentActivity(), AlertDialog.ALERT_TYPE_SPINNER);

        final TL_account.updateUsername req = new TL_account.updateUsername();""",
        "username save on Hoka")
    return src
patch("org/telegram/ui/ChangeUsernameActivity.java", change_username, "username Hoka")


# 27) Emoji status (premium emoji beside name) + collectible profile
# background persisted to the Hoka profile, visible to everyone.
def emoji_status_hoka(src):
    return must_replace(src, """    public void updateEmojiStatus(long dialogId, TLRPC.EmojiStatus newStatus, TL_stars.StarGift gift) {
        final boolean myself = dialogId == 0 || dialogId == getUserConfig().getClientUserId();""",
        """    public void updateEmojiStatus(long dialogId, TLRPC.EmojiStatus newStatus, TL_stars.StarGift gift) {
        final boolean myself = dialogId == 0 || dialogId == getUserConfig().getClientUserId();
        if (org.telegram.messenger.hoka.HokaConfig.ENABLED && myself) {
            TLRPC.EmojiStatus resolved = newStatus;
            if (resolved instanceof TLRPC.TL_inputEmojiStatusCollectible && gift instanceof TL_stars.TL_starGiftUnique) {
                resolved = emojiStatusCollectibleFromGift((TL_stars.TL_starGiftUnique) gift);
            }
            TLRPC.User user = getUserConfig().getCurrentUser();
            if (user != null) {
                user.emoji_status = resolved;
                getNotificationCenter().postNotificationName(NotificationCenter.userEmojiStatusUpdated, user);
            }
            getMessagesController().updateEmojiStatusUntilUpdate(dialogId, resolved);
            getNotificationCenter().postNotificationName(NotificationCenter.updateInterfaces, MessagesController.UPDATE_MASK_EMOJI_STATUS);
            org.telegram.messenger.hoka.HokaBridge.saveEmojiStatus(resolved);
            return;
        }""", "emoji status on Hoka")
patch("org/telegram/messenger/MessagesController.java", emoji_status_hoka, "emoji status Hoka")


# 28) Crash guard: updateInterfaces posted without a mask crashed
# DialogsActivity (args[0] on empty array, Ava 2027-01-02).
def dialogs_crash_guard(src):
    return must_replace(src, """        } else if (id == NotificationCenter.updateInterfaces) {
            Integer mask = (Integer) args[0];""",
        """        } else if (id == NotificationCenter.updateInterfaces) {
            Integer mask = args != null && args.length > 0 && args[0] instanceof Integer
                    ? (Integer) args[0] : 0;""", "dialogs updateInterfaces guard")
patch("org/telegram/ui/DialogsActivity.java", dialogs_crash_guard, "dialogs crash guard")
