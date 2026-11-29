// SPDX-License-Identifier: GPL-3.0-only
package android.graphics;

/** Minimal desktop JVM stub for ColorMath unit tests. */
public final class Color {
    public static int rgb(int red, int green, int blue) {
        return 0xFF000000 | ((red & 0xFF) << 16) | ((green & 0xFF) << 8) | (blue & 0xFF);
    }
}
