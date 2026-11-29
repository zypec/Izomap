package dev.zypec.izomap.render;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.HashMap;

import static dev.zypec.izomap.render.BlockTextures.DOWN;
import static dev.zypec.izomap.render.BlockTextures.EAST;
import static dev.zypec.izomap.render.BlockTextures.NORTH;
import static dev.zypec.izomap.render.BlockTextures.SOUTH;
import static dev.zypec.izomap.render.BlockTextures.UP;
import static dev.zypec.izomap.render.BlockTextures.WEST;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A texel is found by turning the hit back through the variant's rotation; getting a
 * sign wrong puts a log's rings on its bark, so the turns are checked against the
 * blockstates the game ships.
 */
class BlockTexturesTest {

    private static final int END = 0xCC2222;
    private static final int TOP_ROW = 0x2222CC;
    private static final int BOTTOM_ROW = 0x22CC22;

    /**
     * A column model (cube_column): the end on top and bottom, the side around it; the
     * side is blue along its top half and green along its bottom half.
     */
    private static BlockTextures.Layer[][] column() throws IOException {
        var end = new BlockTextures.Layer(texture((x, y) -> END), -1, 0);
        var side = new BlockTextures.Layer(texture((x, y) -> y < 8 ? TOP_ROW : BOTTOM_ROW), -1, 0);
        var layers = new BlockTextures.Layer[6][];
        layers[UP] = new BlockTextures.Layer[]{end};
        layers[DOWN] = new BlockTextures.Layer[]{end};
        for (var face : new int[]{NORTH, SOUTH, WEST, EAST})
            layers[face] = new BlockTextures.Layer[]{side};
        return layers;
    }

    private static BlockTextures.Model model(BlockTextures.Layer[][] layers, int rotX, int rotY) {
        return new BlockTextures.Model(new BlockTextures.Variant[]{
                new BlockTextures.Variant(layers, 0, rotX, rotY, 1)}, 1);
    }

    @Test
    @DisplayName("an upright log shows its rings on top and its bark the right way up")
    void uprightLog() throws IOException {
        var log = model(column(), 0, 0);
        assertEquals(END, BlockTextures.sample(log, 0, 0, 0, UP, 0.5, 1.0, 0.5, -1));
        assertEquals(TOP_ROW, BlockTextures.sample(log, 0, 0, 0, NORTH, 0.5, 0.9, 0.0, -1));
        assertEquals(BOTTOM_ROW, BlockTextures.sample(log, 0, 0, 0, NORTH, 0.5, 0.1, 0.0, -1));
    }

    @Test
    @DisplayName("a log along z (x=90) shows its rings north and south, bark on top")
    void logAlongZ() throws IOException {
        var log = model(column(), 90, 0);
        assertEquals(END, BlockTextures.sample(log, 0, 0, 0, NORTH, 0.5, 0.5, 0.0, -1));
        assertEquals(END, BlockTextures.sample(log, 0, 0, 0, SOUTH, 0.5, 0.5, 1.0, -1));
        assertTrue(BlockTextures.sample(log, 0, 0, 0, UP, 0.5, 1.0, 0.5, -1) != END);
        assertTrue(BlockTextures.sample(log, 0, 0, 0, EAST, 1.0, 0.5, 0.5, -1) != END);
    }

    @Test
    @DisplayName("a log along x (x=90, y=90) shows its rings east and west")
    void logAlongX() throws IOException {
        var log = model(column(), 90, 90);
        assertEquals(END, BlockTextures.sample(log, 0, 0, 0, EAST, 1.0, 0.5, 0.5, -1));
        assertEquals(END, BlockTextures.sample(log, 0, 0, 0, WEST, 0.0, 0.5, 0.5, -1));
        assertTrue(BlockTextures.sample(log, 0, 0, 0, NORTH, 0.5, 0.5, 0.0, -1) != END);
        assertTrue(BlockTextures.sample(log, 0, 0, 0, UP, 0.5, 1.0, 0.5, -1) != END);
    }

    @Test
    @DisplayName("a quarter turn (y=90) carries the north face to the east, as stairs face")
    void quarterTurn() throws IOException {
        var front = new BlockTextures.Layer(texture((x, y) -> END), -1, 0);
        var back = new BlockTextures.Layer(texture((x, y) -> TOP_ROW), -1, 0);
        var layers = new BlockTextures.Layer[6][];
        for (var face = 0; face < 6; face++)
            layers[face] = new BlockTextures.Layer[]{face == NORTH ? front : back};
        var turned = model(layers, 0, 90);
        assertEquals(END, BlockTextures.sample(turned, 0, 0, 0, EAST, 1.0, 0.5, 0.5, -1));
        assertEquals(TOP_ROW, BlockTextures.sample(turned, 0, 0, 0, NORTH, 0.5, 0.5, 0.0, -1));
    }

    @Test
    @DisplayName("a tinted face is multiplied by the biome's color, or the fixed one without")
    void tint() throws IOException {
        var gray = new BlockTextures.Layer(texture((x, y) -> 0x808080), 0x91BD59, 0);
        var layers = new BlockTextures.Layer[6][];
        layers[UP] = new BlockTextures.Layer[]{gray};
        var grass = model(layers, 0, 0);
        assertEquals(0x485E2C, BlockTextures.sample(grass, 0, 0, 0, UP, 0.5, 1.0, 0.5, -1));
        assertEquals(0x401010, BlockTextures.sample(grass, 0, 0, 0, UP, 0.5, 1.0, 0.5, 0x802020));
    }

    @Test
    @DisplayName("a random variant is fixed by position and follows the weights")
    void randomVariants() throws IOException {
        var layers = column();
        var heavy = new BlockTextures.Variant(layers, 0, 0, 0, 3);
        var light = new BlockTextures.Variant(layers, 0, 0, 90, 4);
        var model = new BlockTextures.Model(new BlockTextures.Variant[]{heavy, light}, 4);
        var counts = new HashMap<BlockTextures.Variant, Integer>();
        for (var x = 0; x < 64; x++) {
            for (var z = 0; z < 64; z++) {
                var picked = model.at(x, 64, z);
                assertSame(picked, model.at(x, 64, z));
                counts.merge(picked, 1, Integer::sum);
            }
        }
        var share = counts.getOrDefault(heavy, 0) / 4096.0;
        assertTrue(share > 0.7 && share < 0.8, "the weight-3 variant took " + share);
    }

    private interface Pixel {
        int at(int x, int y);
    }

    private static BlockTextures.Texture texture(Pixel pixel) throws IOException {
        var image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (var y = 0; y < 16; y++)
            for (var x = 0; x < 16; x++)
                image.setRGB(x, y, 0xFF000000 | pixel.at(x, y));
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return BlockTextures.Texture.of(out.toByteArray());
    }
}
