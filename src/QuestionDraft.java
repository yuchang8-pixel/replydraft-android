package app.replydraft.ime;

import android.util.Base64;
import java.util.ArrayList;
import java.util.List;

final class QuestionDraft {
    static final int MAX_ITEMS = 8;
    static final int MAX_IMAGE_BYTES = 12 * 1024 * 1024;

    private final List<Item> items = new ArrayList<>();

    List<Item> items() {
        return items;
    }

    boolean hasImage() {
        for (Item item : items) {
            if (item.image != null) {
                return true;
            }
        }
        return false;
    }

    List<Item> snapshot() {
        List<Item> snapshot = new ArrayList<>();
        for (Item item : items) {
            if (!item.text.trim().isEmpty() || item.image != null) {
                snapshot.add(new Item(item.text.trim(), item.mimeType, item.image));
            }
        }
        return snapshot;
    }

    static final class Item {
        String text;
        final String mimeType;
        final byte[] image;

        Item(String text, String mimeType, byte[] image) {
            this.text = text;
            this.mimeType = mimeType;
            this.image = image;
        }

        String imageUrl() {
            return "data:" + mimeType + ";base64," + Base64.encodeToString(image, Base64.NO_WRAP);
        }
    }
}
