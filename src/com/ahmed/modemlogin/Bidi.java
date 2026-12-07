package com.ahmed.modemlogin;

/**
 * Keeps a measurement one left-to-right run inside an Arabic sentence.
 *
 * Without this the reader sees "Mbps 26.0" instead of "26.0 Mbps": the bidi algorithm splits the
 * number from its Latin unit and lays the pieces out in the direction of the sentence. The isolate
 * characters say "this run is left to right", so the words are not reordered and the result does not
 * depend on the locale or on which digits are used.
 */
final class Bidi {

    /** U+2066 LEFT-TO-RIGHT ISOLATE ... U+2069 POP DIRECTIONAL ISOLATE. */
    private static final char LRI = '\u2066';
    private static final char PDI = '\u2069';

    private Bidi() { }

    static String ltr(String s) {
        return s == null ? "" : LRI + s + PDI;
    }
}
