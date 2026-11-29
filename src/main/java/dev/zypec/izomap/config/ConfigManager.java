package dev.zypec.izomap.config;

import dev.zypec.izomap.Izomap;
import dev.zypec.izomap.render.FocusSpec;
import dev.zypec.izomap.render.FogSpec;
import dev.zypec.izomap.render.ShaderSpec;
import dev.zypec.izomap.render.ShadingSpec;
import dev.zypec.izomap.render.SkyBodiesSpec;
import dev.zypec.izomap.render.WaterSpec;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.configuration.file.FileConfiguration;

/**
 * Typed access to {@code config.yml}, keeping key names and defaults in one place.
 */
public final class ConfigManager {

    private final Izomap plugin;

    /**
     * A {@code frame-shift} at or above these lifts the whole frame above the camera,
     * which yields fully empty photos on cameras that look horizontal.
     */
    private static final double RISKY_FRAME_SHIFT = 0.25;

    /**
     * The format {@code config.yml} is written in. A change that renames or reshapes keys
     * bumps it, together with a step in {@link #upgrade} that carries an older file over.
     */
    public static final int VERSION = 1;

    public ConfigManager(Izomap plugin) {
        this.plugin = plugin;
        plugin.saveDefaultConfig();
        upgrade();
        warnRiskySettings();
    }

    public void reload() {
        plugin.reloadConfig();
        upgrade();
        warnRiskySettings();
    }

    /**
     * Brings the server's {@code config.yml} up to this version.
     *
     * <p>{@code saveDefaultConfig} keeps an existing file whole, so a key a newer version
     * added never reached an old install: it read the built-in default, invisibly, with
     * nothing in the file to change. Missing keys are now written in with their shipped
     * value, and the file saved, comments kept. A file from a newer version than this one
     * is left alone and reported, since its keys may mean something this build does not
     * know.</p>
     */
    private void upgrade() {
        var cfg = cfg();
        var version = cfg.getInt("version", 0);
        if (version > VERSION) {
            plugin.messages().warn("log.config-newer",
                    Placeholder.unparsed("version", String.valueOf(version)),
                    Placeholder.unparsed("supported", String.valueOf(VERSION)));
            return;
        }
        var shipped = cfg.getDefaults();
        if (shipped == null) return;

        var added = 0;
        for (var key : shipped.getKeys(true)) {
            if (shipped.isConfigurationSection(key) || cfg.isSet(key)) continue;
            cfg.set(key, shipped.get(key));
            added++;
        }
        if (added == 0 && version == VERSION) return;

        cfg.set("version", VERSION);
        plugin.saveConfig();
        if (added > 0)
            plugin.messages().info("log.config-upgraded",
                    Placeholder.unparsed("count", String.valueOf(added)));
    }

    /**
     * Reports settings that can silently produce empty photos. An existing
     * {@code config.yml} is never overwritten, so an old install keeps running with
     * risky values unless it is told.
     */
    private void warnRiskySettings() {
        var shift = frameShift();
        if (shift >= RISKY_FRAME_SHIFT) {
            plugin.messages().warn("log.risky-frame-shift",
                    Placeholder.unparsed("value", String.valueOf(shift)));
        }
    }

    private FileConfiguration cfg() {
        return plugin.getConfig();
    }

    // --- settings ---

    /**
     * Side length (blocks) of the widest area a capture may cover.
     *
     * <p>The single cost setting: it bounds both the number of copied chunks and the
     * distance rays may travel. Exceeding it rejects the capture.</p>
     *
     */
    public int maxCaptureArea() {
        return clamp(cfg().getInt("settings.max-capture-area", 512), 64, 4096);
    }

    /**
     * How many blocks below the ground under the camera the rays still reach; the
     * margin for terrain at the far end of the frame that sits lower than the camera.
     */
    public int renderDepth() {
        return clamp(cfg().getInt("settings.render-depth", 64), 0, 1024);
    }

    /** Number of threads the render is split across (the image is cut into bands). */
    public int renderThreads() {
        return clamp(cfg().getInt("settings.render-threads", 4), 1, 16);
    }

    /**
     * The shader style's finishing pass. Each part can be turned off with 0.
     */
    public ShaderSpec shader() {
        return new ShaderSpec(
                clamp(cfg().getDouble("photo.style.shader.grading", 0.6), 0.0, 1.0),
                clamp(cfg().getDouble("photo.style.shader.bloom", 0.35), 0.0, 1.0),
                clamp(cfg().getDouble("photo.style.shader.haze", 0.45), 0.0, 1.0),
                clamp(cfg().getDouble("photo.style.shader.vignette", 0.3), 0.0, 1.0),
                clamp(cfg().getDouble("photo.style.shader.dither", 20.0), 0.0, 128.0));
    }

    /** Whether a new camera starts with fog on. */
    public boolean defaultFog() {
        return cfg().getBoolean("photo.fog.enabled", false);
    }

    /** Where a new camera's fog begins, in blocks from the camera. */
    public double defaultFogStart() {
        return clamp(cfg().getDouble("photo.fog.start", 128.0), 0.0, 2048.0);
    }

    /** Where a new camera's fog is full, in blocks from the camera. */
    public double defaultFogEnd() {
        return clamp(cfg().getDouble("photo.fog.end", 2048.0), 1.0, 4096.0);
    }

    /** Whether fog takes the sky's color, and so needs a sky to draw. */
    public boolean fogFromSky() {
        return "sky".equalsIgnoreCase(cfg().getString("photo.fog.color", "sky").trim());
    }

    /** Whether the plugin serves the web editor. */
    public boolean editorEnabled() {
        return cfg().getBoolean("editor.enabled", true);
    }

    /**
     * The relay the editor is reached through from any browser, without a trailing slash, or
     * empty to serve the editor from {@link #editorBind()} directly. Anything that is not an
     * http(s) address counts as empty.
     */
    public String editorRelay() {
        var relay = cfg().getString("editor.relay", DEFAULT_RELAY);
        relay = relay == null ? "" : relay.trim();
        if (!relay.startsWith("https://") && !relay.startsWith("http://")) return "";
        return relay.endsWith("/") ? relay.substring(0, relay.length() - 1) : relay;
    }

    /** Izomap's own relay, deployed from relay/ in the repository. */
    public static final String DEFAULT_RELAY = "https://izomap-relay.zypec.workers.dev";

    /**
     * The address the editor listens on: {@code 127.0.0.1} keeps it to this machine,
     * {@code 0.0.0.0} opens it to every network the server is on.
     */
    public String editorBind() {
        return cfg().getString("editor.bind", "127.0.0.1");
    }

    public int editorPort() {
        return clamp(cfg().getInt("editor.port", 8790), 1, 65535);
    }

    /** Minutes an editor link keeps working without a request. */
    public int editorIdleMinutes() {
        return clamp(cfg().getInt("editor.idle-minutes", 30), 1, 1440);
    }

    /**
     * Which {@code lang/<code>.yml} players and the console read.
     */
    public String language() {
        return cfg().getString("settings.language", Messages.DEFAULT_LANGUAGE);
    }

    /**
     * Photos that may render at once; the rest wait their turn. Each holds its own chunk
     * copy until it is done, so this bounds memory as much as CPU.
     */
    public int maxConcurrentCaptures() {
        return clamp(cfg().getInt("settings.max-concurrent-captures", 2), 1, 16);
    }

    /**
     * Main-thread time a capture may spend copying chunks per tick, in milliseconds. The
     * copy carries on in the next tick, so this trades a capture's wait for the
     * server's tick time.
     */
    public int chunkCopyBudgetMs() {
        return clamp(cfg().getInt("settings.chunk-copy-budget-ms", 8), 1, 50);
    }

    /**
     * Whether every capture logs how long it took, split into copying the chunks and
     * walking the rays. The measurement new render stages are compared against; off by
     * default because a live preview renders continuously.
     */
    public boolean renderTiming() {
        return cfg().getBoolean("settings.render-timing", false);
    }

    /**
     * Whether unloaded chunks inside the frame are loaded from disk. Loading is
     * asynchronous and never stalls the main thread.
     */
    public boolean loadMissingChunks() {
        return cfg().getBoolean("settings.load-missing-chunks", true);
    }

    /**
     * Whether chunks that were never generated get generated for a capture.
     * Defaults to {@code false}: taking a photo should not grow the world.
     */
    public boolean generateMissingChunks() {
        return cfg().getBoolean("settings.generate-missing-chunks", false);
    }

    /**
     * Whether the few blocks whose vanilla map colour does not resemble them are
     * corrected. Off makes a photo match a vanilla map exactly, tuff included.
     */
    public boolean correctVanillaColors() {
        return cfg().getBoolean("settings.correct-vanilla-colors", true);
    }

    public int maxCamerasPerPlayer() {
        return cfg().getInt("settings.max-cameras-per-player", 5);
    }

    public int maxPhotosPerCamera() {
        return cfg().getInt("settings.max-photos-per-camera", 5);
    }

    /**
     * Map tiles one photo may cover, for players holding no
     * {@code izomap.max_map_tiles.<n>} of their own.
     *
     * <p>The render cost scales with this and nothing else scales as fast: a 16x9 grid is
     * 144 tiles against a 1x1's one. The default admits every small grid (up to 4x3) and
     * keeps the three big ones behind a permission.</p>
     */
    public int maxMapTiles() {
        return clamp(cfg().getInt("settings.max-map-tiles", 12), 1, 4096);
    }

    // --- camera ---

    public String displayType() {
        return cfg().getString("camera.display-type", "ITEM_DISPLAY");
    }

    public String modelMaterial() {
        return cfg().getString("camera.model-material", "SPYGLASS");
    }

    /**
     * How an {@code ITEM_DISPLAY} model is posed, as an
     * {@code ItemDisplay.ItemDisplayTransform} name. Ignored by {@code BLOCK_DISPLAY}.
     */
    public String itemDisplayTransform() {
        return cfg().getString("camera.item-display-transform", "NONE");
    }

    /**
     * Side of the click box at {@code model-scale} 1.0; the real box scales with the
     * model so a resized camera stays clickable exactly where it looks.
     */
    public double interactionSize() {
        return clamp(cfg().getDouble("camera.interaction-size", 0.6), 0.1, 3.0);
    }

    /** Zoom step as a <b>multiplier</b>, not an addend: 1.25 means 25% per tick. */
    public double zoomStep() {
        return clamp(cfg().getDouble("camera.zoom-step", 1.25), 1.01, 4.0);
    }

    /**
     * Visual size of the camera model in the world. Unrelated to photo zoom.
     */
    public double modelScale() {
        return clamp(cfg().getDouble("camera.model-scale", 1.0), 0.1, 8.0);
    }

    public double angleStep() {
        return cfg().getDouble("camera.angle-step", 15.0);
    }

    /** Distance one click moves the camera in the movement edit modes, in blocks. */
    public double moveStep() {
        return clamp(cfg().getDouble("camera.move-step", 1.0), 0.05, 16.0);
    }

    /**
     * Pitch of a newly placed camera (degrees, positive looks down). 30 is the
     * classic isometric angle, 0 is horizontal.
     */
    public double defaultPitch() {
        return clamp(cfg().getDouble("camera.default-pitch", 30.0), -90.0, 90.0);
    }

    /** Model rotation offset around X (pitch), degrees. */
    public double modelRotationX() {
        return cfg().getDouble("camera.model-rotation.x", 0.0);
    }

    /** Model rotation offset around Y (yaw), degrees. */
    public double modelRotationY() {
        return cfg().getDouble("camera.model-rotation.y", 0.0);
    }

    /** Model rotation offset around Z (roll), degrees. */
    public double modelRotationZ() {
        return cfg().getDouble("camera.model-rotation.z", 0.0);
    }

    /**
     * How long a camera stays locked to its editor after their last click.
     *
     * <p>Only one player may adjust a camera at a time; without an expiry, someone who
     * clicked once and walked away would keep it locked for good.</p>
     */
    public int editLockSeconds() {
        return clamp(cfg().getInt("camera.edit-lock-seconds", 30), 1, 3600);
    }

    // --- camera hologram ---

    /** Whether cameras carry an info hologram above their model. */
    public boolean hologramEnabled() {
        return cfg().getBoolean("camera.hologram.enabled", true);
    }

    /**
     * Height of the hologram above the anchor at {@code model-scale} 1.0; the real
     * offset scales with the model, as the click box does.
     */
    public double hologramOffsetY() {
        return clamp(cfg().getDouble("camera.hologram.offset-y", 0.6), -4.0, 8.0);
    }

    public double hologramViewRange() {
        return clamp(cfg().getDouble("camera.hologram.view-range", 1.0), 0.1, 10.0);
    }

    /** How the hologram turns, as a {@code Display.Billboard} name. */
    public String hologramBillboard() {
        return cfg().getString("camera.hologram.billboard", "CENTER");
    }

    /**
     * Hologram background: {@code default}, {@code none}/{@code transparent}, or an
     * {@code #AARRGGBB}/{@code #RRGGBB} color.
     */
    public String hologramBackground() {
        return cfg().getString("camera.hologram.background", "default");
    }

    // --- dialog ---

    /**
     * How wide the capture screen's body and inputs are drawn.
     *
     * <p>The info line names the camera and lists five settings, which wraps to three
     * rows at the vanilla width and reads badly. Minecraft accepts up to 1024.</p>
     */
    public int dialogBodyWidth() {
        return clamp(cfg().getInt("dialog.body-width", 380), 100, 1024);
    }

    // --- photo ---

    /**
     * How small a {@code FAST} photo is traced before being scaled back up. The ray
     * count falls with its square, and the image softens by the same amount.
     *
     * <p>The {@code photo.style.soft-scale} key is read as the default; it named the
     * same number while the style was called SOFT.</p>
     */
    public double styleFastScale() {
        return clamp(cfg().getDouble("photo.style.fast-scale",
                cfg().getDouble("photo.style.soft-scale", 0.5)), 0.1, 1.0);
    }

    /**
     * Whether the sky pales towards the horizon down the frame instead of being flat.
     */
    public boolean skyGradient() {
        return cfg().getBoolean("photo.sky.gradient", true);
    }

    /**
     * How far the bottom row of a gradient sky moves towards white.
     */
    public double skyHorizonBlend() {
        return clamp(cfg().getDouble("photo.sky.horizon-blend", 0.45), 0.0, 1.0);
    }

    /**
     * How far a dithered sky pixel may stray from the true color, in channel steps.
     * Zero paints flat bands instead.
     */
    public double skyDither() {
        return clamp(cfg().getDouble("photo.sky.dither", 24.0), 0.0, 128.0);
    }

    /** Sky color at the given keyframe, as 0xRRGGBB. */
    public int skyColor(String keyframe, int fallback) {
        return parseRgb(cfg().getString("photo.sky.colors." + keyframe), fallback);
    }

    /**
     * What the sky carries besides its colour, for a camera that draws them.
     *
     * <p>The sizes are ratios of the image's height rather than pixel counts, so the sun
     * covers the same share of a 128px preview and a 2048px photo. The star density is
     * the share of a fixed direction grid that holds a star; a few thousandths already
     * reads as a full sky.</p>
     */
    public SkyBodiesSpec skyBodies() {
        return new SkyBodiesSpec(
                cfg().getBoolean("photo.sky.bodies.sun", true),
                cfg().getBoolean("photo.sky.bodies.moon", true),
                cfg().getBoolean("photo.sky.bodies.stars", true),
                clamp(cfg().getDouble("photo.sky.bodies.sun-size", 0.07), 0.0, 1.0),
                clamp(cfg().getDouble("photo.sky.bodies.moon-size", 0.06), 0.0, 1.0),
                clamp(cfg().getDouble("photo.sky.bodies.star-density", 0.004), 0.0, 0.5),
                parseRgb(cfg().getString("photo.sky.bodies.sun-color"), 0xFFF6D0),
                parseRgb(cfg().getString("photo.sky.bodies.moon-color"), 0xE6E9F0),
                parseRgb(cfg().getString("photo.sky.bodies.star-color"), 0xFFFFFF),
                clamp(cfg().getDouble("photo.sky.bodies.glow", 0.5), 0.0, 1.0));
    }

    /**
     * Reads a {@code #RRGGBB} value; a malformed one falls back rather than failing a
     * capture over a colour.
     */
    private static int parseRgb(String raw, int fallback) {
        if (raw == null || raw.isBlank()) return fallback;

        var hex = raw.trim();
        if (hex.startsWith("#")) hex = hex.substring(1);
        try {
            return Integer.parseInt(hex, 16) & 0xFFFFFF;
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    /**
     * How bright the sky's light is at midnight, 0-15; 15 keeps night photos in
     * daylight as they used to be. Dawn and dusk sit between this and 15.
     */
    public int nightLight() {
        return clamp(cfg().getInt("photo.shading.night-light", 3), 0, 15);
    }

    /**
     * What may darken a surface beyond the face it shows. Every technique defaults off:
     * they change the picture, so they are the server's taste rather than a default.
     *
     * <p>The two light thresholds are clamped into order as well as into range: with
     * {@code dark-below} above {@code dim-below} the second one could never be reached
     * and half the setting would quietly do nothing.</p>
     */
    public ShadingSpec shading() {
        var dimBelow = clamp(cfg().getInt("photo.shading.light-dim-below", 8), 0, 15);
        var darkBelow = clamp(cfg().getInt("photo.shading.light-dark-below", 4), 0, 15);
        return new ShadingSpec(
                cfg().getBoolean("photo.shading.sun-shadow", false),
                (float) cfg().getDouble("photo.shading.sun-yaw", 135.0),
                (float) clamp(cfg().getDouble("photo.shading.sun-pitch", 60.0), 1.0, 89.0),
                clamp(cfg().getInt("photo.shading.shadow-distance", 24), 1, 256),
                cfg().getBoolean("photo.shading.ambient-occlusion", false),
                cfg().getBoolean("photo.shading.block-light", false),
                dimBelow,
                Math.min(darkBelow, dimBelow),
                ShadingSpec.DAYLIGHT);
    }

    /**
     * Whether blocks that fill only part of their cell are drawn that way — a tuft of
     * grass tinting the ground rather than replacing it.
     *
     * <p>On by default, unlike the shading. This is not an effect the server chooses to
     * add: a grass tuft painting a whole block of saturated green was the render being
     * wrong about the world, and the fix costs about what leaving those blocks out
     * entirely would (the ray reaches the ground either way).</p>
     *
     * <p>Read when the colour table is loaded rather than at capture, so it follows
     * {@code block-colors.yml} — both are the table, and neither is frozen into a
     * photo.</p>
     */
    public boolean partialCoverage() {
        return cfg().getBoolean("photo.coverage.enabled", true);
    }

    /**
     * Whether grass, leaves and water take the colour of the biome they stand in.
     *
     * <p>A vanilla map has no such thing — one fixed colour per block, so a swamp and a
     * desert are the same green — which makes this a deliberate departure rather than a
     * correction. It is on all the same: a photo is of the landscape, and in the
     * landscape a swamp is not the colour of a meadow.</p>
     *
     * <p>Read at colour-table load like the coverage, not frozen into a photo: the tints
     * are part of the table rather than of the capture.</p>
     */
    public boolean biomeTint() {
        return cfg().getBoolean("photo.biome-tint.enabled", true);
    }

    /**
     * How much of the biome's colour is actually applied, from nothing to all of it.
     */
    public double biomeTintStrength() {
        return clamp(cfg().getDouble("photo.biome-tint.strength", 1.0), 0.0, 1.0);
    }

    /**
     * Whether blocks are painted with the game's textures rather than a map color each.
     */
    public boolean texturesEnabled() {
        return cfg().getBoolean("photo.textures.enabled", false);
    }

    /**
     * {@code download}, or the path of a client jar, relative to the plugin's folder.
     */
    public String textureSource() {
        var source = cfg().getString("photo.textures.source", "download");
        return source == null || source.isBlank() ? "download" : source;
    }

    /**
     * Resource packs laid over the source, in order, relative to the plugin's folder.
     */
    public java.util.List<String> texturePacks() {
        return cfg().getStringList("photo.textures.packs");
    }

    public double textureDither() {
        return clamp(cfg().getDouble("photo.textures.dither", 12.0), 0.0, 128.0);
    }

    /**
     * How water is coloured. {@code DEPTH} by default, which is what vanilla maps do:
     * a flat single blue for both a pond and an ocean was the one thing here that even
     * vanilla does not defend.
     *
     * <p>The two depth thresholds are clamped into order like the shading's light ones,
     * for the same reason: with {@code dark} below {@code dim} the second could never be
     * reached.</p>
     */
    public WaterSpec water() {
        var mode = WaterSpec.modeFrom(cfg().getString("photo.water.mode"), WaterSpec.Mode.DEPTH);
        var water = WaterSpec.FLAT;
        if (mode.measures()) {
            var dim = clamp(cfg().getInt("photo.water.dim-deeper-than", 2), 1, 256);
            var dark = clamp(cfg().getInt("photo.water.dark-deeper-than", 5), 1, 256);
            water = new WaterSpec(mode,
                    dim,
                    Math.max(dark, dim),
                    clamp(cfg().getDouble("photo.water.surface-min", 0.35), 0.0, 1.0),
                    clamp(cfg().getInt("photo.water.opaque-depth", 8), 1, 256),
                    0.0, 0.0);
        }
        if (!cfg().getBoolean("photo.water.glint.enabled", false))
            return water;

        return water.withGlint(
                clamp(cfg().getDouble("photo.water.glint.strength", 0.6), 0.0, 1.0),
                clamp(cfg().getDouble("photo.water.glint.spread", 20.0), 1.0, 45.0));
    }

    /**
     * Depth of field for a camera, with the server's shape of it and the player's two
     * choices — whether it is on, and what distance stays sharp.
     *
     * <p>The projection has no lens, so none of this is derived from optics: the numbers
     * below are what the effect is allowed to look like and cost, and the server owns
     * them. The player owns only where the sharp band sits. A distance of zero means the
     * camera has one to choose yet; the capture screen fills it from the geometry.</p>
     */
    public FocusSpec focus(boolean enabled, double distance) {
        if (!enabled)
            return FocusSpec.NONE;

        return new FocusSpec(true,
                Math.max(0.0, distance),
                clamp(cfg().getDouble("photo.focus.range", 0.5), 0.02, 8.0),
                clamp(cfg().getDouble("photo.focus.max-radius", 0.015), 0.0, 0.05),
                clamp(cfg().getInt("photo.focus.samples", 24), 4, 128),
                clamp(cfg().getDouble("photo.focus.dither", 24.0), 0.0, 128.0));
    }

    /**
     * Distance fog for a camera: the player's switch and range, the server's strength,
     * color and dither. {@code end} is kept past {@code start}, or the fade would have no
     * length to happen over.
     */
    public FogSpec fog(boolean enabled, double start, double end) {
        if (!enabled)
            return FogSpec.NONE;

        var color = cfg().getString("photo.fog.color", "sky");
        return new FogSpec(true,
                Math.max(0.0, start),
                Math.max(end, start + 1.0),
                clamp(cfg().getDouble("photo.fog.strength", 1.0), 0.0, 1.0),
                "sky".equalsIgnoreCase(color.trim()) ? FogSpec.SKY : parseRgb(color, FogSpec.SKY),
                clamp(cfg().getDouble("photo.fog.dither", 24.0), 0.0, 128.0));
    }

    /**
     * Whether a frame is painted into the photo's cached image rather than recorded as
     * an id and drawn on the way to the maps.
     *
     * <p>Off by default: drawing costs one pass over pixels that are being read anyway,
     * and it keeps the frame something the player can change or take off. On, the photo
     * needs nothing but its own file and the frame is part of the picture for good.</p>
     *
     * <p>Read when a frame is put on, then frozen into the photo, so changing this later
     * cannot strip the frames off photos that already have one baked in.</p>
     */
    public boolean framesEmbed() {
        return cfg().getBoolean("photo.frames.embed", false);
    }

    public String defaultAspectRatio() {
        return cfg().getString("photo.default-aspect-ratio", "RATIO_1_1");
    }

    /**
     * Vertical area the frame covers (blocks), i.e. zoom.
     *
     * <p>Under orthographic projection this alone sets object size; distance to the
     * subject does not. The camera's own scale divides it.</p>
     */
    public double frameHeight() {
        return clamp(cfg().getDouble("photo.frame-height", 48.0), 4.0, 512.0);
    }

    /**
     * Vertical shift of the frame relative to the camera, as a ratio of frame height.
     *
     * <p>{@code 0.0} (default) centers the camera in the frame. Positive values move
     * the frame up; {@code 0.5} lifts it entirely above the camera, which produces a
     * fully empty photo on a horizontal camera because no orthographic ray ever
     * reaches the terrain.</p>
     *
     * <p>Dirt slabs from the part of the frame below the camera are solved by ray
     * backoff instead, see {@link dev.zypec.izomap.render.RenderGeometry}.</p>
     */
    public double frameShift() {
        return clamp(cfg().getDouble("photo.frame-shift", 0.0), -1.0, 1.0);
    }

    /** Antialiasing: NxN rays per pixel. 1 disables it; cost grows by N². */
    public int supersampling() {
        return clamp(cfg().getInt("photo.supersampling", 2), 1, 4);
    }

    // --- placement ---

    public int placementDistance() {
        return cfg().getInt("placement.distance", 3);
    }

    /**
     * How long a ghost preview waits for the player to commit before giving up. A
     * session that outlives the player's attention would keep a wall of entities alive
     * for nothing.
     */
    public int placementTimeoutSeconds() {
        return clamp(cfg().getInt("placement.timeout-seconds", 60), 5, 600);
    }

    public boolean invisibleFrames() {
        return cfg().getBoolean("placement.invisible-frames", true);
    }

    public boolean buildBackingWall() {
        return cfg().getBoolean("placement.build-backing-wall", true);
    }

    public String backingMaterial() {
        return cfg().getString("placement.backing-material", "STONE");
    }

    // --- helpers ---

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
