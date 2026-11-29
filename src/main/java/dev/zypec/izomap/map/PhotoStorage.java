package dev.zypec.izomap.map;

import dev.zypec.izomap.Izomap;
import dev.zypec.izomap.render.CaptureSpec;
import dev.zypec.izomap.render.ColorFilter;
import dev.zypec.izomap.render.FocusSpec;
import dev.zypec.izomap.render.FogSpec;
import dev.zypec.izomap.render.PhotoStyle;
import dev.zypec.izomap.render.ShaderSpec;
import dev.zypec.izomap.render.ShadingSpec;
import dev.zypec.izomap.render.SkyBodiesSpec;
import dev.zypec.izomap.render.SkyOption;
import dev.zypec.izomap.render.SkySpec;
import dev.zypec.izomap.render.WaterSpec;
import dev.zypec.izomap.storage.YamlStorage;
import dev.zypec.izomap.util.Ids;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Asynchronous persistence of photos to {@code photos.yml}.
 *
 * <h2>Why one file and not two</h2>
 *
 * <p>A photo and the wall it hangs on are one record. Splitting them across two files
 * would mean every read and write had to join them and every failure could leave one
 * half behind, so the placement is an optional block <i>inside</i> the photo instead. A
 * photo with no {@code placement} section has been shot but not put up.</p>
 */
public final class PhotoStorage extends YamlStorage {

    public PhotoStorage(Izomap plugin) {
        super(plugin, "photos.yml");
    }

    public void saveAll(Collection<Photo> photos) {
        requestSave(() -> serialize(photos));
    }

    public void saveAllSync(Collection<Photo> photos) {
        saveNow(serialize(photos));
    }

    private FileConfiguration serialize(Collection<Photo> photos) {
        var cfg = new YamlConfiguration();
        for (var p : photos) {
            var base = "photos." + p.id();
            cfg.set(base + ".owner", p.owner().toString());
            cfg.set(base + ".name", p.name());
            cfg.set(base + ".camera", p.cameraName());
            cfg.set(base + ".grid", p.grid().label());
            if (p.grid().letterboxed())
                cfg.set(base + ".picture", p.grid().pictureLabel());
            if (p.frameId() != null) {
                cfg.set(base + ".frame.id", p.frameId());
                cfg.set(base + ".frame.embedded", p.frameEmbedded());
            }
            writeSpec(cfg, base + ".capture", p.spec());
            writePlacement(cfg, base + ".placement", p.placement());
        }
        return cfg;
    }

    private static void writePlacement(FileConfiguration cfg, String base, Placement placement) {
        if (placement == null)
            return;

        cfg.set(base + ".world", placement.worldId().toString());
        cfg.set(base + ".map-ids", new ArrayList<>(placement.mapIds()));
        cfg.set(base + ".frame-ids", placement.frameIds().stream().map(UUID::toString).toList());
        cfg.set(base + ".base-x", placement.baseX());
        cfg.set(base + ".base-y", placement.baseY());
        cfg.set(base + ".base-z", placement.baseZ());
    }

    private static Placement readPlacement(ConfigurationSection s) {
        if (s == null) return null;

        var world = Ids.parse(s.getString("world"));
        if (world == null) return null;

        List<UUID> frameIds = new ArrayList<>();
        for (var raw : s.getStringList("frame-ids")) {
            var frameId = Ids.parse(raw);
            if (frameId != null) {
                frameIds.add(frameId);
            }
        }
        return new Placement(world, s.getIntegerList("map-ids"), frameIds,
                s.getInt("base-x"), s.getInt("base-y"), s.getInt("base-z"));
    }

    private static void writeSpec(FileConfiguration cfg, String base, CaptureSpec spec) {
        if (spec == null || spec.worldId() == null)
            return;

        cfg.set(base + ".world", spec.worldId().toString());
        cfg.set(base + ".x", spec.x());
        cfg.set(base + ".y", spec.y());
        cfg.set(base + ".z", spec.z());
        cfg.set(base + ".yaw", spec.yaw());
        cfg.set(base + ".pitch", spec.pitch());
        cfg.set(base + ".zoom", spec.zoom());
        cfg.set(base + ".color-filter", spec.colorFilter().id());
        cfg.set(base + ".style", spec.style().name());
        cfg.set(base + ".sky.argb", spec.sky().argb());
        cfg.set(base + ".sky.ticks", spec.sky().ticks());
        cfg.set(base + ".sky.moon-phase", spec.sky().moonPhase());
        var bodies = spec.sky().bodies();
        cfg.set(base + ".sky.bodies.sun", bodies.sun());
        cfg.set(base + ".sky.bodies.moon", bodies.moon());
        cfg.set(base + ".sky.bodies.stars", bodies.stars());
        cfg.set(base + ".sky.bodies.sun-size", bodies.sunSize());
        cfg.set(base + ".sky.bodies.moon-size", bodies.moonSize());
        cfg.set(base + ".sky.bodies.star-density", bodies.starDensity());
        cfg.set(base + ".sky.bodies.sun-color", bodies.sunRgb());
        cfg.set(base + ".sky.bodies.moon-color", bodies.moonRgb());
        cfg.set(base + ".sky.bodies.star-color", bodies.starRgb());
        cfg.set(base + ".sky.bodies.glow", bodies.glow());
        cfg.set(base + ".shading.sun-shadow", spec.shading().sunShadow());
        cfg.set(base + ".shading.sun-yaw", spec.shading().sunYaw());
        cfg.set(base + ".shading.sun-pitch", spec.shading().sunPitch());
        cfg.set(base + ".shading.shadow-distance", spec.shading().shadowDistance());
        cfg.set(base + ".shading.ambient-occlusion", spec.shading().ambientOcclusion());
        cfg.set(base + ".shading.block-light", spec.shading().blockLight());
        cfg.set(base + ".shading.light-dim-below", spec.shading().dimBelow());
        cfg.set(base + ".shading.light-dark-below", spec.shading().darkBelow());
        cfg.set(base + ".shading.sky-light", spec.shading().skyLight());
        cfg.set(base + ".water.mode", spec.water().mode().name());
        cfg.set(base + ".water.dim-deeper-than", spec.water().dimDepth());
        cfg.set(base + ".water.dark-deeper-than", spec.water().darkDepth());
        cfg.set(base + ".water.surface-min", spec.water().surfaceMin());
        cfg.set(base + ".water.opaque-depth", spec.water().opaqueDepth());
        cfg.set(base + ".water.glint", spec.water().glint());
        cfg.set(base + ".water.glint-spread", spec.water().glintSpread());
        cfg.set(base + ".focus.enabled", spec.focus().enabled());
        cfg.set(base + ".focus.distance", spec.focus().distance());
        cfg.set(base + ".focus.range", spec.focus().rangeRatio());
        cfg.set(base + ".focus.max-radius", spec.focus().maxRadius());
        cfg.set(base + ".focus.samples", spec.focus().samples());
        cfg.set(base + ".focus.dither", spec.focus().dither());
        cfg.set(base + ".fog.enabled", spec.fog().enabled());
        cfg.set(base + ".fog.start", spec.fog().start());
        cfg.set(base + ".fog.end", spec.fog().end());
        cfg.set(base + ".fog.strength", spec.fog().strength());
        cfg.set(base + ".fog.color", spec.fog().rgb());
        cfg.set(base + ".fog.dither", spec.fog().dither());
        cfg.set(base + ".shader.grading", spec.shader().grading());
        cfg.set(base + ".shader.bloom", spec.shader().bloom());
        cfg.set(base + ".shader.haze", spec.shader().haze());
        cfg.set(base + ".shader.vignette", spec.shader().vignette());
        cfg.set(base + ".shader.dither", spec.shader().dither());
        cfg.set(base + ".frame-height", spec.frameHeight());
        cfg.set(base + ".frame-shift", spec.frameShift());
        cfg.set(base + ".supersampling", spec.supersampling());
        cfg.set(base + ".max-capture-area", spec.maxCaptureArea());
        cfg.set(base + ".render-depth", spec.renderDepth());
        cfg.set(base + ".textures", spec.textures());
    }

    /**
     * Reads the shading; photos written before it existed had none.
     */
    private static ShadingSpec readShading(ConfigurationSection s) {
        if (s == null) return ShadingSpec.NONE;

        return new ShadingSpec(
                s.getBoolean("sun-shadow", false),
                (float) s.getDouble("sun-yaw", 135.0),
                (float) s.getDouble("sun-pitch", 60.0),
                s.getInt("shadow-distance", 24),
                s.getBoolean("ambient-occlusion", false),
                s.getBoolean("block-light", false),
                s.getInt("light-dim-below", 8),
                s.getInt("light-dark-below", 4),
                s.getInt("sky-light", ShadingSpec.DAYLIGHT));
    }

    /**
     * Reads the shader style's pass; every other photo has none.
     */
    private static ShaderSpec readShader(ConfigurationSection s) {
        if (s == null) return ShaderSpec.NONE;

        return new ShaderSpec(s.getDouble("grading", 0.0), s.getDouble("bloom", 0.0),
                s.getDouble("haze", 0.0), s.getDouble("vignette", 0.0), s.getDouble("dither", 0.0));
    }

    /**
     * Reads the water colouring. A photo written before it existed had flat water, and
     * keeps it: re-rendering it into a deeper-looking ocean would change a picture that
     * is already hanging on a wall.
     */
    private static WaterSpec readWater(ConfigurationSection s) {
        if (s == null) return WaterSpec.FLAT;

        var mode = WaterSpec.modeFrom(s.getString("mode"), WaterSpec.Mode.FLAT);
        var water = !mode.measures() ? WaterSpec.FLAT : new WaterSpec(mode,
                s.getInt("dim-deeper-than", 2),
                s.getInt("dark-deeper-than", 5),
                s.getDouble("surface-min", 0.35),
                s.getInt("opaque-depth", 8),
                0.0, 0.0);
        return water.withGlint(s.getDouble("glint", 0.0), s.getDouble("glint-spread", 0.0));
    }

    /**
     * Reads the sky. Photos written before it was a section of its own carry a bare
     * {@code sky-argb}; they had no bodies, so noon and a full moon stand in for the
     * clock nothing ever reads.
     */
    private static SkySpec readSky(ConfigurationSection s, int legacyArgb) {
        if (s == null)
            return legacyArgb == 0 ? SkySpec.NONE
                    : new SkySpec(legacyArgb, SkyOption.DAY.ticks(), 0, SkyBodiesSpec.NONE);

        var argb = s.getInt("argb", 0);
        if (argb == 0) return SkySpec.NONE;

        var bodies = s.getConfigurationSection("bodies");
        return new SkySpec(argb, s.getInt("ticks", SkyOption.DAY.ticks()), s.getInt("moon-phase", 0),
                bodies == null ? SkyBodiesSpec.NONE : new SkyBodiesSpec(
                        bodies.getBoolean("sun", false),
                        bodies.getBoolean("moon", false),
                        bodies.getBoolean("stars", false),
                        bodies.getDouble("sun-size", 0.07),
                        bodies.getDouble("moon-size", 0.06),
                        bodies.getDouble("star-density", 0.004),
                        bodies.getInt("sun-color", 0xFFF6D0),
                        bodies.getInt("moon-color", 0xE6E9F0),
                        bodies.getInt("star-color", 0xFFFFFF),
                        bodies.getDouble("glow", 0.0)));
    }

    /**
     * Reads the focus; a photo taken with none has the whole frame sharp.
     */
    private static FocusSpec readFocus(ConfigurationSection s) {
        if (s == null || !s.getBoolean("enabled", false))
            return FocusSpec.NONE;

        return new FocusSpec(true,
                s.getDouble("distance", 0.0),
                s.getDouble("range", 0.5),
                s.getDouble("max-radius", 0.015),
                s.getInt("samples", 24),
                s.getDouble("dither", 24.0));
    }

    /**
     * Reads the fog; a photo taken with none stays clear.
     */
    private static FogSpec readFog(ConfigurationSection s) {
        if (s == null || !s.getBoolean("enabled", false))
            return FogSpec.NONE;

        return new FogSpec(true,
                s.getDouble("start", 128.0),
                s.getDouble("end", 2048.0),
                s.getDouble("strength", 1.0),
                s.getInt("color", FogSpec.SKY),
                s.getDouble("dither", 24.0));
    }

    /**
     * Reads a capture spec; {@code null} for records written before it existed.
     */
    private CaptureSpec readSpec(ConfigurationSection s) {
        if (s == null) return null;

        var world = Ids.parse(s.getString("world"));
        if (world == null) return null;

        return new CaptureSpec(world,
                s.getDouble("x"), s.getDouble("y"), s.getDouble("z"),
                (float) s.getDouble("yaw"), (float) s.getDouble("pitch"),
                (float) s.getDouble("zoom", 1.0),
                plugin.filters().byId(s.getString("color-filter"), ColorFilter.ORIGINAL),
                PhotoStyle.fromString(s.getString("style"), PhotoStyle.SHARP),
                readSky(s.getConfigurationSection("sky"), s.getInt("sky-argb", 0)),
                readShading(s.getConfigurationSection("shading")),
                readWater(s.getConfigurationSection("water")),
                readFocus(s.getConfigurationSection("focus")),
                readFog(s.getConfigurationSection("fog")),
                readShader(s.getConfigurationSection("shader")),
                s.getDouble("frame-height", 48.0), s.getDouble("frame-shift", 0.0),
                s.getInt("supersampling", 1), s.getInt("max-capture-area", 512),
                s.getInt("render-depth", 64),
                s.getBoolean("textures", false));
    }

    /**
     * Every photo in the file.
     */
    public List<Photo> readAll() {
        Map<UUID, Photo> byId = new LinkedHashMap<>();
        collect(data(), byId);
        return new ArrayList<>(byId.values());
    }

    private void collect(FileConfiguration cfg, Map<UUID, Photo> into) {
        if (cfg == null) return;

        var root = cfg.getConfigurationSection("photos");
        if (root == null) return;

        for (var key : root.getKeys(false)) {
            var s = root.getConfigurationSection(key);
            if (s == null) continue;

            var id = Ids.parse(key);
            if (id == null || into.containsKey(id)) continue;

            var photo = readOne(id, s);
            if (photo != null) {
                into.put(id, photo);
            }
        }
    }

    private Photo readOne(UUID id, ConfigurationSection s) {
        var owner = Ids.parse(s.getString("owner"));
        var grid = GridOption.parse(s.getString("grid"), s.getString("picture"));
        if (owner == null || grid == null)
            return null;

        var frame = s.getConfigurationSection("frame");
        return new Photo(id, owner, s.getString("name", "photo"), s.getString("camera", ""),
                readSpec(s.getConfigurationSection("capture")), grid,
                readPlacement(s.getConfigurationSection("placement")),
                frame == null ? null : frame.getString("id"),
                frame != null && frame.getBoolean("embedded", false));
    }
}
