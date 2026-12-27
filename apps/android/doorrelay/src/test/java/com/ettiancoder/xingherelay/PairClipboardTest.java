package com.ettiancoder.xingherelay;

import org.junit.Test;
import static org.junit.Assert.*;

public final class PairClipboardTest {
    @Test public void acceptsRawDigitsIncludingLeadingZerosOnlyWhileLive() {
        String raw = "000012345678";
        assertTrue(PairClipboard.canCopy(true, raw));
        assertFalse(PairClipboard.canCopy(false, raw));
        assertFalse(PairClipboard.canCopy(true, null));
    }

    @Test public void rejectsFormattedTextAndNonCodes() {
        for (String invalid : new String[]{"", "0000 1234 5678", "12345678901", "1234567890123",
                "12345678901A", "12345678901\n", "１２３４５６７８９０１２"}) {
            assertFalse(PairClipboard.canCopy(true, invalid));
        }
    }

    @Test public void onlyOriginalClipboardEntryMatches() {
        PairClipboard receipt = new PairClipboard("first", 200);
        assertTrue(receipt.matches("first", 200));
        assertFalse(receipt.matches(null, 200));
        assertFalse(receipt.matches("second", 200));
        assertFalse(receipt.matches("first", 201));
        assertFalse(new PairClipboard("first", 0).matches("first", 0));
    }
}
