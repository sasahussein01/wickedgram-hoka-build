package org.telegram.messenger.hoka;

import android.content.Context;
import android.util.Log;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.MediaDataController;
import org.telegram.tgnet.TLRPC;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;

/**
 * Real bundled Hoka sticker pack shown in the ORIGINAL Telegram sticker
 * panel (EmojiView / StickersActivity). Telegram sticker sets normally come
 * from MTProto, which is disabled in Hoka mode, so the panel stayed empty.
 * These stickers are original artwork bundled in the APK; tapping one sends
 * it through the normal Hoka media path and the receiver renders it as a
 * real sticker document in the original chat UI.
 */
public class HokaStickers {

    private static final String[][] STICKERS = {
            {"salam.webp", "سلام"},
            {"helw.webp", "حلو"},
            {"tamam.webp", "تمام"},
            {"dahk.webp", "ضحك"},
            {"hob.webp", "حب"},
            {"shokran.webp", "شكرًا"},
            {"yalla.webp", "يلا"},
            {"mabrouk.webp", "مبروك"},
            {"taaban.webp", "تعبان"},
            {"motfage.webp", "إيه ده"},
            {"zalan.webp", "زعلان"},
            {"asab.webp", "عصبي"},
            {"sabah.webp", "صباح الخير"},
            {"masa.webp", "مساء الخير"},
            {"ahsan.webp", "أحسن"},
            {"sah.webp", "صح"},
    };

    private static TLRPC.TL_messages_stickerSet cachedSet;
    private static java.util.ArrayList<TLRPC.TL_messages_stickerSet> cachedEmojiSets;
    private static final java.util.Map<Long, TLRPC.Document> BY_ID =
            new java.util.concurrent.ConcurrentHashMap<>();

    public static TLRPC.Document documentById(long id) { return BY_ID.get(id); }

    public static synchronized void install(MediaDataController controller, int type) {
        try {
            if (type == MediaDataController.TYPE_EMOJIPACKS) {
                if (cachedEmojiSets == null) cachedEmojiSets = buildEmojiSets();
                for (TLRPC.TL_messages_stickerSet set : cachedEmojiSets) {
                    controller.hokaInstallStickerSet(type, set);
                }
            } else if (type == MediaDataController.TYPE_IMAGE) {
                if (cachedSet == null) cachedSet = buildSet();
                if (cachedSet != null) controller.hokaInstallStickerSet(type, cachedSet);
            } else {
                // Other types (favorites/featured/animated): mark loaded with
                // the bundled pack where sensible, never spin forever.
                if (cachedSet == null) cachedSet = buildSet();
                if (cachedSet != null && type == MediaDataController.TYPE_FAVE) {
                    controller.hokaInstallStickerSet(type, cachedSet);
                }
            }
        } catch (Exception e) {
            Log.w(HokaApi.TAG, "Hoka sticker/emoji pack install failed", e);
        }
    }

    /**
     * Premium/custom emoji pack for the ORIGINAL emoji panel. Files bundled
     * under assets/hoka_emoji/ (webp/png/webm/tgs, e.g. Ava's premium emoji
     * files from her Telegram account) are loaded first; an optional
     * hoka_emoji/emoji.json ([{"file":"x.webp","alt":"😀"}]) names them.
     * Until those files land, the bundled Hoka artwork fills the pack so the
     * panel is never empty.
     */
    /**
     * All premium emoji packs. assets/hoka_emoji/packs.json:
     * [{"dir":"Emoji_Fan","title":"@Emoji_Fan","short_name":"emoji_fan"}]
     * each dir holds that pack's .tgs/.webm/.webp files (+ optional
     * emoji.json alt mapping). Without packs.json, a flat hoka_emoji/
     * folder is one pack; with no files at all, bundled Hoka art fills in.
     * Packs appear in the ORIGINAL premium-emoji tab of EmojiView.
     */
    private static java.util.ArrayList<TLRPC.TL_messages_stickerSet> buildEmojiSets()
            throws Exception {
        java.util.ArrayList<TLRPC.TL_messages_stickerSet> out = new java.util.ArrayList<>();
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) return out;
        try (InputStream in = ctx.getAssets().open("hoka_emoji/packs.json")) {
            org.json.JSONArray packs = new org.json.JSONArray(
                    new String(readAll(in), "UTF-8"));
            for (int i = 0; i < packs.length(); i++) {
                org.json.JSONObject pack = packs.getJSONObject(i);
                TLRPC.TL_messages_stickerSet set = buildEmojiSet(
                        "hoka_emoji/" + pack.getString("dir"),
                        pack.optString("title", pack.getString("dir")),
                        pack.optString("short_name", pack.getString("dir")),
                        880010L + i, 882000L + i * 10000L);
                if (set != null && !set.documents.isEmpty()) out.add(set);
            }
        } catch (Exception ignored) {}
        if (out.isEmpty()) {
            TLRPC.TL_messages_stickerSet set = buildEmojiSet(
                    "hoka_emoji", null, "hoka_premium_emoji", 880002L, 881100L);
            if (set != null) out.add(set);
        }
        return out;
    }

    private static TLRPC.TL_messages_stickerSet buildEmojiSet(
            String assetDir, String titleOverride, String shortName,
            long setId, long docIdBase) throws Exception {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) return null;
        File dir = new File(ctx.getCacheDir(), assetDir.replace("/", "_"));
        if (!dir.exists()) dir.mkdirs();

        java.util.LinkedHashMap<String, String> files = new java.util.LinkedHashMap<>();
        try {
            String[] listed = ctx.getAssets().list(assetDir);
            if (listed != null) {
                for (String name : listed) {
                    String lower = name.toLowerCase(java.util.Locale.US);
                    if (lower.endsWith(".webp") || lower.endsWith(".png")
                            || lower.endsWith(".webm") || lower.endsWith(".tgs")) {
                        files.put(name, "😀");
                    }
                }
            }
            try (InputStream in = ctx.getAssets().open(assetDir + "/emoji.json")) {
                byte[] data = readAll(in);
                org.json.JSONArray arr = new org.json.JSONArray(new String(data, "UTF-8"));
                for (int i = 0; i < arr.length(); i++) {
                    org.json.JSONObject o = arr.getJSONObject(i);
                    files.put(o.getString("file"), o.optString("alt", "😀"));
                }
            } catch (Exception ignored) {}
        } catch (Exception ignored) {}
        boolean premium = !files.isEmpty();
        if (!premium) {
            for (String[] st : STICKERS) files.put(st[0], "😀");
        }

        TLRPC.TL_messages_stickerSet set = new TLRPC.TL_messages_stickerSet();
        TLRPC.TL_stickerSet info = new TLRPC.TL_stickerSet();
        info.id = setId;
        info.access_hash = setId;
        info.title = titleOverride != null ? titleOverride
                    : premium ? "إيموجي آفا البريميوم" : "إيموجي هوكا";
        info.short_name = shortName;
        info.count = files.size();
        info.hash = 8;
        info.emojis = true;
        set.set = info;
        TLRPC.TL_stickerPack pack = new TLRPC.TL_stickerPack();
        pack.emoticon = "😀";
        set.packs.add(pack);

        int i = 0;
        for (java.util.Map.Entry<String, String> e : files.entrySet()) {
            String asset = e.getKey();
            String alt = e.getValue();
            String assetPath = (premium ? assetDir + "/" : "hoka_stickers/") + asset;
            File file = new File(dir, asset);
            if (!file.exists() || file.length() == 0) {
                try (InputStream in = ctx.getAssets().open(assetPath);
                     FileOutputStream out = new FileOutputStream(file)) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
            }
            TLRPC.TL_document doc = new TLRPC.TL_document();
            doc.id = docIdBase + i;
            doc.access_hash = docIdBase + i;
            doc.file_reference = new byte[0];
            doc.date = (int) (System.currentTimeMillis() / 1000);
            String lower = asset.toLowerCase(java.util.Locale.US);
            doc.mime_type = lower.endsWith(".webm") ? "video/webm"
                    : lower.endsWith(".tgs") ? "application/x-tgsticker"
                    : lower.endsWith(".png") ? "image/png" : "image/webp";
            doc.size = file.length();
            doc.dc_id = 0;
            doc.localPath = file.getAbsolutePath();
            TLRPC.TL_documentAttributeCustomEmoji emoji =
                    new TLRPC.TL_documentAttributeCustomEmoji();
            emoji.alt = alt;
            emoji.free = true;
            TLRPC.TL_inputStickerSetID setId = new TLRPC.TL_inputStickerSetID();
            setId.id = info.id;
            setId.access_hash = info.access_hash;
            emoji.stickerset = setId;
            doc.attributes.add(emoji);
            TLRPC.TL_documentAttributeImageSize img =
                    new TLRPC.TL_documentAttributeImageSize();
            img.w = 512; img.h = 512;
            doc.attributes.add(img);
            TLRPC.TL_documentAttributeFilename fn =
                    new TLRPC.TL_documentAttributeFilename();
            fn.file_name = asset;
            doc.attributes.add(fn);
            copyToAttach(doc, file);
            set.documents.add(doc);
            pack.documents.add(doc.id);
            BY_ID.put(doc.id, doc);
            i++;
        }
        Log.d(HokaApi.TAG, "Hoka emoji pack built: " + set.documents.size()
                + " premiumFiles=" + premium);
        return set;
    }

    private static byte[] readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    private static void copyToAttach(TLRPC.TL_document doc, File file) {
        try {
            File attach = FileLoader.getInstance(0).getPathToAttach(doc);
            if (attach != null && !attach.exists()) {
                File parent = attach.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                java.nio.file.Files.copy(file.toPath(), attach.toPath());
            }
        } catch (Exception e) {
            Log.w(HokaApi.TAG, "Hoka emoji attach copy failed", e);
        }
    }

    private static TLRPC.TL_messages_stickerSet buildSet() throws Exception {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) return null;
        File dir = new File(ctx.getCacheDir(), "hoka_stickers");
        if (!dir.exists()) dir.mkdirs();

        TLRPC.TL_messages_stickerSet set = new TLRPC.TL_messages_stickerSet();
        TLRPC.TL_stickerSet info = new TLRPC.TL_stickerSet();
        info.id = 880001L;
        info.access_hash = 880001L;
        info.title = "ملصقات هوكا";
        info.short_name = "hoka_arabic";
        info.count = STICKERS.length;
        info.hash = 8;
        set.set = info;

        TLRPC.TL_stickerPack pack = new TLRPC.TL_stickerPack();
        pack.emoticon = "😀";
        set.packs.add(pack);

        for (int i = 0; i < STICKERS.length; i++) {
            String asset = STICKERS[i][0];
            String label = STICKERS[i][1];
            File file = new File(dir, asset);
            if (!file.exists() || file.length() == 0) {
                try (InputStream in = ctx.getAssets().open("hoka_stickers/" + asset);
                     FileOutputStream out = new FileOutputStream(file)) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
            }
            TLRPC.TL_document doc = new TLRPC.TL_document();
            doc.id = 880100L + i;
            doc.access_hash = 880100L + i;
            doc.file_reference = new byte[0];
            doc.date = (int) (System.currentTimeMillis() / 1000);
            doc.mime_type = "image/webp";
            doc.size = file.length();
            doc.dc_id = 0;
            doc.localPath = file.getAbsolutePath();

            TLRPC.TL_documentAttributeSticker sticker =
                    new TLRPC.TL_documentAttributeSticker();
            sticker.alt = label;
            doc.attributes.add(sticker);

            TLRPC.TL_documentAttributeImageSize img =
                    new TLRPC.TL_documentAttributeImageSize();
            img.w = 512;
            img.h = 512;
            doc.attributes.add(img);

            TLRPC.TL_documentAttributeFilename fn =
                    new TLRPC.TL_documentAttributeFilename();
            fn.file_name = asset;
            doc.attributes.add(fn);

            TLRPC.TL_photoSize thumb = new TLRPC.TL_photoSize();
            thumb.type = "m";
            thumb.w = 512;
            thumb.h = 512;
            thumb.size = (int) file.length();
            TLRPC.TL_fileLocationToBeDeprecated loc =
                    new TLRPC.TL_fileLocationToBeDeprecated();
            loc.volume_id = doc.id;
            loc.local_id = 1;
            thumb.location = loc;
            doc.thumbs.add(thumb);

            // Also place the file where FileLoader expects attachments, so
            // the original sticker cells render it without any download.
            try {
                File attach = FileLoader.getInstance(0).getPathToAttach(doc);
                if (attach != null && !attach.exists()) {
                    File parent = attach.getParentFile();
                    if (parent != null && !parent.exists()) parent.mkdirs();
                    java.nio.file.Files.copy(file.toPath(), attach.toPath());
                }
            } catch (Exception e) {
                Log.w(HokaApi.TAG, "Hoka sticker attach copy failed", e);
            }

            set.documents.add(doc);
            pack.documents.add(doc.id);
            BY_ID.put(doc.id, doc);
        }
        Log.d(HokaApi.TAG, "Hoka sticker pack built: " + set.documents.size());
        return set;
    }

    public static ArrayList<TLRPC.Document> documents() {
        ArrayList<TLRPC.Document> out = new ArrayList<>();
        if (cachedSet != null) out.addAll(cachedSet.documents);
        return out;
    }
}
