package org.telegram.messenger.hoka;

import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_stars;

import java.util.ArrayList;

/**
 * Original Telegram star-gifts catalog (real gift IDs, real star prices,
 * original .tgs animations) served from Ava's Hoka server instead of
 * Telegram servers. Builds original TL_starGift objects so the ORIGINAL
 * GiftSheet / SendGiftSheet / profile gifts UI renders them unchanged.
 */
public class HokaGiftCatalog {

    public static ArrayList<TL_stars.StarGift> buildGifts() {
        ArrayList<TL_stars.StarGift> out = new ArrayList<>();
        String[][] catalog = HokaStars.LOCAL_CATALOG;
        for (String[] row : catalog) {
            TL_stars.TL_starGift gift = new TL_stars.TL_starGift();
            long realId;
            try {
                realId = Long.parseLong(row[0]);
            } catch (Exception e) {
                // Collectible slug (e.g. plushpepe-1852): stable derived id.
                realId = 900000000000000000L + (row[0].hashCode() & 0x3fffffffL);
            }
            gift.id = realId;
            gift.gift_id = realId;
            gift.title = row[1];
            gift.slug = row[0];
            try {
                gift.stars = Long.parseLong(row[4]);
            } catch (Exception e) {
                gift.stars = 15;
            }
            gift.convert_stars = gift.stars;
            gift.availability_remains = 999999;
            gift.availability_total = 999999;
            gift.limited = false;
            gift.sold_out = false;
            gift.sticker = HokaStickers.giftDocument(row[3], row[2], realId);
            out.add(gift);
        }
        return out;
    }

    public static String giftSlugForId(long giftId) {
        for (String[] row : HokaStars.LOCAL_CATALOG) {
            if (row[0].equals(String.valueOf(giftId))) return row[0];
        }
        return null;
    }

    public static TLRPC.Document stickerForSlug(String slug) {
        for (String[] row : HokaStars.LOCAL_CATALOG) {
            if (row[0].equals(slug)) {
                long id = 0;
                try { id = Long.parseLong(row[0]); }
                catch (Exception ignored) { id = 900000000000000000L + (row[0].hashCode() & 0x3fffffffL); }
                return HokaStickers.giftDocument(row[3], row[2], id);
            }
        }
        return null;
    }
}
