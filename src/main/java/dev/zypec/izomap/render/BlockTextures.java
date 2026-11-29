package dev.zypec.izomap.render;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.Material;
import org.bukkit.block.data.BlockData;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The game's own block textures, read out of a client jar (and any resource packs laid
 * over it), so a ray can paint the texel it landed on instead of the block's single map
 * color.
 *
 * <h2>What is resolved</h2>
 *
 * <p>The blockstate's variant for the block's state; its model's parent chain for the
 * elements and the texture variables; and per model face the elements that lie on the
 * block's boundary with the largest area (the grass block's side and its tinted overlay
 * are two of the same size), or the largest set back from it where none reaches it (a
 * slab's top). A block without such a face (water, chests, multipart
 * fences, plants drawn as crossed planes) keeps its flat map color for that face.</p>
 *
 * <h2>Where a texel comes from</h2>
 *
 * <p>The hit point is turned back through the variant's rotation into the model's own
 * space, which says which model face was hit and where on it; that face's texture is read
 * at the same place the client would put it, its own {@code rotation} included. A log on
 * its side therefore shows its bark running along it, and a block drawn with random
 * rotations (grass, sand, stone) takes one per position, picked by a hash of it and
 * weighted as the blockstate weights them, so a field does not repeat one tile.</p>
 *
 * <p>Read once into memory; afterwards only read, apart from the per-state cache, which
 * is concurrent. Render threads share one instance.</p>
 */
public final class BlockTextures {

    private static final String ROOT = "assets/minecraft/";

    /**
     * Face directions, in the order every per-face array here keeps them.
     */
    static final int UP = 0, DOWN = 1, NORTH = 2, SOUTH = 3, WEST = 4, EAST = 5;
    private static final String[] DIRECTIONS = {"up", "down", "north", "south", "west", "east"};
    private static final int[][] NORMALS = {{0, 1, 0}, {0, -1, 0}, {0, 0, -1}, {0, 0, 1}, {-1, 0, 0}, {1, 0, 0}};

    /**
     * Marks an average that the biome tint applies to, above the 24 bits of color.
     */
    private static final int TINTED = 1 << 24;

    private final Map<String, JsonObject> blockstates;
    private final Map<String, JsonObject> models;
    private final Map<String, Texture> textures;
    private final Map<Material, Entry> entries;
    private final String source;
    private final double dither;

    private BlockTextures(Map<String, JsonObject> blockstates, Map<String, JsonObject> models,
                          Map<String, Texture> textures, Map<Material, Entry> entries, String source,
                          double dither) {
        this.blockstates = blockstates;
        this.models = models;
        this.textures = textures;
        this.entries = entries;
        this.source = source;
        this.dither = dither;
    }

    /**
     * The same textures dithered by {@code spread} channel steps before the palette snap.
     */
    public BlockTextures withDither(double spread) {
        return new BlockTextures(blockstates, models, textures, entries, source, spread);
    }

    /**
     * How far a textured pixel may stray from its true color before the snap, in channel
     * steps; 0 for none.
     */
    double dither() {
        return dither;
    }

    /**
     * What the textures were read from, for the log.
     */
    public String source() {
        return source;
    }

    public int textureCount() {
        return textures.size();
    }

    /**
     * Reads every blockstate, block model and block texture of the archives, each laid
     * over the ones before it. Seconds of work: never on the main thread.
     */
    public static BlockTextures read(List<File> archives) throws IOException {
        var blockstates = new HashMap<String, JsonObject>();
        var models = new HashMap<String, JsonObject>();
        var textures = new HashMap<String, Texture>();
        var names = new ArrayList<String>();
        for (var archive : archives) {
            try (var zip = new ZipFile(archive)) {
                for (var it = zip.entries(); it.hasMoreElements(); ) {
                    var entry = it.nextElement();
                    var name = entry.getName();
                    if (!name.startsWith(ROOT))
                        continue;

                    var path = name.substring(ROOT.length());
                    if (path.startsWith("blockstates/") && path.endsWith(".json")) {
                        blockstates.put(strip(path, "blockstates/", ".json"), json(zip, entry));
                    } else if (path.startsWith("models/block/") && path.endsWith(".json")) {
                        models.put("block/" + strip(path, "models/block/", ".json"), json(zip, entry));
                    } else if (path.startsWith("textures/block/") && path.endsWith(".png")) {
                        try (var in = zip.getInputStream(entry)) {
                            var texture = Texture.of(in.readAllBytes());
                            if (texture != null)
                                textures.put("block/" + strip(path, "textures/block/", ".png"), texture);
                        } catch (IOException ignored) {
                            // One unreadable picture is that block drawn flat, not a failure.
                        }
                    }
                }
            }
            names.add(archive.getName());
        }
        if (blockstates.isEmpty() || textures.isEmpty())
            throw new IOException("No block textures in " + String.join(", ", names));
        return new BlockTextures(blockstates, models, textures, new ConcurrentHashMap<>(),
                String.join(" + ", names), 0.0);
    }

    private static String strip(String path, String prefix, String suffix) {
        return path.substring(prefix.length(), path.length() - suffix.length());
    }

    private static JsonObject json(ZipFile zip, ZipEntry entry) throws IOException {
        try (var in = zip.getInputStream(entry)) {
            var element = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            return element.isJsonObject() ? element.getAsJsonObject() : new JsonObject();
        } catch (RuntimeException ex) {
            return new JsonObject();
        }
    }

    /**
     * Whether this material's look depends on its state, so the walk has to read the
     * block's data before asking {@link #model(Material, BlockData)}.
     */
    public boolean variesByState(Material material) {
        return entry(material).varies;
    }

    /**
     * The block's look in its default state, or null where nothing of it is textured.
     */
    Model model(Material material) {
        return entry(material).fixed;
    }

    /**
     * The block's look in this state, or null where nothing of it is textured.
     */
    Model model(Material material, BlockData data) {
        var entry = entry(material);
        if (!entry.varies || data == null)
            return entry.fixed;

        var model = entry.byState.computeIfAbsent(data, d -> {
            var resolved = resolve(material, d);
            return resolved != null ? resolved : Model.NONE;
        });
        return model == Model.NONE ? null : model;
    }

    private Entry entry(Material material) {
        return entries.computeIfAbsent(material, m -> {
            if (!m.isBlock())
                return new Entry(null, false);

            BlockData data;
            try {
                data = m.createBlockData();
            } catch (RuntimeException ex) {
                return new Entry(null, false);
            }
            var state = blockstates.get(m.getKey().getKey());
            var varies = state != null && state.has("variants") && state.getAsJsonObject("variants").size() > 1;
            return new Entry(resolve(m, data), varies);
        });
    }

    private Model resolve(Material material, BlockData data) {
        try {
            return resolveOrThrow(material, data);
        } catch (RuntimeException ex) {
            // A model this reading does not understand keeps the flat color.
            return null;
        }
    }

    private Model resolveOrThrow(Material material, BlockData data) {
        var state = blockstates.get(material.getKey().getKey());
        if (state == null || !state.has("variants"))
            return null;

        var choices = pick(state.getAsJsonObject("variants"), properties(data));
        if (choices == null)
            return null;

        var tint = tinted(material);
        var variants = new ArrayList<Variant>();
        var total = 0;
        for (var choice : choices) {
            if (!choice.has("model"))
                continue;

            var built = build(bare(choice.get("model").getAsString()), tint);
            if (built == null)
                continue;

            var weight = choice.has("weight") ? Math.max(1, choice.get("weight").getAsInt()) : 1;
            total += weight;
            variants.add(new Variant(built.layers, built.average,
                    choice.has("x") ? choice.get("x").getAsInt() : 0,
                    choice.has("y") ? choice.get("y").getAsInt() : 0,
                    total));
        }
        return variants.isEmpty() ? null : new Model(variants.toArray(Variant[]::new), total);
    }

    /**
     * The alternatives of the variant whose condition every one of the block's properties
     * meets: one for most blocks, a weighted list for those drawn with random rotations.
     */
    private static List<JsonObject> pick(JsonObject variants, Map<String, String> properties) {
        for (var entry : variants.entrySet()) {
            if (!matches(entry.getKey(), properties))
                continue;

            var value = entry.getValue();
            var list = new ArrayList<JsonObject>();
            if (value.isJsonArray()) {
                for (var element : value.getAsJsonArray())
                    if (element.isJsonObject()) list.add(element.getAsJsonObject());
            } else if (value.isJsonObject()) {
                list.add(value.getAsJsonObject());
            }
            return list.isEmpty() ? null : list;
        }
        return null;
    }

    private static boolean matches(String condition, Map<String, String> properties) {
        if (condition.isEmpty())
            return true;

        for (var part : condition.split(",")) {
            var eq = part.indexOf('=');
            if (eq < 0) return false;
            if (!part.substring(eq + 1).equals(properties.get(part.substring(0, eq))))
                return false;
        }
        return true;
    }

    private static Map<String, String> properties(BlockData data) {
        var text = data.getAsString();
        var open = text.indexOf('[');
        var properties = new HashMap<String, String>();
        if (open < 0)
            return properties;

        for (var part : text.substring(open + 1, text.length() - 1).split(",")) {
            var eq = part.indexOf('=');
            if (eq > 0)
                properties.put(part.substring(0, eq), part.substring(eq + 1));
        }
        return properties;
    }

    private static String bare(String name) {
        var colon = name.indexOf(':');
        return colon < 0 ? name : name.substring(colon + 1);
    }

    private record Built(Layer[][] layers, int average) {
    }

    /**
     * Walks the model's parent chain for its elements (the nearest model that has any)
     * and the texture variables (children override parents), then keeps per model face
     * the boundary elements of the largest area. The average is of the model's first
     * texture, which is what a block too thin to have a face is drawn with.
     */
    private Built build(String modelName, int fallbackTint) {
        var variables = new HashMap<String, String>();
        JsonArray elements = null;
        var name = modelName;
        for (var depth = 0; name != null && depth < 16; depth++) {
            var model = models.get(name);
            if (model == null)
                break;

            if (model.has("textures")) {
                for (var entry : model.getAsJsonObject("textures").entrySet()) {
                    var value = entry.getValue();
                    // A texture may be written as an object with its sprite inside.
                    if (value.isJsonObject() && value.getAsJsonObject().has("sprite"))
                        value = value.getAsJsonObject().get("sprite");
                    if (value.isJsonPrimitive())
                        variables.putIfAbsent(entry.getKey(), value.getAsString());
                }
            }
            if (elements == null && model.has("elements"))
                elements = model.getAsJsonArray("elements");
            name = model.has("parent") ? bare(model.get("parent").getAsString()) : null;
        }
        if (elements == null)
            return null;

        var layers = new Layer[6][];
        var average = -1;
        var averageTinted = false;
        for (var dir = 0; dir < 6; dir++) {
            var best = 0.0;
            List<Layer> found = new ArrayList<>();
            // A face set back from the cell's edge (a slab's top) stands in where no
            // element reaches the edge.
            var inner = 0.0;
            List<Layer> innerFound = new ArrayList<>();
            for (var element : elements) {
                var e = element.getAsJsonObject();
                var faces = e.getAsJsonObject("faces");
                if (faces == null || !faces.has(DIRECTIONS[dir]))
                    continue;

                var face = faces.getAsJsonObject(DIRECTIONS[dir]);
                var texture = textures.get(resolveVariable(face.get("texture").getAsString(), variables));
                if (texture == null)
                    continue;

                var tint = face.has("tintindex") ? fallbackTint : -1;
                if (average < 0) {
                    average = texture.average;
                    averageTinted = tint >= 0;
                }
                if (e.has("rotation") && e.getAsJsonObject("rotation").has("angle")
                    && e.getAsJsonObject("rotation").get("angle").getAsDouble() != 0.0)
                    continue; // a tilted plane is not a face of the block

                var from = vector(e.getAsJsonArray("from"));
                var to = vector(e.getAsJsonArray("to"));
                var area = area(dir, from, to);
                var rotation = face.has("rotation") ? Math.floorMod(face.get("rotation").getAsInt() / 90, 4) : 0;
                var layer = new Layer(texture, tint, rotation);
                if (!onBoundary(dir, from, to)) {
                    if (area > inner + 1e-6) {
                        innerFound.clear();
                        inner = area;
                    }
                    if (area >= inner - 1e-6)
                        innerFound.add(layer);
                    continue;
                }
                if (area < best - 1e-6)
                    continue;

                if (area > best + 1e-6) {
                    found.clear();
                    best = area;
                }
                found.add(layer);
            }
            if (best < 128.0 && inner >= 128.0) {
                best = inner;
                found = innerFound;
            }
            // Under half the face covered is a thin part (a button, a torch), not a face.
            layers[dir] = best >= 128.0 && !found.isEmpty() ? found.toArray(Layer[]::new) : null;
        }
        if (average < 0)
            return null;

        return new Built(layers, averageTinted ? average | TINTED : average);
    }

    private static String resolveVariable(String reference, Map<String, String> variables) {
        var value = reference;
        for (var depth = 0; value.startsWith("#") && depth < 16; depth++)
            value = variables.getOrDefault(value.substring(1), "");
        return bare(value);
    }

    private static double[] vector(JsonArray array) {
        return new double[]{array.get(0).getAsDouble(), array.get(1).getAsDouble(), array.get(2).getAsDouble()};
    }

    private static boolean onBoundary(int dir, double[] from, double[] to) {
        return switch (dir) {
            case UP -> to[1] >= 16;
            case DOWN -> from[1] <= 0;
            case NORTH -> from[2] <= 0;
            case SOUTH -> to[2] >= 16;
            case WEST -> from[0] <= 0;
            default -> to[0] >= 16;
        };
    }

    private static double area(int dir, double[] from, double[] to) {
        var sx = to[0] - from[0];
        var sy = to[1] - from[1];
        var sz = to[2] - from[2];
        return switch (dir) {
            case UP, DOWN -> sx * sz;
            case NORTH, SOUTH -> sx * sy;
            default -> sy * sz;
        };
    }

    /**
     * The fixed color the client paints a tinted face with where no biome tint applies:
     * spruce and birch leaves carry their own, the rest take plains.
     */
    static int tinted(Material material) {
        return switch (material) {
            case SPRUCE_LEAVES -> 0x619961;
            case BIRCH_LEAVES -> 0x80A755;
            case MANGROVE_LEAVES -> 0x92C648;
            case LILY_PAD -> 0x208030;
            case WATER, BUBBLE_COLUMN, WATER_CAULDRON -> 0x3F76E4;
            default -> {
                var name = material.name();
                yield name.endsWith("_LEAVES") || material == Material.VINE ? 0x77AB2F : 0x91BD59;
            }
        };
    }

    /**
     * The color a ray finds where it entered a block, 0xRRGGBB before shading, or -1
     * where that face is not textured.
     *
     * @param face      the world face the ray entered through, {@link #UP} and the rest
     * @param fx        where in the block it entered, 0 to 1 along x; {@code fy} and
     *                  {@code fz} likewise
     * @param biomeTint the biome's color for a tinted face, or -1 for the fixed one
     */
    static int sample(Model model, int bx, int by, int bz, int face, double fx, double fy, double fz,
                      int biomeTint) {
        var variant = model.at(bx, by, bz);

        // Back through the variant's rotation into the model's own space: y first, then
        // x, the reverse of the order the client applies them in.
        var px = fx - 0.5;
        var py = fy - 0.5;
        var pz = fz - 0.5;
        var nx = NORMALS[face][0];
        var ny = NORMALS[face][1];
        var nz = NORMALS[face][2];
        for (var i = 0; i < Math.floorMod(variant.rotY / 90, 4); i++) {
            // Undoing a quarter turn clockwise seen from above: (x, z) from (z, -x).
            var t = px;
            px = pz;
            pz = -t;
            var n = nx;
            nx = nz;
            nz = -n;
        }
        for (var i = 0; i < Math.floorMod(variant.rotX / 90, 4); i++) {
            // Undoing the quarter turn that takes up to north: (y, z) from (-z, y).
            var t = py;
            py = -pz;
            pz = t;
            var n = ny;
            ny = -nz;
            nz = n;
        }
        var modelFace = faceOf(nx, ny, nz);
        var layers = variant.layers[modelFace];
        if (layers == null)
            return -1;

        var x = px + 0.5;
        var y = py + 0.5;
        var z = pz + 0.5;
        double s, t;
        switch (modelFace) {
            case UP -> { s = x; t = z; }
            case DOWN -> { s = x; t = 1 - z; }
            case NORTH -> { s = 1 - x; t = 1 - y; }
            case SOUTH -> { s = x; t = 1 - y; }
            case WEST -> { s = z; t = 1 - y; }
            default -> { s = 1 - z; t = 1 - y; }
        }

        var r = 0;
        var g = 0;
        var b = 0;
        var covered = false;
        for (var layer : layers) {
            // A face rotation turns the texture clockwise on the face.
            double u = s, v = t;
            switch (layer.rotation) {
                case 1 -> { u = t; v = 1 - s; }
                case 2 -> { u = 1 - s; v = 1 - t; }
                case 3 -> { u = 1 - t; v = s; }
                default -> { }
            }
            var texel = layer.texture.at(u, v);
            var alpha = texel >>> 24;
            if (alpha == 0)
                continue;

            var rgb = texel & 0xFFFFFF;
            if (layer.tint >= 0)
                rgb = multiply(rgb, biomeTint >= 0 ? biomeTint : layer.tint);
            if (!covered || alpha == 255) {
                r = (rgb >> 16) & 0xFF;
                g = (rgb >> 8) & 0xFF;
                b = rgb & 0xFF;
            } else {
                r = (r * (255 - alpha) + ((rgb >> 16) & 0xFF) * alpha) / 255;
                g = (g * (255 - alpha) + ((rgb >> 8) & 0xFF) * alpha) / 255;
                b = (b * (255 - alpha) + (rgb & 0xFF) * alpha) / 255;
            }
            covered = true;
        }
        if (!covered) {
            // A hole in a cutout face (leaves): what shows through is more of the same,
            // deeper in, so the face's average a shade darker.
            var first = layers[0];
            var rgb = first.texture.average;
            if (first.tint >= 0)
                rgb = multiply(rgb, biomeTint >= 0 ? biomeTint : first.tint);
            return scale(rgb, 180);
        }
        return (r << 16) | (g << 8) | b;
    }

    /**
     * The block's average color, 0xRRGGBB before shading: what a block too thin to have a
     * face of its own (a tuft of grass, a flower, a rail) is drawn with.
     */
    static int average(Model model, int biomeTint, int fallbackTint) {
        var average = model.variants[0].average;
        var rgb = average & 0xFFFFFF;
        if ((average & TINTED) != 0)
            rgb = multiply(rgb, biomeTint >= 0 ? biomeTint : fallbackTint);
        return rgb;
    }

    private static int faceOf(int x, int y, int z) {
        if (y > 0) return UP;
        if (y < 0) return DOWN;
        if (z < 0) return NORTH;
        if (z > 0) return SOUTH;
        return x < 0 ? WEST : EAST;
    }

    private static int multiply(int a, int b) {
        var r = ((a >> 16) & 0xFF) * ((b >> 16) & 0xFF) / 255;
        var g = ((a >> 8) & 0xFF) * ((b >> 8) & 0xFF) / 255;
        var bl = (a & 0xFF) * (b & 0xFF) / 255;
        return (r << 16) | (g << 8) | bl;
    }

    static int scale(int rgb, int modifier) {
        var r = ((rgb >> 16) & 0xFF) * modifier / 255;
        var g = ((rgb >> 8) & 0xFF) * modifier / 255;
        var b = (rgb & 0xFF) * modifier / 255;
        return (r << 16) | (g << 8) | b;
    }

    private record Entry(Model fixed, boolean varies, Map<BlockData, Model> byState) {
        Entry(Model fixed, boolean varies) {
            this(fixed, varies, new ConcurrentHashMap<>());
        }
    }

    /**
     * One state of a block: its variants, of which a position picks one.
     */
    static final class Model {
        static final Model NONE = new Model(new Variant[0], 0);

        final Variant[] variants;
        final int totalWeight;

        Model(Variant[] variants, int totalWeight) {
            this.variants = variants;
            this.totalWeight = totalWeight;
        }

        /**
         * The variant at a position, the same one every time it is asked.
         */
        Variant at(int x, int y, int z) {
            if (variants.length == 1)
                return variants[0];

            var h = x * 0x2FC38A1B ^ y * 0x6C8E9CF5 ^ z * 0x9E3779B1;
            h ^= h >>> 16;
            h *= 0x7FEB352D;
            h ^= h >>> 15;
            var pick = Math.floorMod(h, totalWeight);
            for (var variant : variants)
                if (pick < variant.upTo()) return variant;
            return variants[variants.length - 1];
        }
    }

    /**
     * One model as a variant places it: layers per model face, its average, the rotation,
     * and the running weight up to and including it.
     */
    record Variant(Layer[][] layers, int average, int rotX, int rotY, int upTo) {
    }

    /**
     * One texture on a face: its fixed tint color or -1 for untinted, and the face's
     * rotation in quarter turns.
     */
    record Layer(Texture texture, int tint, int rotation) {
    }

    /**
     * A texture's first frame, ARGB, and the average of its opaque texels.
     */
    static final class Texture {
        final int size;
        final int[] argb;
        final int average;

        private Texture(int size, int[] argb, int average) {
            this.size = size;
            this.argb = argb;
            this.average = average;
        }

        static Texture of(byte[] png) throws IOException {
            var image = ImageIO.read(new ByteArrayInputStream(png));
            if (image == null)
                return null;

            // An animated texture is its frames stacked; the first is square.
            var size = image.getWidth();
            if (size <= 0 || image.getHeight() < size)
                return null;

            var argb = image.getRGB(0, 0, size, size, null, 0, size);
            long r = 0, g = 0, b = 0, n = 0;
            for (var pixel : argb) {
                if ((pixel >>> 24) < 128) continue;
                r += (pixel >> 16) & 0xFF;
                g += (pixel >> 8) & 0xFF;
                b += pixel & 0xFF;
                n++;
            }
            var average = n == 0 ? 0 : (int) (r / n) << 16 | (int) (g / n) << 8 | (int) (b / n);
            return new Texture(size, argb, average);
        }

        int at(double s, double t) {
            var x = Math.clamp((int) (s * size), 0, size - 1);
            var y = Math.clamp((int) (t * size), 0, size - 1);
            return argb[y * size + x];
        }
    }
}
