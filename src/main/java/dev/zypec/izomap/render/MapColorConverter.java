package dev.zypec.izomap.render;

import dev.zypec.izomap.render.MapBaseColor.Shade;

import java.util.HashMap;
import java.util.Map;

/**
 * Snaps an arbitrary RGB color to the nearest real map color, and converts between
 * that color and the byte the map format stores.
 *
 * <p>The palette is every {@link MapBaseColor} in its four brightness variants;
 * {@link MapBaseColor#NONE} is excluded because it is transparent. Distance is
 * Euclidean in OKLab, a perceptual space: over an RGB grid it lands closer to the
 * true color by CIEDE2000 than the weighted RGB "redmean" of Bukkit's
 * {@code MapPalette}, mostly by keeping lightness, so a fog or a blur no longer
 * trades a gray for a saturated violet of the same RGB distance.</p>
 *
 * <p>Every pixel a render produces is already a palette entry (see
 * {@link IsometricRenderer}), so {@link #packedId(int)} is an exact reverse lookup
 * rather than a second color match, and {@link #argbOf(byte)} is a table read. That
 * is what makes the photo cache cheap in both directions.</p>
 *
 * <p>The tables are static and read-only, so they are safe to use from render
 * threads.</p>
 */
public final class MapColorConverter {

    /**
     * Every valid (non-transparent) map color, 0xRRGGBB.
     */
    private static final int[] PALETTE;

    /**
     * {@link #PALETTE} in OKLab: L, a, b per entry.
     */
    private static final float[] PALETTE_LAB;

    /**
     * sRGB channel byte to linear light.
     */
    private static final float[] LINEAR = new float[256];

    /**
     * 0xRRGGBB of a palette entry to its map byte.
     */
    private static final Map<Integer, Byte> ID_BY_RGB = new HashMap<>();

    /**
     * Map byte to 0xAARRGGBB; entries with no color stay transparent.
     */
    private static final int[] ARGB_BY_ID = new int[256];

    static {
        for (var i = 0; i < 256; i++) {
            var c = i / 255.0;
            LINEAR[i] = (float) (c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4));
        }

        var bases = MapBaseColor.values();
        var shades = Shade.values();
        var palette = new int[(bases.length - 1) * shades.length];
        var index = 0;
        for (var base : bases) {
            if (base == MapBaseColor.NONE)
                continue; // transparent

            for (var shade : shades) {
                var rgb = base.rgb(shade);
                var id = base.packedId(shade);
                palette[index++] = rgb;
                // Distinct bases can scale down to the same color; either byte paints
                // the same pixel, so the first one wins.
                ID_BY_RGB.putIfAbsent(rgb, id);
                ARGB_BY_ID[id & 0xFF] = 0xFF000000 | rgb;
            }
        }
        PALETTE = palette;

        PALETTE_LAB = new float[palette.length * 3];
        var lab = new float[3];
        for (var i = 0; i < palette.length; i++) {
            oklab(palette[i], lab);
            System.arraycopy(lab, 0, PALETTE_LAB, i * 3, 3);
        }
    }

    /**
     * Map format byte of an ARGB pixel: {@code baseId * 4 + shadeId}, or {@code 0}
     * (transparent) when the pixel is transparent. Colors off the palette are snapped
     * first; a render never produces one, but a corrupted buffer should not throw.
     */
    public byte packedId(int argb) {
        if ((argb >>> 24) == 0)
            return 0;

        var rgb = argb & 0xFFFFFF;
        var exact = ID_BY_RGB.get(rgb);
        if (exact != null)
            return exact;

        return ID_BY_RGB.getOrDefault(snap(rgb), (byte) 0);
    }

    /**
     * ARGB color of a map format byte; transparent for {@code 0} and unused ids.
     */
    public static int argbOf(byte packedId) {
        return ARGB_BY_ID[packedId & 0xFF];
    }

    /**
     * Maps a 0xRRGGBB color to the closest palette entry.
     */
    public int snap(int rgb) {
        var lab = new float[3];
        oklab(rgb, lab);
        var l = lab[0];
        var a = lab[1];
        var b = lab[2];

        var best = 0;
        var bestDistance = Float.MAX_VALUE;
        for (var i = 0; i < PALETTE.length; i++) {
            var dl = l - PALETTE_LAB[i * 3];
            var da = a - PALETTE_LAB[i * 3 + 1];
            var db = b - PALETTE_LAB[i * 3 + 2];
            var distance = dl * dl + da * da + db * db;
            if (distance < bestDistance) {
                bestDistance = distance;
                best = i;
            }
        }
        return PALETTE[best];
    }

    /**
     * 0xRRGGBB to OKLab (Björn Ottosson's matrices), into {@code out}.
     */
    private static void oklab(int rgb, float[] out) {
        var r = LINEAR[(rgb >> 16) & 0xFF];
        var g = LINEAR[(rgb >> 8) & 0xFF];
        var b = LINEAR[rgb & 0xFF];
        var l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b);
        var m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b);
        var s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b);
        out[0] = (float) (0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s);
        out[1] = (float) (1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s);
        out[2] = (float) (0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s);
    }
}
