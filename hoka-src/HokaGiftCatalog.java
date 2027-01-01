package org.telegram.messenger.hoka;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_stars;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Locale;

/**
 * Original Telegram star-gifts catalog (real gift IDs, real star prices,
 * original .tgs animations) served from Ava's Hoka server instead of
 * Telegram servers. Builds original TL_starGift objects so the ORIGINAL
 * GiftSheet / SendGiftSheet / profile gifts UI renders them unchanged.
 *
 * Collectibles Ava sent as t.me/nft links are built as original
 * TL_starGiftUnique objects with model/backdrop/symbol attributes, so the
 * ORIGINAL StarGiftSheet detail page (owner, traits, rarity, quantity,
 * buy button) and ResaleGiftsFragment render them unchanged, fed by
 * Hoka data. The .tgs animation and the metadata .json are the original
 * files fetched from Fragment's public NFT CDN at build time; nothing is
 * redrawn or handmade.
 */
public class HokaGiftCatalog {

    // slug(db), canonical slug, title, num, model, backdrop, symbol,
    // rarity permille model/backdrop/symbol (0 = unknown), issued, total,
    // backdrop center/edge/pattern/text colors (ARGB hex, no alpha byte
    // handling needed: full 0xFF...... values).
    private static final String[][] COLLECTIBLES = {
            {"vicecream-219304", "ViceCream-219304", "Vice Cream", "219304",
                    "Ube Cream", "Light Olive", "Spellbook", "20", "15", "2",
                    "445403", "490553", "FFB7C48A", "FF7E9B4F", "FF5F7A38", "FFFFFFFF"},
            {"plushpepe-1622", "PlushPepe-1622", "Plush Pepe", "1622",
                    "Princess", "Fandango", "Narcissus", "0", "0", "0",
                    "2825", "2861", "FFD96BC0", "FF8E3FA8", "FF6E2B8A", "FFFFFFFF"},
            {"plushpepe-858", "PlushPepe-858", "Plush Pepe", "858",
                    "Pink Galaxy", "Cyberpunk", "", "0", "0", "0",
                    "2825", "2861", "FF7A4FD0", "FF3B2A7A", "FF2A1D5C", "FFFFFFFF"},
            {"plushpepe-375", "PlushPepe-375", "Plush Pepe", "375",
                    "Gucci Leap", "Khaki Green", "Scarab", "0", "0", "0",
                    "2825", "2861", "FF9AA86B", "FF5F6E3E", "FF46522E", "FFFFFFFF"},
            {"plushpepe-1852", "PlushPepe-1852", "Plush Pepe", "1852",
                    "Hue Jester", "Sapphire", "Lion Head", "30", "20", "4",
                    "2825", "2861", "FF6FB7F2", "FF3E7BD6", "FF2B5CA8", "FFFFFFFF"},
    };

    public static boolean isCollectible(String slug) {
        if (collectibleRow(slug) != null) return true;
        if (slug == null) return false;
        for (String[] col : collectibleCollections()) {
            if (col[0].equalsIgnoreCase(slug)) return true;
        }
        return false;
    }

    private static String[] collectibleRow(String slug) {
        if (slug == null) return null;
        for (String[] row : COLLECTIBLES) {
            if (row[0].equalsIgnoreCase(slug) || row[1].equalsIgnoreCase(slug)) {
                return row;
            }
        }
        return null;
    }

    /** DB gift id (lowercase slug) for a catalog slug, or the slug itself. */
    public static String dbIdForSlug(String slug) {
        String[] row = collectibleRow(slug);
        return row != null ? row[0] : slug;
    }

    private static long derivedId(String dbSlug) {
        return 900000000000000000L + (dbSlug.hashCode() & 0x3fffffffL);
    }

    private static ArrayList<TL_stars.StarGift> cachedGifts;

    public static boolean isCached() { return cachedGifts != null; }

    /** Build the 142-gift catalog off the UI thread (ANR fix). */
    public static void buildGiftsAsync(java.util.function.Consumer<ArrayList<TL_stars.StarGift>> done) {
        if (cachedGifts != null) {
            if (done != null) done.accept(new ArrayList<>(cachedGifts));
            return;
        }
        new Thread(() -> {
            ArrayList<TL_stars.StarGift> gifts = buildGifts();
            if (done != null) {
                org.telegram.messenger.AndroidUtilities.runOnUIThread(
                        () -> done.accept(gifts));
            }
        }, "hoka-gifts").start();
    }

    public static void prewarm() {
        if (cachedGifts == null) buildGiftsAsync(null);
    }

    /** All 126 collectible collections from assets/hoka_gifts/collectibles.json
     *  (original Fragment .tgs per collection, bundled in the APK). */
    public static ArrayList<String[]> collectibleCollections() {
        ArrayList<String[]> out = new ArrayList<>();
        try {
            Context ctx = ApplicationLoader.applicationContext;
            if (ctx == null) return out;
            try (InputStream in = ctx.getAssets().open("hoka_gifts/collectibles.json")) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192]; int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                JSONArray arr = new JSONArray(bos.toString("UTF-8"));
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    out.add(new String[]{o.getString("slug"), o.getString("title"),
                            String.valueOf(o.optInt("num", 1)), o.getString("asset")});
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static long collectiblePrice(String title) {
        switch (title) {
            case "Plush Pepe": case "Algorithm Cup": case "Intelligence Cup":
                return 2000;
            case "Precious Peach": case "Durov's Cap":
            case "Durov's Glasses": case "Heart Locket":
                return 1000;
            case "Resistance Dog": case "Scared Cat": case "Heroic Helmet":
                return 500;
            case "Vice Cream":
                return 75;
            default:
                return 100;
        }
    }

    // Professional backdrop palettes (center, edge, pattern, text) rotated
    // per collection so every collectible sheet has its own original-style
    // coloured backdrop behind the Fragment animation.
    private static final String[][] BACKDROPS = {
            {"FF6FB7F2", "FF3E7BD6", "FF2B5CA8", "FFFFFFFF"},
            {"FFD96BC0", "FF8E3FA8", "FF6E2B8A", "FFFFFFFF"},
            {"FF7ED6A5", "FF3FA873", "FF2B7A52", "FFFFFFFF"},
            {"FFF2C46F", "FFD68A3E", "FFA85E2B", "FFFFFFFF"},
            {"FFF28B82", "FFD64545", "FFA82B2B", "FFFFFFFF"},
            {"FF9AA8F2", "FF5E6AD6", "FF3E4AA8", "FFFFFFFF"},
            {"FF6FD6D0", "FF3EA8A3", "FF2B7A76", "FFFFFFFF"},
            {"FFC4A6F2", "FF8A5ED6", "FF653EA8", "FFFFFFFF"},
            {"FFF2E36F", "FFD6B83E", "FFA88A2B", "FF333333"},
            {"FF8BD66F", "FF5EA83E", "FF427A2B", "FFFFFFFF"},
            {"FFF2A66F", "FFD6763E", "FFA8542B", "FFFFFFFF"},
            {"FF6F8BF2", "FF3E5ED6", "FF2B42A8", "FFFFFFFF"},
    };

    public static synchronized ArrayList<TL_stars.StarGift> buildGifts() {
        if (cachedGifts != null) return new ArrayList<>(cachedGifts);
        ArrayList<TL_stars.StarGift> out = new ArrayList<>();
        for (String[] row : HokaStars.LOCAL_CATALOG) {
            String[] col = collectibleRow(row[0]);
            if (col != null) {
                out.add(buildCollectible(row, col));
                continue;
            }
            TL_stars.TL_starGift gift = new TL_stars.TL_starGift();
            long realId;
            try {
                realId = Long.parseLong(row[0]);
            } catch (Exception e) {
                realId = derivedId(row[0]);
            }
            gift.id = realId;
            gift.gift_id = realId;
            gift.title = row[1];
            gift.slug = row[0];
            gift.stars = parseLong(row[4], 15);
            gift.convert_stars = gift.stars;
            gift.availability_remains = 999999;
            gift.availability_total = 999999;
            gift.limited = false;
            gift.sold_out = false;
            gift.sticker = HokaStickers.giftDocument(row[3], row[2], realId);
            out.add(gift);
        }
        // v10: every collectible collection (126), original Fragment file,
        // in the same original GiftSheet after the 11 regular gifts and
        // Ava's five named collectibles.
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (TL_stars.StarGift g : out) {
            if (g.slug != null) seen.add(g.slug.toLowerCase(Locale.US));
        }
        for (String[] col : collectibleCollections()) {
            if (seen.contains(col[0].toLowerCase(Locale.US))) continue;
            String[] palette = BACKDROPS[Math.abs(col[0].hashCode()) % BACKDROPS.length];
            String[] row = {col[0], col[1] + " #" + col[2], "🎁", col[3],
                    String.valueOf(collectiblePrice(col[1]))};
            String[] traits = {col[0], col[0], col[1], col[2], "", "", "",
                    "0", "0", "0", "0", "0",
                    palette[0], palette[1], palette[2], palette[3]};
            out.add(buildCollectible(row, traits));
        }
        cachedGifts = out;
        android.util.Log.d(HokaApi.TAG, "Hoka gift catalog built: " + out.size()
                + " gifts (11 regular + collectibles)");
        return new ArrayList<>(out);
    }

    private static TL_stars.TL_starGiftUnique buildCollectible(String[] row, String[] col) {
        long id = derivedId(col[0]);
        TL_stars.TL_starGiftUnique gift = new TL_stars.TL_starGiftUnique();
        gift.id = id;
        gift.gift_id = id;
        gift.title = col[2];
        gift.slug = col[1];
        gift.num = (int) parseLong(col[3], 0);
        gift.stars = parseLong(row[4], 15);
        gift.convert_stars = gift.stars;
        gift.limited = true;
        gift.sold_out = false;
        gift.availability_issued = (int) parseLong(col[10], 0);
        gift.availability_total = (int) parseLong(col[11], 0);
        gift.availability_remains = 1;
        gift.availability_resale = 1;
        gift.sticker = HokaStickers.giftDocument(row[3], row[2], id);
        // Owner on Ava's server is Ava's account (auto-granted in SQL).
        TLRPC.TL_peerUser owner = new TLRPC.TL_peerUser();
        owner.user_id = HokaStars.ADMIN_TELEGRAM_ID;
        gift.owner_id = owner;
        gift.owner_name = "Ava";
        gift.resell_amount = new ArrayList<>();
        gift.resell_amount.add(TL_stars.StarsAmount.ofStars(gift.stars));

        // Traits: original metadata .json (bundled at build time) wins,
        // the table above is the fallback for names/rarity we verified.
        String model = col[4], backdrop = col[5], symbol = col[6];
        int modelRarity = (int) parseLong(col[7], 0);
        int backdropRarity = (int) parseLong(col[8], 0);
        int symbolRarity = (int) parseLong(col[9], 0);
        JSONObject meta = readMetadata(col[0]);
        if (meta != null) {
            String[] traits = traitsFromMetadata(meta);
            if (!traits[0].isEmpty()) model = traits[0];
            if (!traits[1].isEmpty()) backdrop = traits[1];
            if (!traits[2].isEmpty()) symbol = traits[2];
        }

        if (!model.isEmpty()) {
            TL_stars.starGiftAttributeModel attr = new TL_stars.starGiftAttributeModel();
            attr.name = model;
            attr.document = gift.sticker;
            attr.rarity = rarity(modelRarity);
            gift.attributes.add(attr);
        }
        if (!symbol.isEmpty()) {
            TL_stars.starGiftAttributePattern attr = new TL_stars.starGiftAttributePattern();
            attr.name = symbol;
            attr.document = gift.sticker;
            attr.rarity = rarity(symbolRarity);
            gift.attributes.add(attr);
        }
        if (!backdrop.isEmpty()) {
            TL_stars.starGiftAttributeBackdrop attr = new TL_stars.starGiftAttributeBackdrop();
            attr.name = backdrop;
            attr.backdrop_id = (int) (id & 0x7fffffffL);
            attr.center_color = (int) parseLong(col[12], 0xFF6FB7F2L);
            attr.edge_color = (int) parseLong(col[13], 0xFF3E7BD6L);
            attr.pattern_color = (int) parseLong(col[14], 0xFF2B5CA8L);
            attr.text_color = (int) parseLong(col[15], 0xFFFFFFFFL);
            attr.rarity = rarity(backdropRarity);
            gift.attributes.add(attr);
        }
        return gift;
    }

    private static TL_stars.StarGiftAttributeRarity rarity(int permille) {
        TL_stars.TL_starGiftAttributeRarity r = new TL_stars.TL_starGiftAttributeRarity();
        r.permille = permille;
        return r;
    }

    /** Original Fragment metadata bundled as assets/hoka_gifts/gift_<slug>.json. */
    private static JSONObject readMetadata(String dbSlug) {
        try {
            Context ctx = ApplicationLoader.applicationContext;
            if (ctx == null) return null;
            try (InputStream in = ctx.getAssets().open("hoka_gifts/gift_" + dbSlug + ".json")) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                return new JSONObject(out.toString("UTF-8"));
            }
        } catch (Exception e) {
            return null;
        }
    }

    /** Returns {model, backdrop, symbol} from TON NFT metadata shapes. */
    private static String[] traitsFromMetadata(JSONObject meta) {
        String[] out = {"", "", ""};
        try {
            JSONArray attrs = meta.optJSONArray("attributes");
            if (attrs != null) {
                for (int i = 0; i < attrs.length(); i++) {
                    JSONObject a = attrs.optJSONObject(i);
                    if (a == null) continue;
                    String type = a.optString("trait_type", a.optString("type", ""))
                            .toLowerCase(Locale.US);
                    String value = a.optString("value", "");
                    if (value.isEmpty()) continue;
                    if (type.contains("model")) out[0] = value;
                    else if (type.contains("backdrop")) out[1] = value;
                    else if (type.contains("symbol") || type.contains("pattern")) out[2] = value;
                }
            }
            JSONObject props = meta.optJSONObject("properties");
            if (props != null) {
                if (out[0].isEmpty()) out[0] = props.optString("model", "");
                if (out[1].isEmpty()) out[1] = props.optString("backdrop", "");
                if (out[2].isEmpty()) out[2] = props.optString("symbol", "");
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static long parseLong(String s, long fallback) {
        try {
            if (s != null && s.startsWith("FF") && s.length() == 8) {
                return Long.parseLong(s, 16);
            }
            return Long.parseLong(s);
        } catch (Exception e) {
            return fallback;
        }
    }

    public static TL_stars.TL_starGiftUnique collectibleBySlug(String slug) {
        for (TL_stars.StarGift gift : buildGifts()) {
            if (gift instanceof TL_stars.TL_starGiftUnique
                    && gift.slug != null && gift.slug.equalsIgnoreCase(slug)) {
                return (TL_stars.TL_starGiftUnique) gift;
            }
        }
        return null;
    }

    public static String giftSlugForId(long giftId) {
        for (String[] row : HokaStars.LOCAL_CATALOG) {
            if (row[0].equals(String.valueOf(giftId))) return row[0];
        }
        return null;
    }

    public static TLRPC.Document stickerForSlug(String slug) {
        for (String[] row : HokaStars.LOCAL_CATALOG) {
            if (row[0].equalsIgnoreCase(slug)) {
                long id;
                try { id = Long.parseLong(row[0]); }
                catch (Exception ignored) { id = derivedId(row[0]); }
                return HokaStickers.giftDocument(row[3], row[2], id);
            }
        }
        return null;
    }
}
