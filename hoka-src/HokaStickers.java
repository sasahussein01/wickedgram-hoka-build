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

    private static java.util.ArrayList<TLRPC.TL_messages_stickerSet> cachedSets;
    private static java.util.ArrayList<TLRPC.TL_messages_stickerSet> cachedEmojiSets;
    private static final java.util.Map<Long, TLRPC.Document> BY_ID =
            new java.util.concurrent.ConcurrentHashMap<>();

    public static TLRPC.Document documentById(long id) { return BY_ID.get(id); }

    /** Find a document's real file in every loader location. */
    public static File resolveDocumentFile(TLRPC.Document doc) {
        if (doc == null) return null;
        try {
            if (doc.localPath != null) {
                File f = new File(doc.localPath);
                if (f.exists() && f.length() > 0) return f;
            }
            String attach = FileLoader.getAttachFileName(doc);
            for (int type : new int[]{FileLoader.MEDIA_DIR_CACHE,
                    FileLoader.MEDIA_DIR_DOCUMENT, FileLoader.MEDIA_DIR_IMAGE}) {
                File dir = FileLoader.getDirectory(type);
                if (dir == null) continue;
                File f = new File(dir, attach);
                if (f.exists() && f.length() > 0) return f;
            }
            File f = FileLoader.getInstance(
                    org.telegram.messenger.UserConfig.selectedAccount)
                    .getPathToAttach(doc);
            if (f != null && f.exists() && f.length() > 0) return f;
        } catch (Exception e) {
            Log.w(HokaApi.TAG, "resolveDocumentFile failed", e);
        }
        return null;
    }

    /** Build bundled emoji packs (receiver resolving a docId-only entry). */
    public static synchronized void ensureEmojiPacksBuilt() {
        try {
            if (cachedEmojiSets == null) cachedEmojiSets = buildEmojiSets();
        } catch (Exception e) {
            Log.w(HokaApi.TAG, "ensureEmojiPacksBuilt failed", e);
        }
    }

    /** Register a decoded custom-emoji document exactly like panel docs:
     *  BY_ID lookup + attach copies in the loader dirs, so the original
     *  AnimatedEmojiSpan rendering finds the file instead of drawing blank. */
    public static void registerDocument(TLRPC.TL_document doc, File file) {
        if (doc == null) return;
        BY_ID.put(doc.id, doc);
        if (file != null && file.exists()) copyToAttach(doc, file);
    }

    // Keyed by controller identity + type: each account has its own
    // MediaDataController, so a per-type guard made packs vanish after
    // switching accounts (and after update/process restart races).
    private static final java.util.Set<String> INSTALLING =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());

    private static final java.util.Set<String> INSTALLED_TYPES =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());

    private static String installKey(MediaDataController controller, int type) {
        return System.identityHashCode(controller) + ":" + type;
    }

    public static void install(MediaDataController controller, int type) {
        // ANR fix: never build/install packs on the UI thread, and never
        // re-install the same type (checkStickers is called on every chat
        // and panel open; re-looping + notifications rebuilt the grid).
        String key = installKey(controller, type);
        if (INSTALLED_TYPES.contains(key)) return;
        if (!INSTALLING.add(key)) return;
        new Thread(() -> {
            try {
                installSync(controller, type);
                INSTALLED_TYPES.add(key);
            } finally { INSTALLING.remove(key); }
        }, "hoka-packs").start();
    }

    private static synchronized void installSync(MediaDataController controller, int type) {
        try {
            if (type == MediaDataController.TYPE_EMOJIPACKS) {
                if (cachedEmojiSets == null) cachedEmojiSets = buildEmojiSets();
                int docs = 0; for (TLRPC.TL_messages_stickerSet st : cachedEmojiSets) docs += st.documents.size();
                Log.d(HokaApi.TAG, "HokaDiag TYPE_EMOJIPACKS sets=" + cachedEmojiSets.size() + " docs=" + docs);
                controller.hokaInstallStickerSets(type, cachedEmojiSets);
                installRemotePacks(controller, type, true);
            } else if (type == MediaDataController.TYPE_IMAGE
                    || type == MediaDataController.TYPE_FAVE) {
                if (cachedSets == null) cachedSets = buildSets();
                controller.hokaInstallStickerSets(type, cachedSets);
                if (type == MediaDataController.TYPE_IMAGE) {
                    installRemotePacks(controller, type, false);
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
        info.hash = 10;
        info.emojis = true;
        info.installed = true;
        // Exact Telegram TL_stickerSet: emojis is flags.7; animated/video
        // are local booleans derived from documents, bits 5/6 unassigned.
        info.flags |= (1 << 7);
        for (String a : files.keySet()) {
            String l = a.toLowerCase(java.util.Locale.US);
            if (l.endsWith(".tgs")) info.animated = true;
            if (l.endsWith(".webm")) info.video = true;
        }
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
            doc.dc_id = 2;
            doc.localPath = file.getAbsolutePath();
            TLRPC.TL_documentAttributeCustomEmoji emoji =
                    new TLRPC.TL_documentAttributeCustomEmoji();
            emoji.alt = alt;
            emoji.free = true;
            TLRPC.TL_inputStickerSetID sidObj = new TLRPC.TL_inputStickerSetID();
            sidObj.id = info.id;
            sidObj.access_hash = info.access_hash;
            emoji.stickerset = sidObj;
            doc.attributes.add(emoji);
            TLRPC.TL_documentAttributeImageSize img =
                    new TLRPC.TL_documentAttributeImageSize();
            img.w = 100; img.h = 100;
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
        Log.d(HokaApi.TAG, "Hoka emoji pack built: " + shortName + " "
                + set.documents.size() + " premiumFiles=" + premium);
        if (!set.documents.isEmpty()) {
            TLRPC.TL_document d0 = set.documents.get(0);
            java.io.File f0 = new java.io.File(d0.localPath);
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(d0.localPath, o);
            Log.d(HokaApi.TAG, "HokaDiag pack=" + shortName + " docs=" + set.documents.size()
                    + " packDocs=" + pack.documents.size() + " flags=" + info.flags
                    + " emojis=" + info.emojis + " animated=" + info.animated + " video=" + info.video
                    + " mime=" + d0.mime_type + " path=" + d0.localPath + " exists=" + f0.exists()
                    + " size=" + f0.length() + " bitmap=" + o.outWidth + "x" + o.outHeight
                    + " thumbs=" + (d0.thumbs == null ? -1 : d0.thumbs.size()));
        }
        return set;
    }

    private static byte[] readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    /** Hardlink when possible (same cache filesystem): thousands of pack
     *  files copied on first open caused the 91% CPU / ANR Ava reported.
     *  A link is instant and uses no extra storage; copy is the fallback. */
    private static void linkOrCopy(File src, File dst) throws Exception {
        if (dst.exists() && dst.length() == src.length()) return;
        if (dst.exists()) dst.delete();
        try {
            java.nio.file.Files.createLink(dst.toPath(), src.toPath());
        } catch (Exception e) {
            java.nio.file.Files.copy(src.toPath(), dst.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public static void copyToAttach(TLRPC.TL_document doc, File file) {
        // ImageLoader looks for document media in MEDIA_DIR_DOCUMENT under
        // the attach file name (dc_id_id.ext); getPathToAttach() returns
        // doc.localPath itself, so copying "to attach" was a no-op and the
        // original panel cells stayed blank. Copy explicitly to the real
        // loader locations (document dir + thumb image dir).
        try {
            // FileLoader.getLocalFile() only checks CACHE/IMAGE/VIDEO/FILES
            // (not DOCUMENT), so the attach file must also live in CACHE.
            for (int type : new int[]{FileLoader.MEDIA_DIR_CACHE}) {
                File dir = FileLoader.getDirectory(type);
                if (dir != null) {
                    if (!dir.exists()) dir.mkdirs();
                    File attach = new File(dir, FileLoader.getAttachFileName(doc));
                    linkOrCopy(file, attach);
                }
            }
            boolean imageDoc = doc.mime_type != null
                    && (doc.mime_type.startsWith("image/"));
            if (imageDoc && doc.thumbs != null && doc.thumbs.isEmpty()) {
                TLRPC.TL_photoSize thumb = new TLRPC.TL_photoSize();
                thumb.type = "m"; thumb.w = 100; thumb.h = 100;
                thumb.size = (int) file.length();
                TLRPC.TL_fileLocationToBeDeprecated loc =
                        new TLRPC.TL_fileLocationToBeDeprecated();
                loc.volume_id = doc.id; loc.local_id = 1;
                thumb.location = loc;
                doc.thumbs.add(thumb);
            }
            if (imageDoc && doc.thumbs != null) {
                // StickerEmojiCell loads the THUMB (volume_local.jpg) for
                // static stickers. Copying WebP bytes into a .jpg name made
                // the native decoder reject it and the grid stayed blank,
                // so write a real JPEG thumb (and repair stale .jpg files
                // left by older builds, which are WebP in disguise).
                // StickerEmojiCell passes ext="webp", so ImageLoader looks
                // for volume_local.webp; other surfaces use .jpg. Write
                // both, in IMAGE and CACHE (getLocalFile search order).
                for (int dirType : new int[]{FileLoader.MEDIA_DIR_IMAGE,
                        FileLoader.MEDIA_DIR_CACHE}) {
                    File imgDir = FileLoader.getDirectory(dirType);
                    if (imgDir == null) continue;
                    if (!imgDir.exists()) imgDir.mkdirs();
                    for (TLRPC.PhotoSize thumb : doc.thumbs) {
                        if (thumb == null || thumb.location == null) continue;
                        String stem = thumb.location.volume_id
                                + "_" + thumb.location.local_id;
                        // v9: JPEG thumbs composite on WHITE (Ava: white
                        // background behind premium emoji). Delete stale
                        // white thumbs; transparent WebP thumb only.
                        File jpg = new File(imgDir, stem + ".jpg");
                        if (jpg.exists()) jpg.delete();
                        File webp = new File(imgDir, stem + ".webp");
                        if (!webp.exists() || webp.length() == 0) {
                            if (file.getName().toLowerCase(java.util.Locale.US)
                                    .endsWith(".webp")) {
                                linkOrCopy(file, webp);
                            } else {
                                writeWebpThumb(file, webp);
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            Log.w(HokaApi.TAG, "Hoka emoji attach copy failed", e);
        }
    }

    /**
     * Bundled sticker packs: the Hoka Arabic pack plus any packs under
     * assets/hoka_stickers/<pack>/ listed in hoka_stickers/packs.json
     * ([{"dir":"Tag_store_top_1","title":"...","short_name":"..."}]),
     * e.g. Ava's sticker-pack zips. All appear in the ORIGINAL sticker tab.
     */
    private static java.util.ArrayList<TLRPC.TL_messages_stickerSet> buildSets()
            throws Exception {
        java.util.ArrayList<TLRPC.TL_messages_stickerSet> out = new java.util.ArrayList<>();
        TLRPC.TL_messages_stickerSet main = buildSet();
        if (main != null) out.add(main);
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) return out;
        try (InputStream in = ctx.getAssets().open("hoka_stickers/packs.json")) {
            org.json.JSONArray packs = new org.json.JSONArray(
                    new String(readAll(in), "UTF-8"));
            for (int i = 0; i < packs.length(); i++) {
                org.json.JSONObject pack = packs.getJSONObject(i);
                String dir = pack.getString("dir");
                TLRPC.TL_messages_stickerSet set = buildAssetPack(
                        "hoka_stickers/" + dir,
                        pack.optString("title", dir),
                        pack.optString("short_name", dir),
                        880100L + (i + 1) * 1000L, 883000L + i * 10000L, false);
                if (set != null && !set.documents.isEmpty()) out.add(set);
            }
        } catch (Exception e) { Log.w(HokaApi.TAG, "Hoka sticker packs.json failed", e); }
        return out;
    }

    /** Generic asset pack (sticker or emoji) from a folder of media files. */
    private static TLRPC.TL_messages_stickerSet buildAssetPack(
            String assetDir, String title, String shortName,
            long setId, long docIdBase, boolean emoji) throws Exception {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) return null;
        String[] listed = ctx.getAssets().list(assetDir);
        if (listed == null || listed.length == 0) return null;
        File dir = new File(ctx.getCacheDir(), assetDir.replace("/", "_"));
        if (!dir.exists()) dir.mkdirs();
        TLRPC.TL_messages_stickerSet set = new TLRPC.TL_messages_stickerSet();
        TLRPC.TL_stickerSet info = new TLRPC.TL_stickerSet();
        info.id = setId;
        info.access_hash = setId;
        info.title = title;
        info.short_name = shortName;
        info.hash = 10;
        info.emojis = emoji;
        info.installed = true;
        if (emoji) info.flags |= (1 << 7);
        for (String asset : listed) {
            String l = asset.toLowerCase(java.util.Locale.US);
            if (l.endsWith(".tgs")) info.animated = true;
            if (l.endsWith(".webm")) info.video = true;
        }
        set.set = info;
        TLRPC.TL_stickerPack pack = new TLRPC.TL_stickerPack();
        pack.emoticon = "😀";
        set.packs.add(pack);
        int i = 0;
        for (String asset : listed) {
            String lower = asset.toLowerCase(java.util.Locale.US);
            if (!(lower.endsWith(".webp") || lower.endsWith(".png")
                    || lower.endsWith(".webm") || lower.endsWith(".tgs"))) continue;
            File file = new File(dir, asset);
            if (!file.exists() || file.length() == 0) {
                try (InputStream in = ctx.getAssets().open(assetDir + "/" + asset);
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
            doc.mime_type = lower.endsWith(".webm") ? "video/webm"
                    : lower.endsWith(".tgs") ? "application/x-tgsticker"
                    : lower.endsWith(".png") ? "image/png" : "image/webp";
            doc.size = file.length();
            doc.dc_id = 2;
            doc.localPath = file.getAbsolutePath();
            if (emoji) {
                TLRPC.TL_documentAttributeCustomEmoji attr =
                        new TLRPC.TL_documentAttributeCustomEmoji();
                attr.alt = "😀";
                attr.free = true;
                TLRPC.TL_inputStickerSetID sid = new TLRPC.TL_inputStickerSetID();
                sid.id = setId;
                sid.access_hash = setId;
                attr.stickerset = sid;
                doc.attributes.add(attr);
            } else {
                TLRPC.TL_documentAttributeSticker attr =
                        new TLRPC.TL_documentAttributeSticker();
                attr.alt = "😀";
                TLRPC.TL_inputStickerSetID sid2 = new TLRPC.TL_inputStickerSetID();
                sid2.id = setId; sid2.access_hash = setId;
                attr.stickerset = sid2;
                doc.attributes.add(attr);
            }
            TLRPC.TL_documentAttributeImageSize img =
                    new TLRPC.TL_documentAttributeImageSize();
            img.w = 100; img.h = 100;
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
        info.count = set.documents.size();
        Log.d(HokaApi.TAG, "Hoka asset pack " + title + ": " + info.count);
        return set;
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
        info.hash = 10;
        info.installed = true;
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
            doc.dc_id = 2;
            doc.localPath = file.getAbsolutePath();

            TLRPC.TL_documentAttributeSticker sticker =
                    new TLRPC.TL_documentAttributeSticker();
            sticker.alt = label;
            TLRPC.TL_inputStickerSetID sid = new TLRPC.TL_inputStickerSetID();
            sid.id = info.id; sid.access_hash = info.access_hash;
            sticker.stickerset = sid;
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

            copyToAttach(doc, file);

            set.documents.add(doc);
            pack.documents.add(doc.id);
            BY_ID.put(doc.id, doc);
        }
        Log.d(HokaApi.TAG, "Hoka sticker pack built: " + set.documents.size());
        return set;
    }


    private static java.util.ArrayList<TLRPC.Document> cachedGifs;

    /** Bundled GIF pack (40 animated GIFs, Telegram-native MP4) for the
     *  ORIGINAL GIF tab of EmojiView. */
    public static synchronized java.util.ArrayList<TLRPC.Document> buildGifDocuments() {
        if (cachedGifs != null) return new java.util.ArrayList<>(cachedGifs);
        java.util.ArrayList<TLRPC.Document> out = new java.util.ArrayList<>();
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) return out;
        try {
            File dir = new File(ctx.getCacheDir(), "hoka_gifs");
            if (!dir.exists()) dir.mkdirs();
            org.json.JSONArray arr;
            try (InputStream in = ctx.getAssets().open("hoka_gifs/gifs.json")) {
                arr = new org.json.JSONArray(new String(readAll(in), "UTF-8"));
            }
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.getJSONObject(i);
                String asset = o.getString("file");
                File file = new File(dir, asset);
                if (!file.exists() || file.length() == 0) {
                    try (InputStream in = ctx.getAssets().open("hoka_gifs/" + asset);
                         FileOutputStream fos = new FileOutputStream(file)) {
                        byte[] buf = new byte[16384]; int n;
                        while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
                    }
                }
                TLRPC.TL_document doc = new TLRPC.TL_document();
                doc.id = 886000L + i;
                doc.access_hash = doc.id;
                doc.file_reference = new byte[0];
                doc.date = (int) (System.currentTimeMillis() / 1000);
                doc.mime_type = "video/mp4";
                doc.size = file.length();
                doc.dc_id = 2;
                doc.localPath = file.getAbsolutePath();
                TLRPC.TL_documentAttributeAnimated animated =
                        new TLRPC.TL_documentAttributeAnimated();
                doc.attributes.add(animated);
                TLRPC.TL_documentAttributeVideo video =
                        new TLRPC.TL_documentAttributeVideo();
                video.w = o.optInt("w", 320);
                video.h = o.optInt("h", 240);
                video.duration = (int) Math.round(o.optDouble("duration", 0));
                video.supports_streaming = true;
                doc.attributes.add(video);
                TLRPC.TL_documentAttributeImageSize img =
                        new TLRPC.TL_documentAttributeImageSize();
                img.w = video.w; img.h = video.h;
                doc.attributes.add(img);
                TLRPC.TL_documentAttributeFilename fn =
                        new TLRPC.TL_documentAttributeFilename();
                fn.file_name = asset;
                doc.attributes.add(fn);
                // Thumb so the GIF grid is not blank white cells.
                try {
                    String thumbAsset = asset.replace(".mp4", "_thumb.jpg");
                    File thumbFile = new File(dir, thumbAsset);
                    if (!thumbFile.exists() || thumbFile.length() == 0) {
                        try (InputStream in = ctx.getAssets().open("hoka_gifs/" + thumbAsset);
                             FileOutputStream fos = new FileOutputStream(thumbFile)) {
                            byte[] buf = new byte[16384]; int n;
                            while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
                        }
                    }
                    TLRPC.TL_photoSize thumb = new TLRPC.TL_photoSize();
                    thumb.type = "m"; thumb.w = video.w; thumb.h = video.h;
                    thumb.size = (int) thumbFile.length();
                    TLRPC.TL_fileLocationToBeDeprecated loc =
                            new TLRPC.TL_fileLocationToBeDeprecated();
                    loc.volume_id = doc.id; loc.local_id = 1;
                    thumb.location = loc;
                    doc.thumbs.add(thumb);
                    for (int dirType : new int[]{FileLoader.MEDIA_DIR_IMAGE,
                            FileLoader.MEDIA_DIR_CACHE}) {
                        File imgDir = FileLoader.getDirectory(dirType);
                        if (imgDir == null) continue;
                        if (!imgDir.exists()) imgDir.mkdirs();
                        linkOrCopy(thumbFile, new File(imgDir, doc.id + "_1.jpg"));
                    }
                } catch (Exception ignored) {}
                copyToAttach(doc, file);
                BY_ID.put(doc.id, doc);
                out.add(doc);
            }
            Log.d(HokaApi.TAG, "Hoka GIF pack built: " + out.size());
        } catch (Exception e) {
            Log.w(HokaApi.TAG, "Hoka GIF pack failed", e);
        }
        cachedGifs = out;
        return new java.util.ArrayList<>(out);
    }

    private static final java.util.Map<String, TLRPC.Document> GIFT_DOCS =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** Original Telegram star-gift animation (.tgs) bundled in assets/hoka_gifts. */
    public static TLRPC.Document giftDocument(String asset, String alt, long giftId) {
        TLRPC.Document cached = GIFT_DOCS.get(asset);
        if (cached != null) return cached;
        try {
            Context ctx = ApplicationLoader.applicationContext;
            if (ctx == null) return null;
            File dir = new File(ctx.getCacheDir(), "hoka_gifts");
            if (!dir.exists()) dir.mkdirs();
            File file = new File(dir, asset);
            if (!file.exists() || file.length() == 0) {
                try (InputStream in = ctx.getAssets().open("hoka_gifts/" + asset);
                     FileOutputStream out = new FileOutputStream(file)) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
            }
            TLRPC.TL_document doc = new TLRPC.TL_document();
            doc.id = giftId;
            doc.access_hash = giftId;
            doc.file_reference = new byte[0];
            doc.date = (int) (System.currentTimeMillis() / 1000);
            doc.mime_type = "application/x-tgsticker";
            doc.size = file.length();
            doc.dc_id = 2;
            doc.localPath = file.getAbsolutePath();
            TLRPC.TL_documentAttributeSticker sticker =
                    new TLRPC.TL_documentAttributeSticker();
            sticker.alt = alt;
            doc.attributes.add(sticker);
            TLRPC.TL_documentAttributeImageSize img =
                    new TLRPC.TL_documentAttributeImageSize();
            img.w = 100; img.h = 100;
            doc.attributes.add(img);
            TLRPC.TL_documentAttributeFilename fn =
                    new TLRPC.TL_documentAttributeFilename();
            fn.file_name = asset;
            doc.attributes.add(fn);
            copyToAttach(doc, file);
            GIFT_DOCS.put(asset, doc);
            BY_ID.put(doc.id, doc);
            return doc;
        } catch (Exception e) {
            Log.w(HokaApi.TAG, "Hoka gift document failed " + asset, e);
            return null;
        }
    }

    public static ArrayList<TLRPC.Document> documents() {
        ArrayList<TLRPC.Document> out = new ArrayList<>();
        if (cachedSets != null) {
            for (TLRPC.TL_messages_stickerSet set : cachedSets) {
                out.addAll(set.documents);
            }
        }
        return out;
    }

    private static volatile boolean remoteDownloading = false;
    private static final java.util.Set<String> REMOTE_INSTALLED =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());
    private static final java.util.Map<String, TLRPC.TL_messages_stickerSet>
            REMOTE_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Large premium packs (107MB total) download on demand from Ava's repo
     * release assets into the ORIGINAL emoji/sticker panel and cache on
     * device; core packs are bundled in the APK. Manifest:
     * assets/hoka_emoji/remote-packs.json.
     */
    private static void installRemotePacks(MediaDataController controller,
                                           int type, boolean emoji) {
        // ANR fix: once per type per process. Re-scanning/downloading-checking
        // every panel open thrashed IO on Ava's phone (94% CPU, kernel 80%).
        String remoteKey = installKey(controller, type);
        if (!REMOTE_INSTALLED.add(remoteKey)) return;
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) { REMOTE_INSTALLED.remove(remoteKey); return; }
        try {
            org.json.JSONArray packs;
            try (InputStream in = ctx.getAssets().open("hoka_emoji/remote-packs.json")) {
                packs = new org.json.JSONArray(new String(readAll(in), "UTF-8"));
            }
            java.util.ArrayList<org.json.JSONObject> missing = new java.util.ArrayList<>();
            for (int i = 0; i < packs.length(); i++) {
                org.json.JSONObject pack = packs.getJSONObject(i);
                boolean packEmoji = !"sticker".equals(pack.optString("kind", "emoji"));
                if (packEmoji != emoji) continue;
                String dir = pack.getString("dir");
                File packDir = new File(ctx.getFilesDir(), "hoka_packs/" + dir);
                if (packDir.isDirectory() && packDir.list() != null
                        && packDir.list().length > 1) {
                    // v9: cache built remote packs; rebuilding thousands of
                    // documents on every panel open was the chat lag.
                    TLRPC.TL_messages_stickerSet set = REMOTE_CACHE.get(dir);
                    if (set == null) {
                        set = buildFilePack(packDir,
                                pack.optString("title", dir),
                                pack.optString("short_name", dir),
                                884000L + i * 1000L, 885000L + i * 20000L, emoji);
                        if (set != null) REMOTE_CACHE.put(dir, set);
                    }
                    if (set != null && !set.documents.isEmpty()) {
                        queueRemoteInstall(controller, type, set);
                    }
                } else {
                    pack.put("_idx", i);
                    missing.add(pack);
                }
            }
            if (!missing.isEmpty()) {
                remoteDownloading = true;
                // v10: 28 remote packs; download 2 in parallel so every
                // premium pack appears quickly instead of one-by-one.
                java.util.concurrent.ExecutorService pool =
                        java.util.concurrent.Executors.newFixedThreadPool(1);
                java.util.concurrent.atomic.AtomicInteger remaining =
                        new java.util.concurrent.atomic.AtomicInteger(missing.size());
                for (org.json.JSONObject pack : missing) {
                    pool.execute(() -> {
                        try {
                            downloadPack(ctx, pack);
                            String dir = pack.getString("dir");
                            File packDir = new File(ctx.getFilesDir(),
                                    "hoka_packs/" + dir);
                            int idx = pack.optInt("_idx", 0);
                            TLRPC.TL_messages_stickerSet set = buildFilePack(packDir,
                                    pack.optString("title", dir),
                                    pack.optString("short_name", dir),
                                    884000L + idx * 1000L,
                                    885000L + idx * 20000L, emoji);
                            if (set != null) REMOTE_CACHE.put(dir, set);
                            if (set != null && !set.documents.isEmpty()) {
                                queueRemoteInstall(controller, type, set);
                            }
                            Log.d(HokaApi.TAG, "Remote pack ready: " + dir);
                        } catch (Exception e) {
                            Log.w(HokaApi.TAG, "Remote pack download failed", e);
                        } finally {
                            if (remaining.decrementAndGet() == 0) {
                                remoteDownloading = false;
                                pool.shutdown();
                            }
                        }
                    });
                }
            }
        } catch (Exception e) {
            Log.w(HokaApi.TAG, "Remote packs install failed", e);
        }
    }

    // Debounced remote-pack installs: one grid rebuild per batch instead
    // of one per pack (28 rebuilds froze the panel, Ava ANR 2027-01-02).
    private static final java.util.Map<Integer,
            java.util.ArrayList<TLRPC.TL_messages_stickerSet>> PENDING_REMOTE =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Set<Integer> REMOTE_FLUSH_SCHEDULED =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());

    private static void queueRemoteInstall(MediaDataController controller, int type,
                                           TLRPC.TL_messages_stickerSet set) {
        synchronized (PENDING_REMOTE) {
            PENDING_REMOTE.computeIfAbsent(type,
                    k -> new java.util.ArrayList<>()).add(set);
        }
        if (!REMOTE_FLUSH_SCHEDULED.add(type)) return;
        org.telegram.messenger.AndroidUtilities.runOnUIThread(() -> {
            REMOTE_FLUSH_SCHEDULED.remove(type);
            java.util.ArrayList<TLRPC.TL_messages_stickerSet> batch;
            synchronized (PENDING_REMOTE) {
                batch = PENDING_REMOTE.remove(type);
            }
            if (batch != null && !batch.isEmpty()) {
                controller.hokaInstallStickerSets(type, batch);
            }
        }, 900);
    }

    private static void AndroidUtilitiesRun(Runnable r) {
        org.telegram.messenger.AndroidUtilities.runOnUIThread(r);
    }

    private static void downloadPack(Context ctx, org.json.JSONObject pack)
            throws Exception {
        String dir = pack.getString("dir");
        String url = pack.getString("url");
        File packDir = new File(ctx.getFilesDir(), "hoka_packs/" + dir);
        File tmpDir = new File(ctx.getFilesDir(), "hoka_packs/" + dir + ".tmp");
        if (!tmpDir.exists()) tmpDir.mkdirs();
        java.net.HttpURLConnection conn =
                (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(120000);
        conn.setInstanceFollowRedirects(true);
        try (InputStream in = conn.getInputStream();
             java.util.zip.ZipInputStream zip = new java.util.zip.ZipInputStream(in)) {
            java.util.zip.ZipEntry entry;
            byte[] buf = new byte[16384];
            while ((entry = zip.getNextEntry()) != null) {
                String name = new File(entry.getName()).getName();
                if (name.isEmpty()) continue;
                File out = new File(tmpDir, name);
                try (FileOutputStream fos = new FileOutputStream(out)) {
                    int n;
                    while ((n = zip.read(buf)) > 0) fos.write(buf, 0, n);
                }
            }
        }
        if (packDir.exists()) {
            File[] old = packDir.listFiles();
            if (old != null) for (File f : old) f.delete();
            packDir.delete();
        }
        if (!tmpDir.renameTo(packDir)) {
            throw new Exception("pack rename failed " + dir);
        }
    }

    /** Build a pack from downloaded files on disk (emoji.json alt mapping). */
    private static TLRPC.TL_messages_stickerSet buildFilePack(
            File packDir, String title, String shortName,
            long setId, long docIdBase, boolean emoji) throws Exception {
        File[] files = packDir.listFiles();
        if (files == null || files.length == 0) return null;
        java.util.Arrays.sort(files, java.util.Comparator.comparing(File::getName));
        java.util.Map<String, String> alts = new java.util.HashMap<>();
        File meta = new File(packDir, "emoji.json");
        if (meta.exists()) {
            try {
                org.json.JSONArray arr = new org.json.JSONArray(new String(
                        java.nio.file.Files.readAllBytes(meta.toPath()), "UTF-8"));
                for (int i = 0; i < arr.length(); i++) {
                    org.json.JSONObject o = arr.getJSONObject(i);
                    alts.put(o.getString("file"), o.optString("alt", "😀"));
                }
            } catch (Exception ignored) {}
        }
        TLRPC.TL_messages_stickerSet set = new TLRPC.TL_messages_stickerSet();
        TLRPC.TL_stickerSet info = new TLRPC.TL_stickerSet();
        info.id = setId;
        info.access_hash = setId;
        info.title = title;
        info.short_name = shortName;
        info.hash = 10;
        info.emojis = emoji;
        info.installed = true;
        if (emoji) info.flags |= (1 << 7);
        for (File f : files) {
            String l = f.getName().toLowerCase(java.util.Locale.US);
            if (l.endsWith(".tgs")) info.animated = true;
            if (l.endsWith(".webm")) info.video = true;
        }
        set.set = info;
        TLRPC.TL_stickerPack pack = new TLRPC.TL_stickerPack();
        pack.emoticon = "😀";
        set.packs.add(pack);
        int i = 0;
        for (File file : files) {
            String lower = file.getName().toLowerCase(java.util.Locale.US);
            if (!(lower.endsWith(".webp") || lower.endsWith(".png")
                    || lower.endsWith(".webm") || lower.endsWith(".tgs"))) continue;
            TLRPC.TL_document doc = new TLRPC.TL_document();
            doc.id = docIdBase + i;
            doc.access_hash = docIdBase + i;
            doc.file_reference = new byte[0];
            doc.date = (int) (System.currentTimeMillis() / 1000);
            doc.mime_type = lower.endsWith(".webm") ? "video/webm"
                    : lower.endsWith(".tgs") ? "application/x-tgsticker"
                    : lower.endsWith(".png") ? "image/png" : "image/webp";
            doc.size = file.length();
            doc.dc_id = 2;
            doc.localPath = file.getAbsolutePath();
            String alt = alts.getOrDefault(file.getName(), "😀");
            if (emoji) {
                TLRPC.TL_documentAttributeCustomEmoji attr =
                        new TLRPC.TL_documentAttributeCustomEmoji();
                attr.alt = alt;
                attr.free = true;
                TLRPC.TL_inputStickerSetID sid = new TLRPC.TL_inputStickerSetID();
                sid.id = setId;
                sid.access_hash = setId;
                attr.stickerset = sid;
                doc.attributes.add(attr);
            } else {
                TLRPC.TL_documentAttributeSticker attr =
                        new TLRPC.TL_documentAttributeSticker();
                attr.alt = alt;
                TLRPC.TL_inputStickerSetID sid2 = new TLRPC.TL_inputStickerSetID();
                sid2.id = setId; sid2.access_hash = setId;
                attr.stickerset = sid2;
                doc.attributes.add(attr);
            }
            TLRPC.TL_documentAttributeImageSize img =
                    new TLRPC.TL_documentAttributeImageSize();
            img.w = 100; img.h = 100;
            doc.attributes.add(img);
            TLRPC.TL_documentAttributeFilename fn =
                    new TLRPC.TL_documentAttributeFilename();
            fn.file_name = file.getName();
            doc.attributes.add(fn);
            copyToAttach(doc, file);
            set.documents.add(doc);
            pack.documents.add(doc.id);
            BY_ID.put(doc.id, doc);
            i++;
        }
        info.count = set.documents.size();
        return set;
    }

    private static boolean isJpeg(File f) {
        try (InputStream in = new java.io.FileInputStream(f)) {
            return in.read() == 0xFF && in.read() == 0xD8;
        } catch (Exception e) {
            return false;
        }
    }

    private static void writeJpegThumb(File src, File dst) {
        try {
            android.graphics.Bitmap bmp =
                    android.graphics.BitmapFactory.decodeFile(src.getAbsolutePath());
            if (bmp == null) return;
            int max = 256;
            if (bmp.getWidth() > max || bmp.getHeight() > max) {
                float scale = Math.min((float) max / bmp.getWidth(),
                        (float) max / bmp.getHeight());
                bmp = android.graphics.Bitmap.createScaledBitmap(bmp,
                        Math.max(1, (int) (bmp.getWidth() * scale)),
                        Math.max(1, (int) (bmp.getHeight() * scale)), true);
            }
            // JPEG has no alpha: composite on white like Telegram thumbs.
            android.graphics.Bitmap flat = android.graphics.Bitmap.createBitmap(
                    bmp.getWidth(), bmp.getHeight(),
                    android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas canvas = new android.graphics.Canvas(flat);
            canvas.drawColor(android.graphics.Color.WHITE);
            canvas.drawBitmap(bmp, 0, 0, null);
            try (FileOutputStream out = new FileOutputStream(dst)) {
                flat.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, out);
            }
        } catch (Exception e) {
            Log.w(HokaApi.TAG, "Hoka jpeg thumb failed", e);
        }
    }


    private static void writeWebpThumb(File src, File dst) {
        try {
            android.graphics.Bitmap bmp =
                    android.graphics.BitmapFactory.decodeFile(src.getAbsolutePath());
            if (bmp == null) return;
            try (FileOutputStream out = new FileOutputStream(dst)) {
                bmp.compress(android.graphics.Bitmap.CompressFormat.WEBP, 90, out);
            }
        } catch (Exception e) {
            Log.w(HokaApi.TAG, "Hoka webp thumb failed", e);
        }
    }

    /** Local available reactions (MTProto getAvailableReactions is blocked
     *  in Hoka mode, which left the long-press bar empty). Original
     *  ReactionsContainerLayout renders these; icons fall back to the
     *  original Emoji drawable when no server animation documents exist. */
    public static java.util.ArrayList<TLRPC.TL_availableReaction> buildReactions() {
        String[] emojis = {"❤", "👍", "👎", "🔥", "🥰", "👏", "😁", "🤔",
                "🤯", "😱", "🤬", "😢", "🎉", "🤩", "🤮", "💩", "🙏", "👌",
                "🕊", "🤡", "🥱", "🥴", "😍", "🐳", "❤️‍🔥", "🌚", "🌭",
                "💯", "🤣", "⚡", "🍌", "🏆", "💔", "🤨", "😐", "🍓", "🍾",
                "💋", "🖕", "😈", "😴", "😭", "🤓", "👻", "👨‍💻", "👀",
                "🎃", "🙈", "😇", "😨", "🤝", "✍", "🤗", "🫡", "🎅",
                "🎄", "☃️", "💅", "🤪", "🗿", "🆒", "💘", "🙉", "🦄",
                "😘", "💊", "🙊", "😎", "👾", "🤷", "😡"};
        java.util.ArrayList<TLRPC.TL_availableReaction> out =
                new java.util.ArrayList<>();
        for (String e : emojis) {
            TLRPC.TL_availableReaction r = new TLRPC.TL_availableReaction();
            r.reaction = e;
            r.title = e;
            out.add(r);
        }
        return out;
    }
}
