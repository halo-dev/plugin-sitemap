package run.halo.sitemap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class UrlFingerprintSetTest {

    @Test
    void deduplicatesAndGrowsWhileKeepingMembership() {
        var set = new UrlFingerprintSet();

        for (int i = 0; i < 10_000; i++) {
            assertTrue(set.addIfAbsent("/posts/" + i));
        }
        for (int i = 0; i < 10_000; i++) {
            assertFalse(set.addIfAbsent("/posts/" + i));
            assertTrue(set.contains("/posts/" + i));
        }

        assertEquals(10_000, set.size());
        assertFalse(set.contains("/posts/missing"));
    }

    @Test
    void mergesAndClearsFingerprints() {
        var left = new UrlFingerprintSet();
        var right = new UrlFingerprintSet();
        for (int i = 0; i < 500; i++) {
            left.addIfAbsent("/left/" + i);
            right.addIfAbsent("/right/" + i);
        }

        left.addAll(right);

        assertEquals(1_000, left.size());
        assertTrue(left.contains("/right/499"));
        assertFalse(left.addIfAbsent("/left/0"));

        left.clear();
        assertEquals(0, left.size());
        assertFalse(left.contains("/left/0"));
    }
}
