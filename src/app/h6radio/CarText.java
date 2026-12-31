package app.h6radio;

import java.util.Arrays;
import java.util.Locale;

/**
 * The messages the stock CAN app sends a Hiworld box in a Toyota for the display between the dials.
 * Only these two; the same line carries climate and car settings, so nothing here takes raw bytes.
 * Source: ClusterText.kt and McuCommand.kt in armeehn/device-reveng.
 */
final class CarText {
    static final int OFF = 0, LINE = 1, FREQUENCY = 2;

    private CarText() { }

    /** 0D 91 band+1 "04" .. "103.9": what the display shows by itself, right-aligned plain text. */
    static byte[] station(int band, int preset, String shown) {
        byte[] p = new byte[15];
        p[0] = 13;
        p[1] = (byte) 0x91;
        p[2] = (byte) (band + 1);
        ascii(p, 3, String.format(Locale.US, "%02d", Math.max(0, Math.min(98, preset)) + 1));
        String s = shown.length() > 10 ? shown.substring(0, 10).trim() : shown;
        ascii(p, 15 - s.length(), s);
        return framed(p);
    }

    static String frequency(int freq, boolean fm) {
        return fm ? String.format(Locale.US, "%.1f", freq / 100.0) : String.valueOf(freq);
    }

    /** 20 92 + UTF-16LE, 14 characters: a song title. */
    static byte[] title(String text) {
        byte[] p = new byte[34];
        p[0] = 32;
        p[1] = (byte) 0x92;
        for (int i = 0; i < Math.min(14, text.length()); i++) {
            p[2 + 2 * i] = (byte) text.charAt(i);
            p[3 + 2 * i] = (byte) (text.charAt(i) >> 8);
        }
        return framed(p);
    }

    private static void ascii(byte[] p, int at, String s) {
        for (int i = 0; i < s.length(); i++) p[at + i] = (byte) (s.charAt(i) < 128 ? s.charAt(i) : '?');
    }

    /** 0D 08 5A A5, the payload, and its sum less one. */
    private static byte[] framed(byte[] p) {
        byte[] out = new byte[p.length + 5];
        out[0] = 0x0D; out[1] = 0x08; out[2] = 0x5A; out[3] = (byte) 0xA5;
        int sum = -1;
        for (int i = 0; i < p.length; i++) { out[4 + i] = p[i]; sum += p[i]; }
        out[out.length - 1] = (byte) sum;
        return out;
    }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02X ", x));
        return s.toString().trim();
    }
}
