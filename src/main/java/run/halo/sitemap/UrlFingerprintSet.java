package run.halo.sitemap;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/** Compact set of 128-bit SHA-256 URL fingerprints used for build-time deduplication. */
final class UrlFingerprintSet {

    private static final int INITIAL_CAPACITY = 1024;
    private static final float LOAD_FACTOR = 0.6f;

    private final MessageDigest digest;
    private long[] first = new long[INITIAL_CAPACITY];
    private long[] second = new long[INITIAL_CAPACITY];
    private int size;
    private int threshold = (int) (INITIAL_CAPACITY * LOAD_FACTOR);

    UrlFingerprintSet() {
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    Fingerprint fingerprint(String url) {
        var hash = digest.digest(url.getBytes(StandardCharsets.UTF_8));
        long firstPart = 0;
        for (int i = 0; i < Long.BYTES; i++) {
            firstPart = (firstPart << 8) | (hash[i] & 0xFFL);
        }
        long secondPart = 0;
        for (int i = Long.BYTES; i < Long.BYTES * 2; i++) {
            secondPart = (secondPart << 8) | (hash[i] & 0xFFL);
        }
        if (firstPart == 0 && secondPart == 0) {
            firstPart = 1;
        }
        return new Fingerprint(firstPart, secondPart);
    }

    boolean contains(String url) {
        return contains(fingerprint(url));
    }

    boolean contains(Fingerprint fingerprint) {
        var mask = first.length - 1;
        var slot = slot(fingerprint.first(), mask);
        while (true) {
            var firstPart = first[slot];
            var secondPart = second[slot];
            if (firstPart == 0 && secondPart == 0) {
                return false;
            }
            if (firstPart == fingerprint.first() && secondPart == fingerprint.second()) {
                return true;
            }
            slot = (slot + 1) & mask;
        }
    }

    boolean addIfAbsent(String url) {
        return addIfAbsent(fingerprint(url));
    }

    boolean addIfAbsent(Fingerprint fingerprint) {
        if (contains(fingerprint)) {
            return false;
        }
        if (size + 1 > threshold) {
            resize();
        }
        insert(fingerprint.first(), fingerprint.second());
        return true;
    }

    void addAll(UrlFingerprintSet other) {
        for (int i = 0; i < other.first.length; i++) {
            var firstPart = other.first[i];
            var secondPart = other.second[i];
            if (firstPart != 0 || secondPart != 0) {
                addIfAbsent(new Fingerprint(firstPart, secondPart));
            }
        }
    }

    void clear() {
        Arrays.fill(first, 0);
        Arrays.fill(second, 0);
        size = 0;
    }

    int size() {
        return size;
    }

    private void resize() {
        var oldFirst = first;
        var oldSecond = second;
        var newCapacity = oldFirst.length << 1;
        first = new long[newCapacity];
        second = new long[newCapacity];
        threshold = (int) (newCapacity * LOAD_FACTOR);
        size = 0;
        for (int i = 0; i < oldFirst.length; i++) {
            var firstPart = oldFirst[i];
            var secondPart = oldSecond[i];
            if (firstPart != 0 || secondPart != 0) {
                insert(firstPart, secondPart);
            }
        }
    }

    private void insert(long firstPart, long secondPart) {
        var mask = first.length - 1;
        var slot = slot(firstPart, mask);
        while (first[slot] != 0 || second[slot] != 0) {
            slot = (slot + 1) & mask;
        }
        first[slot] = firstPart;
        second[slot] = secondPart;
        size++;
    }

    private static int slot(long firstPart, int mask) {
        return (int) (firstPart ^ (firstPart >>> 32)) & mask;
    }

    record Fingerprint(long first, long second) {}
}
