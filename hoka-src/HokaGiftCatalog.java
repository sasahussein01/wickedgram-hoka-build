package org.telegram.messenger.hoka;

import org.telegram.messenger.MediaDataController;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_stars;

import java.util.ArrayList;

/**
 * Builds original Telegram StarGift objects from the Hoka gift catalog so
 * the ORIGINAL GiftSheet / profile gifts UI renders real gifts (animated
 * sticker documents bundled in the APK, or Ava's premium emoji files when
 * present) instead of loading forever from Telegram servers.
 */
public class HokaGiftCatalog {

    public static ArrayList<TL_stars.StarGift> buildGifts() {
        ArrayList<TL_stars.StarGift> out = new ArrayList<>();
        // Ensure bundled sticker documents exist.
        try {
            MediaDataController.getInstance(0)
                    .checkStickers(MediaDataController.TYPE_IMAGE);
        } catch (Exception ignored) {}
        ArrayList<TLRPC.Document> docs = HokaStickers.documents();
        String[][] catalog = HokaStars.LOCAL_CATALOG;
        for (int i = 0; i < catalog.length; i++) {
            TL_stars.TL_starGift gift = new TL_stars.TL_starGift();
            gift.id = 990000L + i;
            gift.gift_id = gift.id;
            gift.title = catalog[i][1];
            gift.slug = catalog[i][0];
            try {
                gift.stars = Long.parseLong(catalog[i][4]);
            } catch (Exception e) {
                gift.stars = 10;
            }
            gift.convert_stars = gift.stars;
            gift.availability_remains = 999999;
            gift.availability_total = 999999;
            gift.limited = false;
            gift.sold_out = false;
            // Match sticker document by asset filename when possible.
            TLRPC.Document doc = null;
            for (TLRPC.Document d : docs) {
                for (TLRPC.DocumentAttribute attr : d.attributes) {
                    if (attr instanceof TLRPC.TL_documentAttributeFilename
                            && catalog[i][3].equals(
                                    ((TLRPC.TL_documentAttributeFilename) attr).file_name)) {
                        doc = d;
                    }
                }
            }
            if (doc == null && i < docs.size()) doc = docs.get(i);
            gift.sticker = doc;
            out.add(gift);
        }
        return out;
    }

    public static String giftSlugForId(long giftId) {
        int idx = (int) (giftId - 990000L);
        if (idx >= 0 && idx < HokaStars.LOCAL_CATALOG.length) {
            return HokaStars.LOCAL_CATALOG[idx][0];
        }
        return null;
    }
}
