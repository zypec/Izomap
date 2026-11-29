package dev.zypec.izomap.config;

import dev.zypec.izomap.camera.Camera;
import dev.zypec.izomap.map.GridOption;
import dev.zypec.izomap.render.AspectRatio;
import dev.zypec.izomap.render.ColorFilter;
import dev.zypec.izomap.render.PhotoStyle;
import dev.zypec.izomap.render.SkyOption;
import org.bukkit.entity.Player;
import org.bukkit.permissions.Permissible;

/**
 * Every permission node the plugin asks about, and what each one lets through.
 *
 * <h2>Whole area, or one option</h2>
 *
 * <p>Settings that offer a list — filters, skies, aspect ratios — are asked about twice:
 * {@code izomap.filter} grants <b>all</b> of them, {@code izomap.filter.WARM} grants that
 * one. A player passes on either, so a server can hand out the whole area to its staff
 * and a single option to everyone else without writing two systems.</p>
 *
 * <h2>One value of each setting is always free</h2>
 *
 * <p>{@code ORIGINAL}, the {@code NONE} sky and the {@code FAST} style need no permission
 * at all. Each is the cheapest member of its group and the value a camera starts on, so a
 * player who holds nothing can still take a photo — the permissions decide how expensive
 * a photo may get, not whether one may be taken.</p>
 *
 * <h2>Resolution is a number, not a list</h2>
 *
 * <p>Grid size is the one setting where the cost is continuous, so it uses the numeric
 * form ({@link PermissionLimit}): {@code izomap.max_map_tiles.32} allows any grid up to
 * 32 map tiles. A 16:9 photo starts at 8 tiles and a 16x9 grid is 144, so this is the
 * node that actually decides what a render costs the server.</p>
 */
public final class Permissions {

    /** Creating and adjusting cameras, and taking photos. */
    public static final String CAMERA = "izomap.camera";
    /** Acting on other players' cameras and photos. */
    public static final String ADMIN = "izomap.admin";
    /** Opening the web editor. */
    public static final String EDITOR = "izomap.editor";
    /** Writing a photo out as a PNG. */
    public static final String EXPORT = "izomap.export";
    /** Block textures in a photo, where the server has them on; they cost no more than flat colors. */
    public static final String TEXTURES = "izomap.textures";
    /** Teleporting to a camera: off for players by default, it is free travel. */
    public static final String TELEPORT = "izomap.teleport";
    /** The expensive style; {@code FAST} is free. */
    public static final String STYLE_SHARP = "izomap.style.sharp";
    /** The shader style: sharp, plus a shadow ray per hit and a finishing pass. */
    public static final String STYLE_SHADER = "izomap.style.shader";
    /** Depth of field: a second pass over every pixel of the image. */
    public static final String FOCUS = "izomap.focus";
    /** Distance fog. */
    public static final String FOG = "izomap.fog";
    /**
     * The sun, the moon and the stars in the sky. Under {@code izomap.sky} by name but
     * not one of its options: it says what a sky <b>holds</b>, not which sky it is.
     */
    public static final String SKY_BODIES = "izomap.sky.bodies";

    /**
     * Having a block built behind a photo's frames where nothing is there to hang them
     * on. The block comes from nowhere, so in survival it is free building material.
     */
    public static final String BACKING = "izomap.backing";

    /** Area nodes; a single option is {@code <area>.<NAME>}. */
    public static final String FILTER = "izomap.filter";
    public static final String SKY = "izomap.sky";
    public static final String RATIO = "izomap.ratio";
    public static final String FRAME = "izomap.frame";

    /**
     * Numeric prefix for the map tiles one photo may cover. Deliberately not declared in
     * {@code paper-plugin.yml}; see {@link PermissionLimit}.
     */
    public static final String MAX_MAP_TILES = "izomap.max_map_tiles";

    private Permissions() {
    }

    /**
     * Whether the holder may use one option of an area, by holding either the area or
     * that option.
     */
    public static boolean allows(Permissible who, String area, String option) {
        return who.hasPermission(area) || who.hasPermission(area + "." + option);
    }

    /**
     * {@code FAST} is free; {@code SHARP} traces every pixel and is not.
     */
    public static boolean style(Permissible who, PhotoStyle style) {
        return switch (style) {
            case FAST -> true;
            case SHARP -> who.hasPermission(STYLE_SHARP);
            case SHADER -> who.hasPermission(STYLE_SHADER);
        };
    }

    /**
     * Depth of field has no free member: sharp everywhere is the photo this plugin has
     * always taken, so a player without this is not being kept from anything.
     */
    public static boolean focus(Permissible who) {
        return who.hasPermission(FOCUS);
    }

    /**
     * Fog has no free member either: no fog is the photo as it always was.
     */
    public static boolean fog(Permissible who) {
        return who.hasPermission(FOG);
    }

    public static boolean textures(Permissible who) {
        return who.hasPermission(TEXTURES);
    }

    public static boolean filter(Permissible who, ColorFilter filter) {
        return ColorFilter.ORIGINAL.id().equals(filter.id()) || allows(who, FILTER, filter.id());
    }

    public static boolean sky(Permissible who, SkyOption sky) {
        return sky == SkyOption.NONE || allows(who, SKY, sky.name());
    }

    /**
     * Whether the holder may put bodies in the sky. Every sky can be shot without them,
     * so this keeps nobody from taking a photo.
     */
    public static boolean skyBodies(Permissible who) {
        return who.hasPermission(SKY_BODIES);
    }

    /**
     * Whether the player may adjust a camera, shoot with it or take it down: its owner, or
     * an admin. Everybody else may only watch its preview; picking a camera up deletes
     * every photo it took, and turning one moves what its owner is framing.
     */
    public static boolean edit(Player who, Camera camera) {
        return camera.owner().equals(who.getUniqueId()) || who.hasPermission(ADMIN);
    }

    /**
     * Whether a backing block may be built for this player's photos. Without it a photo
     * hangs only where every frame has a solid block behind it already.
     */
    public static boolean backing(Permissible who) {
        return who.hasPermission(BACKING);
    }

    public static boolean ratio(Permissible who, AspectRatio ratio) {
        return allows(who, RATIO, ratio.name());
    }

    /**
     * Frames have no free member: a photo without one is the unframed photo, so there is
     * nothing a player who holds none of these is being kept from.
     */
    public static boolean frame(Permissible who, String frameId) {
        return allows(who, FRAME, frameId);
    }

    /**
     * Map tiles this player's photos may cover, from {@code izomap.max_map_tiles.<n>} or
     * the configured default.
     */
    public static int mapTiles(Player player, int configured) {
        return PermissionLimit.resolve(player, MAX_MAP_TILES, configured);
    }

    /**
     * Whether a grid fits the player's tile allowance.
     */
    public static boolean grid(Player player, GridOption grid, int configured) {
        var limit = mapTiles(player, configured);
        return limit == PermissionLimit.UNLIMITED || grid.tileCount() <= limit;
    }
}
