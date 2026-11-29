package dev.zypec.izomap.camera;

import dev.zypec.izomap.Izomap;
import dev.zypec.izomap.config.PermissionLimit;
import dev.zypec.izomap.config.Permissions;
import dev.zypec.izomap.render.AspectRatio;
import dev.zypec.izomap.render.PhotoStyle;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Interaction;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.ItemDisplay.ItemDisplayTransform;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Runtime registry of cameras: entity lifecycle, transforms, and persistence through
 * {@link CameraStorage}.
 *
 * <p>The in-memory model is the source of truth; every change writes the whole
 * collection to disk asynchronously.</p>
 */
public final class CameraManager {

    /**
     * Smallest click box, so a shrunk camera can still be hit.
     */
    private static final double MIN_INTERACTION = 0.25;
    /**
     * Largest click box, so a grown one does not swallow its surroundings.
     */
    private static final double MAX_INTERACTION = 3.0;

    /**
     * Permission prefix that overrides {@code settings.max-cameras-per-player}.
     */
    private static final String CAMERA_LIMIT_PERMISSION = "izomap.max_cameras_by_player";

    private final Izomap plugin;
    private final CameraKeys keys;
    private final CameraStorage storage;

    private final Map<UUID, Camera> byId = new ConcurrentHashMap<>();
    private final Map<UUID, Camera> byInteraction = new ConcurrentHashMap<>();

    /** An armor stand's hitbox at scale 1, which the {@code scale} attribute multiplies. */
    private static final double STAND_WIDTH = 0.5;
    private static final double STAND_HEIGHT = 1.975;
    /** The {@code scale} attribute's own bounds. */
    private static final double MIN_SCALE = 0.0625;
    private static final double MAX_SCALE = 16.0;

    public CameraManager(Izomap plugin, CameraKeys keys) {
        this.plugin = plugin;
        this.keys = keys;
        this.storage = new CameraStorage(plugin);
    }

    // --- lifecycle ---

    /**
     * Loads {@code cameras.yml} asynchronously, then ingests it on the main thread.
     * The returned future completes once ingestion is done.
     */
    public CompletableFuture<Void> load() {
        return storage.load().thenCompose(v -> {
            CompletableFuture<Void> done = new CompletableFuture<>();
            plugin.runOnMain(() -> {
                ingest(storage.readAll());
                done.complete(null);
            });
            return done;
        });
    }

    private void ingest(List<Camera> cameras) {
        var changed = false;
        for (var c : cameras) {
            byId.put(c.id(), c);
            if (c.interactionEntityId() != null) {
                byInteraction.put(c.interactionEntityId(), c);
            }
            changed |= applyTransform(c);
        }
        if (changed)
            persistAsync();

        plugin.messages().info("log.cameras-loaded",
                Placeholder.unparsed("count", String.valueOf(cameras.size())));
    }

    public void saveSync() {
        storage.saveAllSync(byId.values());
    }

    private void persistAsync() {
        storage.saveAll(new ArrayList<>(byId.values()));
    }

    /**
     * Writes the collection out after a change made outside this class.
     */
    public void persist() {
        persistAsync();
    }

    // --- queries ---

    public Camera byInteractionEntity(UUID interactionId) {
        return byInteraction.get(interactionId);
    }

    /**
     * Camera by id, or {@code null}.
     */
    public Camera byId(UUID cameraId) {
        return cameraId != null ? byId.get(cameraId) : null;
    }

    public Optional<Camera> byOwnerAndName(UUID owner, String name) {
        return byId.values().stream()
                .filter(c -> c.owner().equals(owner) && c.name().equalsIgnoreCase(name))
                .findFirst();
    }

    /**
     * Every camera with this name, whoever owns it.
     */
    public List<Camera> named(String name) {
        List<Camera> out = new ArrayList<>();
        for (var camera : byId.values()) {
            if (camera.name().equalsIgnoreCase(name))
                out.add(camera);
        }
        return out;
    }

    public List<Camera> ownedBy(UUID owner) {
        List<Camera> out = new ArrayList<>();
        for (Camera c : byId.values()) {
            if (c.owner().equals(owner)) {
                out.add(c);
            }
        }
        return out;
    }

    public int ownedCount(UUID owner) {
        return (int) byId.values().stream().filter(c -> c.owner().equals(owner)).count();
    }

    public Collection<Camera> all() {
        return byId.values();
    }

    // --- creation and removal ---

    /**
     * How many cameras this player may own: their permission when they hold one, the
     * configured limit otherwise, or {@link PermissionLimit#UNLIMITED}.
     */
    public int cameraLimitFor(Player player) {
        return PermissionLimit.resolve(player, CAMERA_LIMIT_PERMISSION,
                plugin.config().maxCamerasPerPlayer());
    }

    /**
     * Creates a camera with its display and interaction entities at the given
     * location, or returns {@code null} when the owner is at their limit.
     */
    public Camera create(Player owner, String name, Location anchor) {
        return create(owner, name, anchor, false);
    }

    /**
     * @param fromItem whether a camera item was consumed to place it, and therefore
     *                 whether one comes back on pickup
     */
    public Camera create(Player owner, String name, Location anchor, boolean fromItem) {
        if (!PermissionLimit.allows(cameraLimitFor(owner), ownedCount(owner.getUniqueId()))) {
            return null;
        }
        return spawn(owner.getUniqueId(), owner, owner.getLocation().getYaw(), name, anchor, fromItem);
    }

    /**
     * A camera put up for a player by the console, through the web editor: no limit is
     * asked, it faces the anchor's yaw, and the owner's permissions shape its first
     * settings only while they are online.
     */
    public Camera createFor(UUID owner, String name, Location anchor) {
        return spawn(owner, plugin.getServer().getPlayer(owner), anchor.getYaw(), name, anchor, false);
    }

    private Camera spawn(UUID ownerId, Player owner, float yaw, String name, Location anchor, boolean fromItem) {
        var world = anchor.getWorld();
        var display = spawnDisplay(world, anchor);
        var interaction = spawnClickBox(world, anchor);

        var camera = new Camera(UUID.randomUUID(), ownerId, name, anchor);
        camera.placedFromItem(fromItem);
        camera.displayEntityId(display.getUniqueId());
        camera.interactionEntityId(interaction.getUniqueId());
        // Face the player's yaw at the configured downward pitch. Copying the player's
        // pitch would let a camera placed while looking up shoot from below.
        camera.camYaw(yaw);
        camera.camPitch((float) plugin.config().defaultPitch());
        camera.aspectRatio(AspectRatio.fromString(plugin.config().defaultAspectRatio(), AspectRatio.RATIO_1_1));
        camera.fogEnabled(plugin.config().defaultFog() && (owner == null || Permissions.fog(owner)));
        camera.fogRange((float) plugin.config().defaultFogStart(), (float) plugin.config().defaultFogEnd());
        var sun = plugin.config().shading();
        camera.sunYaw(sun.sunYaw());
        camera.sunPitch(sun.sunPitch());
        // A camera starts on the sharp style, which not everyone may shoot with. Handing
        // a player a camera their own capture would be refused for is a bad first
        // minute, so a creator without the permission gets the free style instead.
        if (owner != null && !Permissions.style(owner, camera.style()))
            camera.style(PhotoStyle.FAST);

        keys.tagCamera(display.getPersistentDataContainer(), camera.id());
        keys.tagCamera(interaction.getPersistentDataContainer(), camera.id());

        byId.put(camera.id(), camera);
        byInteraction.put(interaction.getUniqueId(), camera);

        applyTransform(camera);
        persistAsync();
        return camera;
    }

    /**
     * What a pickup did, so the caller can say so.
     *
     * @param photos       photos thrown away with the camera
     * @param itemReturned whether a camera item was handed back at all
     * @param dropped      whether it had to go on the ground for want of room
     */
    public record Pickup(int photos, boolean itemReturned, boolean dropped) {
    }

    /**
     * Takes the camera out of the world and gives its item back.
     *
     * <p>The item only comes back when the camera was put down with one; a camera made
     * by command never had an item to return, and inventing one would turn a command
     * into an item source.</p>
     *
     * <p>Its photos go with it. A photo names the camera it came from and a retake
     * shoots through it, so a photo left behind is a picture nothing can take
     * again. Main thread only.</p>
     */
    public Pickup pickup(Player player, Camera camera) {
        var photos = plugin.photos().removeAllTakenWith(camera.owner(), camera.name());
        var dropped = false;
        if (camera.placedFromItem()) {
            dropped = giveOrDrop(player, createCameraItem());
        }
        remove(camera);
        return new Pickup(photos, camera.placedFromItem(), dropped);
    }

    /**
     * Puts the item in the player's inventory, or on the ground at their feet when
     * there is no room. Returns whether it was dropped.
     *
     * <p>{@code addItem} keeps what does not fit rather than failing, and a caller that
     * ignores the leftovers silently destroys the item.</p>
     */
    public boolean giveOrDrop(Player player, ItemStack item) {
        var leftover = player.getInventory().addItem(item);
        if (leftover.isEmpty())
            return false;

        for (var rest : leftover.values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), rest);
        }
        return true;
    }

    public void remove(Camera camera) {
        forget(camera);
        persistAsync();
    }

    /**
     * Moves the camera and both of its entities to a new location.
     */
    public void move(Camera camera, Location newAnchor) {
        // Carried somewhere else, the plane it was aimed on belongs to the old place.
        camera.aimY(Double.NaN);
        reposition(camera, newAnchor);
        persistAsync();
    }

    /**
     * Moves the camera without writing to disk, for callers that persist once at the
     * end of a larger change; a save serializes the whole collection, so doing it twice
     * per click is pure waste.
     */
    public void reposition(Camera camera, Location newAnchor) {
        var display = plugin.getServer().getEntity(camera.displayEntityId());
        if (display != null) {
            display.teleport(newAnchor);
        }
        var interaction = plugin.getServer().getEntity(camera.interactionEntityId());
        if (interaction != null) {
            interaction.teleport(clickBoxLocation(newAnchor));
        }
        camera.anchor(newAnchor);
        applyTransform(camera);
    }

    /**
     * Removes every camera owned by a player and returns how many were removed.
     */
    public int removeAllOwned(UUID owner) {
        var owned = ownedBy(owner);
        for (var camera : owned)
            forget(camera);

        if (!owned.isEmpty())
            persistAsync();

        return owned.size();
    }

    /**
     * Removes the camera's entities and drops its record.
     *
     * <p>Entities only resolve while their chunk is loaded, so the anchor's chunk is
     * loaded first. Otherwise, the record would go but the entities would stay behind
     * as orphans: models belonging to no camera and removable by nothing.</p>
     *
     * <p>Anyone previewing it is released first; their map has nothing left to render
     * and would sit in the offhand frozen on the last image.</p>
     */
    private void forget(Camera camera) {
        if (plugin.preview() != null) {
            plugin.preview().close(camera.id(), "preview.ended-camera-removed", camera.name());
        }
        loadAnchorChunk(camera);
        removeEntity(camera.displayEntityId());
        removeEntity(camera.interactionEntityId());
        removeEntity(camera.hologramEntityId());
        byId.remove(camera.id());
        if (camera.interactionEntityId() != null) {
            byInteraction.remove(camera.interactionEntityId());
        }
    }

    /**
     * Removes Izomap entities left in the world that no camera record points at, and
     * returns how many were removed: those of a deleted camera, and the strays of a
     * living one (a second hologram whose id the record no longer holds).
     *
     * <p>{@link World#getEntities()} only sees loaded chunks, so this cleans up the
     * area around the player. The entities a record points at are untouched.</p>
     */
    public int removeOrphanEntities(World world) {
        int removed = 0;
        for (var entity : world.getEntities()) {
            if (!(entity instanceof Display) && !(entity instanceof ArmorStand) && !(entity instanceof Interaction))
                continue;

            var cameraId = keys.readCameraId(entity.getPersistentDataContainer());
            if (cameraId == null)
                continue;

            var camera = byId.get(cameraId);
            if (camera != null && owns(camera, entity.getUniqueId()))
                continue;

            entity.remove();
            removed++;
        }
        return removed;
    }

    /**
     * Whether the record points at this entity.
     */
    public static boolean owns(Camera camera, UUID id) {
        return id.equals(camera.displayEntityId()) || id.equals(camera.interactionEntityId())
               || id.equals(camera.hologramEntityId());
    }

    /**
     * Loads the anchor's chunk, without which entities cannot be resolved.
     */
    private void loadAnchorChunk(Camera camera) {
        var anchor = camera.anchor();
        var world = anchor.getWorld();
        if (world != null) {
            world.getChunkAt(anchor);
        }
    }

    // --- transform ---

    /**
     * Applies the camera's yaw/pitch to its display entity, resizes its click box and
     * brings its hologram up to date.
     *
     * <p>Skipped when the entities are not loaded; {@link CameraListener} reapplies
     * this once the chunk loads, otherwise they would stay frozen as they were
     * created.</p>
     *
     * <p>Model size comes from {@code camera.model-scale}; zoom does not affect it.</p>
     *
     * @return whether the record changed and needs saving, see {@link #syncHologram}
     */
    public boolean applyTransform(Camera camera) {
        if (camera.displayEntityId() != null
            && plugin.getServer().getEntity(camera.displayEntityId()) instanceof Display display) {
            applyTransform(camera, display);
        }
        var clickBox = camera.interactionEntityId() != null
                ? plugin.getServer().getEntity(camera.interactionEntityId()) : null;
        if (clickBox instanceof ArmorStand box) {
            applyClickBoxSize(box);
            box.teleport(clickBoxLocation(camera.anchor()));
        } else if (clickBox instanceof Interaction) {
            replaceClickBox(camera, clickBox);
        }
        return syncHologram(camera);
    }

    /**
     * Applies the transform to a display entity already at hand.
     */
    public void applyTransform(Camera camera, Display display) {
        // The configured offsets (X=pitch, Y=yaw, Z=roll) correct visual alignment for
        // custom models; the Y -> X -> Z order makes Z a roll around the view axis.
        double yaw = camera.camYaw() + plugin.config().modelRotationY();
        double pitch = camera.camPitch() + plugin.config().modelRotationX();
        double roll = plugin.config().modelRotationZ();
        var rotation = new Quaternionf().rotationYXZ(
                (float) Math.toRadians(-yaw),
                (float) Math.toRadians(pitch),
                (float) Math.toRadians(roll));
        var transformation = new Transformation(
                new Vector3f(),
                rotation,
                new Vector3f((float) plugin.config().modelScale()),
                new Quaternionf());

        display.setInterpolationDuration(3);
        display.setInterpolationDelay(0);
        display.setTransformation(transformation);

        if (display instanceof ItemDisplay item) {
            item.setItemDisplayTransform(resolveDisplayTransform());
        }
    }

    /**
     * Sizes the click box with the model.
     *
     * <p>A fixed box stops matching the model as soon as {@code model-scale} moves:
     * clicks land next to a scaled-up camera with no response, and a scaled-down one
     * keeps an invisible area clickable. The bounds keep a tiny camera reachable and
     * a huge one from swallowing everything around it.</p>
     *
     * <p>The box is an armor stand scaled with the {@code scale} attribute, so its width
     * is the configured size and its height four times that, the stand's own shape;
     * {@link #clickBoxLocation} centres that column on the model.</p>
     */
    public void applyClickBoxSize(ArmorStand box) {
        var scale = box.getAttribute(Attribute.SCALE);
        if (scale != null)
            scale.setBaseValue(Math.clamp(clickBoxWidth() / STAND_WIDTH, MIN_SCALE, MAX_SCALE));
    }

    private double clickBoxWidth() {
        return Math.clamp(plugin.config().interactionSize() * plugin.config().modelScale(),
                MIN_INTERACTION, MAX_INTERACTION);
    }

    /**
     * Where the stand stands so its tall box is centred on the cube the model sits in:
     * the box grows up from the stand's feet, and an {@code Interaction} of the same
     * width used to cover the cube from the anchor up.
     */
    private Location clickBoxLocation(Location anchor) {
        var width = clickBoxWidth();
        var height = width * STAND_HEIGHT / STAND_WIDTH;
        return anchor.clone().subtract(0.0, (height - width) / 2.0, 0.0);
    }

    /**
     * Swaps a camera's old {@code Interaction} click box for an armor stand: only an
     * entity with a pick result reports a middle click, and an {@code Interaction} has
     * none, so the server drops the click before any event. Main thread only.
     */
    public void replaceClickBox(Camera camera, Entity old) {
        old.remove();
        var world = camera.anchor().getWorld();
        if (world == null) return;

        byInteraction.remove(camera.interactionEntityId());
        var box = spawnClickBox(world, camera.anchor());
        keys.tagCamera(box.getPersistentDataContainer(), camera.id());
        camera.interactionEntityId(box.getUniqueId());
        byInteraction.put(box.getUniqueId(), camera);
        persist();
    }

    // --- hologram ---

    /**
     * Brings the camera's hologram in line with the camera: created when it is missing,
     * removed when the feature is switched off, otherwise moved and rewritten.
     *
     * <p>A missing hologram is only recreated once the camera's <b>display</b> entity
     * resolves. {@code getEntity} also returns null for an unloaded chunk, so without
     * that check every start would hang a second hologram on every camera whose chunk
     * happens to be unloaded.</p>
     *
     * <p>For the same reason a hologram that cannot be resolved is left alone when the
     * feature is off: dropping the id while the entity is still out there would leave
     * something in the world that nothing can find again.</p>
     *
     * @return whether the stored entity id changed and the record needs saving
     */
    public boolean syncHologram(Camera camera) {
        var existing = entityById(camera.hologramEntityId());

        if (!plugin.config().hologramEnabled()) {
            if (existing == null) return false;

            existing.remove();
            camera.hologramEntityId(null);
            return true;
        }
        if (existing instanceof TextDisplay hologram) {
            // Every adjustment click lands here, and most of them do not move the camera.
            var target = hologramLocation(camera);
            if (!hologram.getLocation().equals(target)) {
                hologram.teleport(target);
            }
            styleHologram(camera, hologram);
            return false;
        }
        if (!(entityById(camera.displayEntityId()) instanceof Display)) return false;

        var world = camera.anchor().getWorld();
        if (world == null) return false;

        // A hologram of this camera may be standing there already with an id the record
        // lost; spawning beside it is how photos ended up with two or three stacked
        // holograms that cleanup left alone. The first is kept, the rest go.
        TextDisplay adopted = null;
        for (var nearby : world.getNearbyEntitiesByType(TextDisplay.class, hologramLocation(camera), 2.0)) {
            if (!camera.id().equals(keys.readCameraId(nearby.getPersistentDataContainer())))
                continue;

            if (adopted == null) {
                adopted = nearby;
            } else {
                nearby.remove();
            }
        }
        if (adopted != null) {
            styleHologram(camera, adopted);
            camera.hologramEntityId(adopted.getUniqueId());
            return true;
        }

        var hologram = world.spawn(hologramLocation(camera), TextDisplay.class, e -> {
            e.setPersistent(true);
            keys.tagCamera(e.getPersistentDataContainer(), camera.id());
            styleHologram(camera, e);
        });
        camera.hologramEntityId(hologram.getUniqueId());
        return true;
    }

    /**
     * Rewrites every hologram, for facts a camera cannot notice on its own such as how
     * many photos have been taken with it.
     */
    public void refreshHolograms() {
        var changed = false;
        for (var camera : byId.values())
            changed |= syncHologram(camera);

        if (changed)
            persistAsync();
    }

    private void styleHologram(Camera camera, TextDisplay hologram) {
        hologram.text(CameraHologram.text(plugin, camera, photoCount(camera)));
        hologram.setBillboard(resolveBillboard());
        hologram.setViewRange((float) plugin.config().hologramViewRange());

        var background = resolveBackground();
        hologram.setDefaultBackground(background == null);
        if (background != null)
            hologram.setBackgroundColor(background);
    }

    /**
     * Where the hologram floats. The offset scales with the model, so it neither sinks
     * into a scaled-up camera nor drifts off a scaled-down one.
     */
    private Location hologramLocation(Camera camera) {
        return camera.anchor()
                .add(0.0, plugin.config().hologramOffsetY() * plugin.config().modelScale(), 0.0);
    }

    private int photoCount(Camera camera) {
        var photos = plugin.photos();
        return photos != null ? photos.countFor(camera.owner(), camera.name()) : 0;
    }

    private Display.Billboard resolveBillboard() {
        var name = plugin.config().hologramBillboard();
        try {
            return Display.Billboard.valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            plugin.messages().warn("log.invalid-hologram-billboard",
                    Placeholder.unparsed("value", name),
                    Placeholder.unparsed("options", Arrays.toString(Display.Billboard.values())));
            return Display.Billboard.CENTER;
        }
    }

    /**
     * Configured background color, or {@code null} to keep the vanilla one.
     */
    private Color resolveBackground() {
        var raw = plugin.config().hologramBackground().trim();
        if (raw.isEmpty() || raw.equalsIgnoreCase("default"))
            return null;
        if (raw.equalsIgnoreCase("none") || raw.equalsIgnoreCase("transparent"))
            return Color.fromARGB(0, 0, 0, 0);

        var hex = raw.startsWith("#") ? raw.substring(1) : raw;
        try {
            var value = Integer.parseUnsignedInt(hex, 16);
            return Color.fromARGB(hex.length() > 6 ? value : value | 0xFF000000);
        } catch (NumberFormatException ex) {
            plugin.messages().warn("log.invalid-hologram-background",
                    Placeholder.unparsed("value", raw));
            return null;
        }
    }

    /**
     * Falls back to the default pose rather than dropping the model's look entirely.
     */
    private ItemDisplayTransform resolveDisplayTransform() {
        var name = plugin.config().itemDisplayTransform();
        try {
            return ItemDisplayTransform.valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            plugin.messages().warn("log.invalid-item-display-transform",
                    Placeholder.unparsed("value", name),
                    Placeholder.unparsed("options", Arrays.toString(ItemDisplayTransform.values())));
            return ItemDisplayTransform.NONE;
        }
    }

    /**
     * Reapplies the transform of every loaded camera, so a changed model rotation
     * offset takes effect right after {@code /izomap reload}.
     */
    public void refreshTransforms() {
        var changed = false;
        for (var camera : byId.values())
            changed |= applyTransform(camera);

        if (changed)
            persistAsync();
    }

    /**
     * Applies the transform after a change and triggers persistence.
     */
    public void applyAndPersist(Camera camera) {
        applyTransform(camera);
        persistAsync();
    }

    // --- camera item ---

    public ItemStack createCameraItem() {
        var material = resolveMaterial(plugin.config().modelMaterial(), Material.SPYGLASS);
        var item = ItemStack.of(material.isItem() ? material : Material.SPYGLASS);
        item.editMeta(meta -> {
            meta.displayName(plugin.messages().get("camera.item-name")
                    .decoration(TextDecoration.ITALIC, false));
            meta.lore(plugin.messages().list("camera.item-lore").stream()
                    .map(c -> c.decoration(TextDecoration.ITALIC, false))
                    .toList());
            keys.markItem(meta.getPersistentDataContainer());
        });
        return item;
    }

    // --- internals ---

    private Display spawnDisplay(World world, Location anchor) {
        var type = plugin.config().displayType();
        var material = resolveMaterial(plugin.config().modelMaterial(), Material.SPYGLASS);

        if ("BLOCK_DISPLAY".equalsIgnoreCase(type) && material.isBlock()) {
            return world.spawn(anchor, BlockDisplay.class, e -> {
                e.setBlock(material.createBlockData());
                configureDisplay(e);
            });
        }
        return world.spawn(anchor, ItemDisplay.class, e -> {
            e.setItemStack(ItemStack.of(material.isItem() ? material : Material.SPYGLASS));
            configureDisplay(e);
        });
    }

    private void configureDisplay(Display display) {
        display.setBillboard(Display.Billboard.FIXED);
        display.setViewRange(1.0f);
        display.setPersistent(true);
    }

    /**
     * The camera's click box: an armor stand that is nothing but a hitbox. Invisible,
     * still, silent, holding nothing and never ticking; damage to it is cancelled by
     * {@code CameraListener}.
     */
    private ArmorStand spawnClickBox(World world, Location anchor) {
        return world.spawn(clickBoxLocation(anchor), ArmorStand.class, e -> {
            e.setInvisible(true);
            e.setGravity(false);
            e.setSilent(true);
            e.setBasePlate(false);
            e.setCanPickupItems(false);
            e.setCollidable(false);
            e.setCanMove(false);
            e.setCanTick(false);
            e.setDisabledSlots(EquipmentSlot.values());
            e.setPersistent(true);
            applyClickBoxSize(e);
        });
    }

    private void removeEntity(UUID id) {
        var entity = entityById(id);
        if (entity != null)
            entity.remove();
    }

    private Entity entityById(UUID id) {
        return id != null ? plugin.getServer().getEntity(id) : null;
    }

    private static Material resolveMaterial(String name, Material fallback) {
        if (name == null) return fallback;

        var matched = Material.matchMaterial(name);
        return matched != null ? matched : fallback;
    }
}
