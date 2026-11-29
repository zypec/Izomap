package dev.zypec.izomap.map;

import dev.zypec.izomap.Izomap;
import dev.zypec.izomap.camera.Camera;
import dev.zypec.izomap.camera.CameraManager;
import dev.zypec.izomap.config.PermissionLimit;
import dev.zypec.izomap.config.Permissions;
import dev.zypec.izomap.map.PlacementArea.Fit;
import dev.zypec.izomap.render.CaptureProgress;
import dev.zypec.izomap.render.CaptureSpec;
import dev.zypec.izomap.render.CaptureTooLargeException;
import dev.zypec.izomap.render.RenderResult;
import dev.zypec.izomap.render.RenderService;
import dev.zypec.izomap.util.Failures;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Runtime management of photos: capture, slicing, hanging, persistence and restoring
 * the images after a restart.
 *
 * <p>Shooting and hanging are separate. A capture only produces a photo; putting it on
 * a wall is a second, undoable step that goes through the ghost preview in
 * {@code dev.zypec.izomap.place}. Taking a photo down leaves the photo itself alone —
 * only {@link #delete} throws it away.</p>
 */
public final class PhotoManager {

    /**
     * Permission prefix that overrides {@code settings.max-photos-per-camera}.
     */
    private static final String PHOTO_LIMIT_PERMISSION = "izomap.max_photos_by_camera";

    /**
     * How often a running capture repaints its percentage. Fast enough to look alive,
     * slow enough that the hologram is not rewritten every tick.
     */
    private static final long PROGRESS_PERIOD_TICKS = 10L;

    private final Izomap plugin;
    private final CameraManager cameraManager;
    private final RenderService renderService;
    private final MapService mapService;
    private final MapPlacer placer;
    private final PhotoKeys keys;
    private final PhotoStorage storage;
    private final PhotoCache cache;
    private final PhotoExporter exporter;
    private final CaptureQueue queue;

    private final Map<UUID, Photo> photos = new ConcurrentHashMap<>();

    /**
     * Cameras with a shutter open, mapped to whoever pressed it.
     */
    private final Map<UUID, UUID> watched = new ConcurrentHashMap<>();
    /** Who watches a capture that nobody in the game started: the console, through the web editor. */
    private static final UUID NOBODY = new UUID(0L, 0L);
    private ScheduledTask progressTask;

    /**
     * Whether {@code photos.yml} has been read. Until then an unknown frame is not an
     * orphan, only one whose record has not arrived yet.
     */
    private volatile boolean loaded;

    public PhotoManager(Izomap plugin, CameraManager cameraManager,
                        RenderService renderService, MapService mapService, PhotoKeys keys) {
        this.plugin = plugin;
        this.cameraManager = cameraManager;
        this.renderService = renderService;
        this.mapService = mapService;
        this.placer = new MapPlacer(plugin, mapService, keys);
        this.keys = keys;
        this.storage = new PhotoStorage(plugin);
        this.cache = new PhotoCache(plugin);
        this.exporter = new PhotoExporter(plugin);
        this.queue = new CaptureQueue(plugin);
    }

    // --- lifecycle ---

    public void load() {
        storage.load().thenRun(() -> plugin.runOnMain(() -> {
            ingest(storage.readAll());
            loaded = true;
            sweepLoadedWorlds();
            restoreAll();
            cache.retainOnly(photos.keySet());
            photosChanged();
        }));
    }

    /**
     * Clears the orphans in chunks that loaded before the records did; their load event
     * came while an unknown frame could not yet be told from one still waiting for its
     * record.
     */
    private void sweepLoadedWorlds() {
        var removed = 0;
        for (var world : plugin.getServer().getWorlds())
            removed += sweepOrphanFrames(world.getEntities());

        if (removed > 0)
            plugin.messages().info("log.orphan-frames-swept",
                    Placeholder.unparsed("count", String.valueOf(removed)));
    }

    /**
     * Whether the records have been read from disk.
     */
    public boolean isLoaded() {
        return loaded;
    }

    private void ingest(List<Photo> loaded) {
        for (var photo : loaded) {
            photos.put(photo.id(), photo);
        }
        plugin.messages().info("log.photos-loaded",
                Placeholder.unparsed("count", String.valueOf(loaded.size())));
    }

    /**
     * Tells the cameras their photo counts moved. Cameras load before photos do, so
     * without this their holograms would sit on the count they saw at startup: zero.
     */
    private void photosChanged() {
        cameraManager.refreshHolograms();
    }

    /**
     * Restores the image of every photo that hangs somewhere, from the cache, falling
     * back to a re-render only where the cache cannot serve it.
     *
     * <p>Photos that were shot but never put up are left alone: nothing on a wall
     * depends on them, and rendering every one of them at startup is exactly the cost
     * the cache exists to avoid. Their image is produced the moment it is asked for.</p>
     *
     * <p>Reading is asynchronous and per photo, so startup does not wait on it; each
     * tile is applied on the main thread as it becomes ready.</p>
     */
    private void restoreAll() {
        for (var photo : photos.values()) {
            if (!photo.isPlaced() || Bukkit.getWorld(photo.placement().worldId()) == null) continue;

            cache.read(photo.id(), photo.grid()).whenComplete((result, error) -> {
                if (error == null && result != null) {
                    plugin.runOnMain(() -> applyToMaps(photo, ImageSlicer.slice(framed(photo, result), photo.grid())));
                } else {
                    plugin.runOnMain(() -> reRenderFromSpec(photo));
                }
            });
        }
    }

    /**
     * Renders a photo again from its stored parameters and rewrites the cache. Used
     * when the cache file is missing or unreadable; the maps are left as they are when
     * there is nothing left to render from. Main thread only.
     */
    private void reRenderFromSpec(Photo photo) {
        var spec = photo.spec();
        var recovered = spec == null;
        if (recovered) {
            // Placed before specs were recorded: the source camera is all we have, and
            // its current settings may no longer match what is on the wall.
            var camera = cameraManager.byOwnerAndName(photo.owner(), photo.cameraName()).orElse(null);
            if (camera == null) {
                plugin.messages().warn("log.photo-unrestorable",
                        Placeholder.unparsed("name", photo.name()),
                        Placeholder.unparsed("id", photo.shortId()));
                return;
            }
            spec = renderService.specFor(camera);
        }

        var grid = photo.grid();
        var used = spec;
        queue.submit(photo.id(), () -> renderService.capture(used, grid.widthPx(), grid.heightPx()).whenComplete((result, error) -> {
            if (error != null || result == null) {
                plugin.messages().warn("log.photo-recapture-failed",
                        Placeholder.unparsed("name", photo.name()),
                        Placeholder.unparsed("reason", plugin.messages().reason(error)));
                return;
            }
            var image = baked(photo, result);
            cache.write(photo.id(), grid, image);
            plugin.runOnMain(() -> {
                applyToMaps(photo, ImageSlicer.slice(framed(photo, image), grid));
                if (recovered) {
                    // Pin the parameters now, so the image stops following the camera
                    // from here on even if the cache is lost again.
                    replace(photo.withCapture(photo.cameraName(), used));
                }
            });
        }), null, null);
    }

    /**
     * Marks the camera as shooting, or done, and shows it wherever the camera is being
     * watched: the preview's status line and the hologram above the model.
     *
     * <p>A capture takes long enough to look like nothing happened, and the photo only
     * announces itself once it exists. Main thread only.</p>
     */
    /** The player behind a sender, or {@code null} for the console. */
    private static Player inGame(CommandSender sender) {
        return sender instanceof Player player ? player : null;
    }

    private CaptureProgress shutter(Camera camera, Player actor, boolean open) {
        if (camera == null) return null;

        var progress = open ? new CaptureProgress() : null;
        camera.captureProgress(progress);
        if (open) {
            watched.put(camera.id(), actor == null ? NOBODY : actor.getUniqueId());
            startProgressTask();
        } else {
            watched.remove(camera.id());
        }
        showProgress(camera, actor);
        return progress;
    }

    /**
     * Repaints the two places a running capture shows itself: the preview's status line
     * and the hologram above the model. Main thread only.
     */
    private void showProgress(Camera camera, Player actor) {
        if (cameraManager.syncHologram(camera))
            cameraManager.persist();

        if (actor != null)
            plugin.preview().showStatus(camera, actor);
    }

    /**
     * Keeps the percentage moving while a capture runs.
     *
     * <p>Neither surface refreshes itself often enough on its own: the hologram is only
     * rewritten when something changes it, and the preview's status task skips cameras
     * nobody is watching — which includes the one whose photographer has a full offhand.
     * The task exists only while a shutter is open.</p>
     */
    private void startProgressTask() {
        if (progressTask != null) return;

        progressTask = plugin.getServer().getGlobalRegionScheduler().runAtFixedRate(
                plugin, task -> tickProgress(), PROGRESS_PERIOD_TICKS, PROGRESS_PERIOD_TICKS);
    }

    private void tickProgress() {
        for (var entry : Map.copyOf(watched).entrySet()) {
            var camera = cameraManager.byId(entry.getKey());
            if (camera == null || !camera.capturing()) {
                watched.remove(entry.getKey());
                continue;
            }
            showProgress(camera, plugin.getServer().getPlayer(entry.getValue()));
        }
        if (watched.isEmpty() && progressTask != null) {
            progressTask.cancel();
            progressTask = null;
        }
    }

    private void applyToMaps(Photo photo, List<MapTile> tiles) {
        if (!photo.isPlaced()) return;

        var mapIds = photo.placement().mapIds();
        var count = Math.min(mapIds.size(), tiles.size());
        for (var i = 0; i < count; i++) {
            var view = Bukkit.getMap(mapIds.get(i));
            if (view != null)
                mapService.applyTile(view, tiles.get(i).argb());
        }
    }

    /**
     * Reports a capture failure to the player, with a dedicated budget message.
     */
    private void reportCaptureError(CommandSender player, String cameraName, Throwable error) {
        if (Failures.unwrap(error) instanceof CaptureTooLargeException tooLarge) {
            plugin.runOnMain(() -> plugin.messages().send(player, "photo.too-large",
                    Placeholder.unparsed("required", String.valueOf(tooLarge.required())),
                    Placeholder.unparsed("budget", String.valueOf(tooLarge.budget()))));
            return;
        }
        plugin.messages().warn("log.photo-render-failed",
                Placeholder.unparsed("camera", cameraName),
                Placeholder.unparsed("reason", plugin.messages().reason(error)));
        plugin.runOnMain(() -> plugin.messages().send(player, "photo.failed"));
    }

    public void saveSync() {
        storage.saveAllSync(photos.values());
    }

    // --- capture ---

    /**
     * Whether this player may shoot the camera as it currently stands, telling them
     * which setting stopped them when they may not.
     *
     * <p>The camera carries the settings, not the player, and a camera can be set up by
     * somebody else — an admin's camera left on {@code SHARP}, a filter granted to one
     * group and used by another. The capture screen only offers what the player holds,
     * so this is the shot they did not go through the screen for: the commands, and the
     * screen they opened before losing the permission.</p>
     *
     * <p>Nothing is quietly downgraded. A photo taken at settings other than the ones
     * shown is a worse outcome than a refusal that names the setting.</p>
     */
    public boolean mayCapture(CommandSender player, Camera camera, GridOption grid) {
        if (!Permissions.style(player, camera.style()))
            return deny(player, "style", camera.style().name());

        if (!Permissions.filter(player, camera.colorFilter()))
            return deny(player, "filter", camera.colorFilter().id());

        if (!Permissions.sky(player, camera.sky()))
            return deny(player, "sky", camera.sky().name());

        if (camera.skyBodies() && !Permissions.skyBodies(player))
            return deny(player, "sky-bodies", "on");

        if (!Permissions.ratio(player, camera.aspectRatio()))
            return deny(player, "ratio", camera.aspectRatio().label());

        if (camera.focusEnabled() && !Permissions.focus(player))
            return deny(player, "focus", "on");

        if (camera.fogEnabled() && !Permissions.fog(player))
            return deny(player, "fog", "on");

        if (camera.textures() && !Permissions.textures(player))
            return deny(player, "textures", "on");

        // The console has no tile allowance to read and every permission.
        if (player instanceof Player shooter && !Permissions.grid(shooter, grid, plugin.config().maxMapTiles())) {
            plugin.messages().send(player, "photo.grid-not-allowed",
                    Placeholder.unparsed("grid", grid.label()),
                    Placeholder.unparsed("tiles", String.valueOf(grid.tileCount())),
                    Placeholder.unparsed("limit", String.valueOf(
                            Permissions.mapTiles(shooter, plugin.config().maxMapTiles()))));
            return false;
        }
        return true;
    }

    /**
     * Reports a setting the player may not shoot with, and returns {@code false} so the
     * caller can hand the answer straight back.
     */
    private boolean deny(CommandSender player, String setting, String value) {
        plugin.messages().send(player, "photo.setting-not-allowed",
                Placeholder.component("setting", plugin.messages().getOr("setting." + setting, setting)),
                Placeholder.component("value", plugin.messages().getOr(setting + "." + value, value)));
        return false;
    }

    /**
     * Shoots the camera and files the result under the player's photos. Nothing is put
     * up in the world; that is {@link #place}'s job. Must be started on the main thread.
     */
    public void capture(Player player, Camera camera, String name, GridOption grid) {
        capture(player, player.getUniqueId(), camera, name, grid);
    }

    /**
     * The same, shot by {@code actor} and filed under {@code owner}'s photos. The console,
     * through the web editor, shoots a player's camera this way: the photo is the camera
     * owner's, the console has no photo limit, and what is said goes to the console.
     */
    public void capture(CommandSender actor, UUID owner, Camera camera, String name, GridOption grid) {
        var player = actor;
        // Checked here rather than only at the button, so no path can shoot past it.
        if (actor instanceof Player shooter && atLimit(shooter, camera)) {
            plugin.messages().send(player, "photo.limit-reached",
                    Placeholder.unparsed("limit", String.valueOf(limitFor(shooter))));
            return;
        }
        if (!mayCapture(player, camera, grid))
            return;
        if (queue.busy(camera.id())) {
            plugin.messages().send(player, "photo.busy");
            return;
        }
        var start = System.currentTimeMillis();

        // Frozen once, so the cache, the record and the image all describe the same shot:
        // the one the player pressed the button on, however long it waits in line.
        var spec = renderService.specFor(camera);
        var photo = new Photo(UUID.randomUUID(), owner,
                uniqueName(owner, name), camera.name(), spec, grid, null);

        queue.submit(camera.id(),
                () -> shoot(player, camera, spec, grid, photo, start),
                position -> plugin.messages().send(player, "photo.queued",
                        Placeholder.unparsed("position", String.valueOf(position))),
                waited -> plugin.messages().send(player, waited ? "photo.starting" : "photo.capturing"));
    }

    private CompletableFuture<?> shoot(CommandSender player, Camera camera, CaptureSpec spec, GridOption grid,
                                       Photo photo, long start) {
        var progress = shutter(camera, inGame(player), true);
        return renderService.capture(spec, grid.widthPx(), grid.heightPx(), progress).whenComplete((result, error) -> {
            plugin.runOnMain(() -> shutter(camera, inGame(player), false));
            if (error != null || result == null) {
                reportCaptureError(player, camera.name(), error);
                return;
            }
            cache.write(photo.id(), grid, result);
            plugin.runOnMain(() -> {
                photos.put(photo.id(), photo);
                storage.saveAll(photos.values());
                photosChanged();
                plugin.messages().send(player, "photo.captured",
                        Placeholder.unparsed("name", photo.name()),
                        Placeholder.unparsed("id", photo.shortId()),
                        Placeholder.unparsed("ms", String.valueOf(System.currentTimeMillis() - start)));
            });
        });
    }

    /**
     * Where a camera's photo stands in the capture queue, as {@link CaptureQueue#position}.
     */
    public int queuePosition(UUID cameraId) {
        return queue.position(cameraId);
    }

    /**
     * Shoots the camera for a file rather than for the wall: the same capture as
     * {@link #capture}, through the same queue and the same checks, with the frame drawn
     * on, and no photo filed or counted against the limit. What the web editor exports.
     * Must be started on the main thread; fails with an {@link IllegalStateException}
     * naming why when it may not shoot.
     *
     * @param frameId a frame the player may use, or {@code null} for none
     */
    public CompletableFuture<RenderResult> shootForExport(CommandSender player, Camera camera, GridOption grid, String frameId) {
        if (!mayCapture(player, camera, grid))
            return CompletableFuture.failedFuture(new IllegalStateException("Those settings are not allowed for you; the game says which."));
        var frame = frameId == null ? null : plugin.frames().byId(frameId);
        if (frameId != null && (frame == null || !Permissions.frame(player, frame.id())))
            return CompletableFuture.failedFuture(new IllegalStateException("That frame is not one you can use."));

        var spec = renderService.specFor(camera);
        CompletableFuture<RenderResult> out = new CompletableFuture<>();
        var accepted = queue.submit(camera.id(), () -> {
            var progress = shutter(camera, inGame(player), true);
            return renderService.capture(spec, grid.widthPx(), grid.heightPx(), progress).whenComplete((result, error) -> {
                plugin.runOnMain(() -> shutter(camera, inGame(player), false));
                if (error != null || result == null) {
                    reportCaptureError(player, camera.name(), error);
                    out.completeExceptionally(error != null ? error : new IllegalStateException("The capture came back empty."));
                    return;
                }
                out.complete(PhotoFrames.draw(result, frame));
            });
        }, null, null);
        if (!accepted) return CompletableFuture.failedFuture(new IllegalStateException("This camera is already taking a photo."));
        return out;
    }

    /**
     * Shoots a photo again, keeping everything else about it. A photo that hangs
     * somewhere is rewritten in place, on the same maps.
     *
     * <p>The parameters come from the source camera's <b>current</b> settings, which is
     * the whole point of a retake. When that camera is gone the photo's own stored
     * parameters stand in, so the shot is repeated from the same spot and only the
     * world has moved on. Must be started on the main thread.</p>
     *
     * @param source camera to shoot from, or {@code null} for the photo's own
     */
    public void retake(Player player, Photo photo, Camera source) {
        var camera = source != null
                ? source
                : cameraManager.byOwnerAndName(photo.owner(), photo.cameraName()).orElse(null);
        var spec = camera != null ? renderService.specFor(camera) : photo.spec();
        if (spec == null) {
            plugin.messages().send(player, "map.photo-no-source",
                    Placeholder.unparsed("camera", photo.cameraName()));
            return;
        }

        var cameraName = camera != null ? camera.name() : photo.cameraName();
        var key = camera != null ? camera.id() : photo.id();
        var start = System.currentTimeMillis();
        var accepted = queue.submit(key,
                () -> reshoot(player, photo, camera, cameraName, spec, start),
                position -> plugin.messages().send(player, "photo.queued",
                        Placeholder.unparsed("position", String.valueOf(position))),
                waited -> plugin.messages().send(player, waited ? "photo.starting" : "photo.capturing"));
        if (!accepted)
            plugin.messages().send(player, "photo.busy");
    }

    private CompletableFuture<?> reshoot(Player player, Photo photo, Camera camera, String cameraName,
                                         CaptureSpec spec, long start) {
        var progress = shutter(camera, player, true);
        var grid = photo.grid();
        return renderService.capture(spec, grid.widthPx(), grid.heightPx(), progress).whenComplete((result, error) -> {
            plugin.runOnMain(() -> shutter(camera, player, false));
            if (error != null || result == null) {
                // Nothing was written yet, so the wall still shows the previous shot.
                reportCaptureError(player, cameraName, error);
                return;
            }
            // A re-render comes out unframed, and an embedded frame has nowhere else to
            // live: without painting it back in, a retake would strip a frame the player
            // was told could never be removed.
            var image = baked(photo, result);
            cache.write(photo.id(), grid, image);
            plugin.runOnMain(() -> {
                var current = photos.get(photo.id());
                if (current == null) return; // deleted while the render was running

                applyToMaps(current, ImageSlicer.slice(framed(current, image), grid));
                replace(current.withCapture(cameraName, spec));
                plugin.messages().send(player, "map.photo-retaken",
                        Placeholder.unparsed("name", photo.name()),
                        Placeholder.unparsed("camera", cameraName),
                        Placeholder.unparsed("ms", String.valueOf(System.currentTimeMillis() - start)));
            });
        });
    }

    // --- hanging and taking down ---

    /**
     * Hangs the photo in the area the player lined up with the ghost preview. Must be
     * started on the main thread.
     *
     * @param done told on the main thread how it went: {@link Fit#FITS} once hung, the
     *             reason it was refused, or {@code null} when the photo could not be
     *             hung at all (its image failed, or it was deleted meanwhile)
     */
    public void place(Player player, Photo photo, PlacementArea area, Consumer<Fit> done) {
        image(photo).whenComplete((result, error) -> {
            if (error != null || result == null) {
                plugin.messages().warn("log.photo-unplaceable",
                        Placeholder.unparsed("name", photo.name()),
                        Placeholder.unparsed("reason", plugin.messages().reason(error)));
                plugin.runOnMain(() -> {
                    plugin.messages().send(player, "photo.failed");
                    done.accept(null);
                });
                return;
            }
            plugin.runOnMain(() -> {
                var current = photos.get(photo.id());
                if (current == null) {
                    done.accept(null); // deleted while the image was being fetched
                    return;
                }

                // Placing an already hanging photo moves it; the old frames have to go
                // first or they stay behind with nothing pointing at them.
                var moved = current.isPlaced();
                if (moved)
                    removeFrames(current);

                var hung = placer.place(player, area, current.id(), current.grid(),
                        ImageSlicer.slice(result, current.grid()));
                if (hung.placement() == null) {
                    // The old frames are already down, so the record cannot keep
                    // claiming them; the photo lands back in the unplaced list.
                    if (moved)
                        replace(current.withPlacement(null));

                    plugin.messages().send(player, switch (hung.refusal()) {
                        case PROTECTED -> "map.place-protected";
                        case NO_SUPPORT -> "map.place-no-support";
                        default -> "map.place-blocked";
                    });
                    done.accept(hung.refusal());
                    return;
                }
                replace(current.withPlacement(hung.placement()));
                plugin.messages().send(player, "map.placed",
                        Placeholder.unparsed("name", current.name()),
                        Placeholder.unparsed("count", String.valueOf(hung.placement().mapIds().size())));
                done.accept(Fit.FITS);
            });
        });
    }

    /**
     * Whether this player's photos get a backing block where nothing is there to hang
     * on; the ghost preview shows one only then.
     */
    public boolean buildsBacking(Player player) {
        return placer.buildsBacking(player);
    }

    /**
     * Takes the photo off the wall but keeps it: the image and its parameters are still
     * there, so it can go back up somewhere else.
     */
    public void unplace(Photo photo) {
        if (!photo.isPlaced()) return;

        removeFrames(photo);
        replace(photo.withPlacement(null));
    }

    /**
     * Throws the photo away for good, frames, record and cached image alike.
     */
    public void delete(Photo photo) {
        plugin.placement().cancelFor(photo.id(), "placement.ended-photo-removed");
        if (photo.isPlaced())
            removeFrames(photo);

        photos.remove(photo.id());
        cache.delete(photo.id());
        storage.saveAll(photos.values());
        photosChanged();
    }

    /**
     * Renames the photo, or reports that the owner already has one by that name.
     */
    /**
     * Follows a camera to its new name: a photo belongs to its camera by the camera's name,
     * so its owner's photos taken with the old name are filed under the new one.
     */
    public void cameraRenamed(UUID owner, String from, String to) {
        var changed = false;
        for (var photo : List.copyOf(photos.values()))
            if (photo.owner().equals(owner) && photo.cameraName().equalsIgnoreCase(from)) {
                photos.put(photo.id(), photo.withCapture(to, photo.spec()));
                changed = true;
            }
        if (changed) {
            storage.saveAll(photos.values());
            photosChanged();
        }
    }

    public boolean rename(Photo photo, String name) {
        if (nameTaken(photo.owner(), name, photo.id()))
            return false;

        replace(photo.withName(name));
        return true;
    }

    /**
     * Removes every photo of a player and returns how many were removed.
     */
    public int removeAllOwned(UUID owner) {
        var owned = ownedBy(owner);
        for (var photo : owned) {
            plugin.placement().cancelFor(photo.id(), "placement.ended-photo-removed");
            if (photo.isPlaced())
                removeFrames(photo);

            photos.remove(photo.id());
            cache.delete(photo.id());
        }
        if (!owned.isEmpty()) {
            storage.saveAll(photos.values());
            photosChanged();
        }
        return owned.size();
    }

    /**
     * Throws away every photo taken with one camera and returns how many. Used when the
     * camera itself goes: a photo names the camera it came from, and a retake needs it,
     * so an orphaned photo would be a picture nothing can reshoot. Main thread only.
     */
    public int removeAllTakenWith(UUID owner, String cameraName) {
        var taken = takenWith(owner, cameraName);
        for (var photo : taken) {
            delete(photo);
        }
        return taken.size();
    }

    /**
     * Takes down the record of every photo of the owner whose frames are gone from the
     * world, and returns how many. The photos themselves survive as unplaced ones: the
     * wall is what went missing, not the picture. Main thread only.
     */
    public int cleanupOwned(UUID owner) {
        var removed = 0;
        for (var photo : ownedBy(owner)) {
            if (!photo.isPlaced() || Bukkit.getWorld(photo.placement().worldId()) == null)
                continue;

            loadChunks(photo);
            var anyAlive = photo.placement().frameIds().stream()
                    .anyMatch(id -> plugin.getServer().getEntity(id) != null);
            if (!anyAlive) {
                photos.put(photo.id(), photo.withPlacement(null));
                removed++;
            }
        }
        if (removed > 0) {
            storage.saveAll(photos.values());
            photosChanged();
        }
        return removed;
    }

    /**
     * Removes the frame entities and their maps without dropping items. The chunks
     * are loaded first because {@code getEntity} returns null for unloaded ones,
     * which would leave the frames behind in the world.
     *
     * <p>A frame that still cannot be resolved is reported rather than passed over:
     * silence here reads in the world as a photo that refuses to come down, with
     * nothing in the log to say why. {@link #removeOrphanFrames} clears whatever is
     * left this way.</p>
     */
    private void removeFrames(Photo photo) {
        loadChunks(photo);
        var missing = 0;
        for (var frameId : photo.placement().frameIds()) {
            var entity = plugin.getServer().getEntity(frameId);
            if (entity != null) {
                entity.remove();
            } else {
                missing++;
            }
        }
        if (missing > 0) {
            plugin.messages().warn("log.frames-missing",
                    Placeholder.unparsed("name", photo.name()),
                    Placeholder.unparsed("id", photo.shortId()),
                    Placeholder.unparsed("missing", String.valueOf(missing)),
                    Placeholder.unparsed("total", String.valueOf(photo.placement().frameIds().size())));
        }
    }

    /**
     * Removes photo frames in the world that no record claims any more, and returns how
     * many were removed. Main thread only.
     *
     * <p>Three ways a frame ends up here: its photo was deleted while the frame could
     * not be resolved, the record was taken down without the world following, or the
     * photo was rehung somewhere else and the old grid stayed up. All three leave a
     * frame that no longer belongs to anything, and until it is hit by a player nothing
     * takes it down.</p>
     *
     * <p>{@link World#getEntities()} only sees loaded chunks, so this sweeps the area
     * around whoever asked. Frames a record still claims are never touched, and neither
     * is anything before {@code photos.yml} has been read — an unknown id means an
     * orphan only once every record is in.</p>
     */
    public int removeOrphanFrames(World world) {
        return loaded ? removeOrphans(world.getEntities()) : 0;
    }

    /**
     * The same sweep without being asked, over entities that have just loaded and, once
     * {@code photos.yml} is in, over everything loaded already. A frame nothing claims is
     * worth nothing and nobody would ever take it down otherwise.
     *
     * <p>Skipped while there are no records at all. An empty set is what a
     * {@code photos.yml} that failed to parse looks like, and sweeping then would take
     * every photo on the server off its wall; {@code /izocam cleanup} still clears them
     * when asked.</p>
     */
    public int sweepOrphanFrames(Iterable<? extends Entity> entities) {
        return loaded && !photos.isEmpty() ? removeOrphans(entities) : 0;
    }

    private int removeOrphans(Iterable<? extends Entity> entities) {
        var removed = 0;
        for (var entity : entities) {
            if (!(entity instanceof ItemFrame frame))
                continue;

            var photoId = keys.readPhotoId(frame.getPersistentDataContainer());
            if (photoId == null)
                continue;

            var photo = photos.get(photoId);
            if (photo != null && photo.isPlaced()
                && photo.placement().frameIds().contains(frame.getUniqueId()))
                continue;

            frame.remove();
            removed++;
        }
        return removed;
    }

    /**
     * Loads the chunks the photo spans, so its frames can be resolved.
     */
    private void loadChunks(Photo photo) {
        var placement = photo.placement();
        var world = Bukkit.getWorld(placement.worldId());
        if (world == null) return;

        var span = Math.max(photo.grid().cols(), photo.grid().rows()) + 2;
        var minChunkX = (placement.baseX() - span) >> 4;
        var maxChunkX = (placement.baseX() + span) >> 4;
        var minChunkZ = (placement.baseZ() - span) >> 4;
        var maxChunkZ = (placement.baseZ() + span) >> 4;
        for (var cx = minChunkX; cx <= maxChunkX; cx++)
            for (var cz = minChunkZ; cz <= maxChunkZ; cz++)
                world.getChunkAt(cx, cz);
    }

    /**
     * Stores an updated copy of a photo and writes the collection out.
     */
    private void replace(Photo photo) {
        photos.put(photo.id(), photo);
        storage.saveAll(photos.values());
    }

    /**
     * The name with a number appended until it is free.
     *
     * <p>The capture dialog offers the camera's name by default, so shooting twice in a
     * row would otherwise be refused for a name clash. Now that shooting is cheap and
     * meant to be repeated, numbering the shot beats turning it away.</p>
     */
    private String uniqueName(UUID owner, String name) {
        if (!nameTaken(owner, name, null))
            return name;

        for (var suffix = 2; ; suffix++) {
            var candidate = name + "-" + suffix;
            if (!nameTaken(owner, candidate, null))
                return candidate;
        }
    }

    private boolean nameTaken(UUID owner, String name, UUID exceptId) {
        return photos.values().stream().anyMatch(p -> p.owner().equals(owner)
                                                     && !p.id().equals(exceptId)
                                                     && p.name().equalsIgnoreCase(name));
    }

    // --- frames ---

    /**
     * Puts a frame around a hanging photo, or takes the current one off when
     * {@code frameId} is {@code null}. Main thread only.
     *
     * <p>Two ways to carry it, chosen by {@code photo.frames.embed} at the moment the
     * frame goes on:</p>
     *
     * <ul>
     *   <li><b>Referenced</b> (the default) — only the id is recorded, and the border is
     *       drawn over the cached image every time it is put on the maps. One pass over
     *       the pixels, and the frame can be changed or taken off later.</li>
     *   <li><b>Embedded</b> — the border is written <i>into</i> the cached image. The
     *       photo then needs nothing but its own file, and the frame is part of the
     *       picture for good; nothing can undo it, which is the point.</li>
     * </ul>
     *
     * <p>The choice is frozen per photo rather than read at drawing time, so flipping the
     * setting later cannot go back and strip the frames off photos that were hung with
     * one baked in.</p>
     */
    public void applyFrame(CommandSender player, Photo photo, String frameId) {
        if (!photo.frameEditable()) {
            plugin.messages().send(player, "frame.locked");
            return;
        }
        if (frameId == null) {
            replace(photo.withFrame(null, false));
            refreshMaps(photo.withFrame(null, false));
            plugin.messages().send(player, "frame.removed",
                    Placeholder.unparsed("name", photo.name()));
            return;
        }

        var frame = plugin.frames().byId(frameId);
        if (frame == null) {
            plugin.messages().send(player, "frame.unknown", Placeholder.unparsed("frame", frameId));
            return;
        }
        if (!Permissions.frame(player, frame.id())) {
            plugin.messages().send(player, "frame.not-allowed",
                    Placeholder.component("frame", frameName(frame.id())));
            return;
        }

        if (!plugin.config().framesEmbed()) {
            var framedPhoto = photo.withFrame(frame.id(), false);
            replace(framedPhoto);
            refreshMaps(framedPhoto);
            announceFrame(player, framedPhoto, frame.id());
            return;
        }

        // Embedding rewrites the cache, so the picture has to be fetched, drawn on and
        // written back before the record may claim the frame is in it.
        rawImage(photo).thenApply(image -> PhotoFrames.draw(image, frame))
                .whenComplete((image, error) -> {
                    if (error != null || image == null) {
                        plugin.messages().warn("log.frame-failed",
                                Placeholder.unparsed("name", photo.name()),
                                Placeholder.unparsed("reason", plugin.messages().reason(error)));
                        plugin.runOnMain(() -> plugin.messages().send(player, "frame.failed"));
                        return;
                    }
                    cache.write(photo.id(), photo.grid(), image).whenComplete((ignored, writeError) ->
                            plugin.runOnMain(() -> {
                                var current = photos.get(photo.id());
                                if (current == null) return; // deleted while it was drawn

                                var framedPhoto = current.withFrame(frame.id(), true);
                                replace(framedPhoto);
                                applyToMaps(framedPhoto, ImageSlicer.slice(image, framedPhoto.grid()));
                                announceFrame(player, framedPhoto, frame.id());
                            }));
                });
    }

    private void announceFrame(CommandSender player, Photo photo, String frameId) {
        plugin.messages().send(player, photo.frameEmbedded() ? "frame.applied-embedded" : "frame.applied",
                Placeholder.unparsed("name", photo.name()),
                Placeholder.component("frame", frameName(frameId)));
    }

    /**
     * A frame's display name, falling back to its id.
     */
    public net.kyori.adventure.text.Component frameName(String frameId) {
        return plugin.messages().getOr("frame." + frameId, frameId);
    }

    /**
     * Redraws a hanging photo's maps from its image. Does nothing for one that hangs
     * nowhere: its image is produced when it goes up. Main thread only.
     */
    private void refreshMaps(Photo photo) {
        if (!photo.isPlaced()) return;

        image(photo).whenComplete((image, error) -> {
            if (error != null || image == null) {
                plugin.messages().warn("log.photo-refresh-failed",
                        Placeholder.unparsed("name", photo.name()),
                        Placeholder.unparsed("reason", plugin.messages().reason(error)));
                return;
            }
            plugin.runOnMain(() -> applyToMaps(photo, ImageSlicer.slice(image, photo.grid())));
        });
    }

    // --- image access ---

    /**
     * The photo's image: the cache first, a re-render from its capture parameters when
     * the cache cannot serve it.
     *
     * <p>Fails only when neither is available, which is a photo placed before specs
     * were recorded whose cache file is also gone.</p>
     */
    public CompletableFuture<RenderResult> image(Photo photo) {
        return rawImage(photo).thenApply(image -> framed(photo, image));
    }

    /**
     * The image as it was captured, without the frame. What a reframe starts from, and
     * what the cache holds unless the frame was embedded.
     */
    private CompletableFuture<RenderResult> rawImage(Photo photo) {
        return cache.read(photo.id(), photo.grid())
                // A cache miss is expected, not exceptional; it decides the next step.
                .handle((result, error) -> result)
                .thenCompose(cached -> cached != null
                        ? CompletableFuture.completedFuture(cached)
                        : renderFromSpec(photo));
    }

    /**
     * The image with the photo's frame drawn on, or the image itself when there is none
     * to draw — including when the frame is already part of the cached pixels.
     */
    private RenderResult framed(Photo photo, RenderResult image) {
        if (!photo.needsFrameDrawn())
            return image;

        return PhotoFrames.draw(image, plugin.frames().byId(photo.frameId()));
    }

    /**
     * The image as it should be <b>written to the cache</b>: with the frame in it when
     * the photo carries an embedded one, without it otherwise.
     *
     * <p>The mirror of {@link #framed}: between them, a frame is drawn exactly once —
     * on the way into the file for an embedded frame, on the way out to the maps for a
     * referenced one.</p>
     */
    private RenderResult baked(Photo photo, RenderResult image) {
        if (!photo.frameEmbedded() || photo.frameId() == null)
            return image;

        return PhotoFrames.draw(image, plugin.frames().byId(photo.frameId()));
    }

    /**
     * Re-renders from the stored spec. The capture itself has to start on the main thread.
     */
    private CompletableFuture<RenderResult> renderFromSpec(Photo photo) {
        var spec = photo.spec();
        if (spec == null)
            return CompletableFuture.failedFuture(new IllegalStateException(
                    "Photo has neither a cached image nor capture parameters: " + photo.shortId()));

        CompletableFuture<RenderResult> out = new CompletableFuture<>();
        plugin.runOnMain(() -> queue.submit(null,
                () -> renderService.capture(spec, photo.grid().widthPx(), photo.grid().heightPx())
                        .whenComplete((result, error) -> {
                            if (error != null) {
                                out.completeExceptionally(error);
                            } else {
                                out.complete(result);
                            }
                        }), null, null));
        return out;
    }

    /**
     * Writes the photo to a PNG under {@code exports/} and reports the result.
     */
    public void export(Player player, Photo photo, String fileName) {
        var start = System.currentTimeMillis();
        image(photo)
                .thenCompose(result -> exporter.write(result, photo.name(), fileName)
                        .thenApply(file -> Map.entry(result, file)))
                .whenComplete((written, error) -> {
                    if (error != null || written == null) {
                        plugin.messages().warn("log.photo-export-failed",
                                Placeholder.unparsed("id", photo.shortId()),
                                Placeholder.unparsed("reason", plugin.messages().reason(error)));
                        plugin.runOnMain(() -> plugin.messages().send(player, "photo.export-failed"));
                        return;
                    }
                    var result = written.getKey();
                    var file = written.getValue();
                    plugin.runOnMain(() -> plugin.messages().send(player, "photo.saved",
                            Placeholder.unparsed("file", relativePath(file)),
                            Placeholder.unparsed("width", String.valueOf(result.width())),
                            Placeholder.unparsed("height", String.valueOf(result.height())),
                            Placeholder.unparsed("size", String.valueOf(kilobytes(file))),
                            Placeholder.unparsed("ms", String.valueOf(System.currentTimeMillis() - start))));
                });
    }

    /**
     * Shown to the player relative to the data folder; the absolute path is noise.
     */
    private String relativePath(Path file) {
        var base = plugin.getDataFolder().toPath();
        return file.startsWith(base) ? base.relativize(file).toString() : file.toString();
    }

    private static long kilobytes(Path file) {
        try {
            return Math.max(1L, Files.size(file) / 1024L);
        } catch (java.io.IOException ex) {
            return 0L;
        }
    }

    // --- queries ---

    public List<Photo> ownedBy(UUID owner) {
        List<Photo> out = new ArrayList<>();
        for (var photo : photos.values())
            if (photo.owner().equals(owner))
                out.add(photo);
        return out;
    }

    /**
     * The owner's photos taken with a given camera, oldest name order, for the list UI.
     */
    public List<Photo> takenWith(UUID owner, String cameraName) {
        return photos.values().stream()
                .filter(p -> p.owner().equals(owner) && p.cameraName().equalsIgnoreCase(cameraName))
                .sorted(java.util.Comparator.comparing(Photo::name, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    /**
     * How many photos this player may keep per camera: their permission when they hold
     * one, the configured limit otherwise, or {@link PermissionLimit#UNLIMITED}.
     */
    public int limitFor(Player player) {
        return PermissionLimit.resolve(player, PHOTO_LIMIT_PERMISSION,
                plugin.config().maxPhotosPerCamera());
    }

    /**
     * Whether this camera has no room for another photo.
     *
     * <p>The count is per camera and includes photos that hang nowhere: a photo exists
     * whether or not it is on a wall, and the limit is on how many a camera keeps, not
     * on how much wall they cover.</p>
     */
    public boolean atLimit(Player player, Camera camera) {
        return !PermissionLimit.allows(limitFor(player),
                countFor(player.getUniqueId(), camera.name()));
    }

    /**
     * How many photos were shot with a given camera.
     */
    public int countFor(UUID owner, String cameraName) {
        var count = 0;
        for (var photo : photos.values())
            if (photo.owner().equals(owner) && photo.cameraName().equalsIgnoreCase(cameraName))
                count++;
        return count;
    }

    /**
     * Finds a photo by its full id, however it was reached.
     */
    public Optional<Photo> byId(UUID id) {
        return Optional.ofNullable(photos.get(id));
    }

    /**
     * Finds one of the owner's photos from what a player typed.
     *
     * <p>Three spellings, tried in order: {@code camera/photo}, the photo's bare name,
     * and the short id. Ids came first historically and still work, but nobody reads
     * {@code 3f9a1c04} off a list and types it by choice.</p>
     */
    public Optional<Photo> findByReference(UUID owner, String raw) {
        if (raw == null || raw.isBlank())
            return Optional.empty();

        var ref = raw.trim();
        var slash = ref.indexOf('/');
        if (slash > 0) {
            var camera = ref.substring(0, slash).trim();
            var name = ref.substring(slash + 1).trim();
            return photos.values().stream()
                    .filter(p -> p.owner().equals(owner)
                                 && p.cameraName().equalsIgnoreCase(camera)
                                 && p.name().equalsIgnoreCase(name))
                    .findFirst();
        }

        var byName = photos.values().stream()
                .filter(p -> p.owner().equals(owner) && p.name().equalsIgnoreCase(ref))
                .findFirst();
        return byName.isPresent() ? byName : findByShortId(owner, ref);
    }

    /**
     * The same, for the admin commands that reach any owner's photos. An unqualified
     * name is only accepted when exactly one photo answers to it; across owners the
     * names are no longer unique, and picking one of several would export a stranger's
     * photo without saying so.
     */
    public Optional<Photo> findByReference(String raw) {
        if (raw == null || raw.isBlank())
            return Optional.empty();

        var ref = raw.trim();
        var slash = ref.indexOf('/');
        var matches = slash > 0
                ? photos.values().stream()
                .filter(p -> p.cameraName().equalsIgnoreCase(ref.substring(0, slash).trim())
                             && p.name().equalsIgnoreCase(ref.substring(slash + 1).trim()))
                .toList()
                : photos.values().stream()
                .filter(p -> p.name().equalsIgnoreCase(ref))
                .toList();

        if (matches.size() == 1)
            return Optional.of(matches.getFirst());

        return matches.isEmpty() ? findByShortId(ref) : Optional.empty();
    }

    /**
     * Finds an owner's photo by its short id.
     */
    public Optional<Photo> findByShortId(UUID owner, String shortId) {
        return photos.values().stream()
                .filter(p -> p.owner().equals(owner) && p.shortId().equalsIgnoreCase(shortId))
                .findFirst();
    }

    /**
     * Finds any photo by its short id, whoever owns it; for admin commands.
     */
    public Optional<Photo> findByShortId(String shortId) {
        return photos.values().stream()
                .filter(p -> p.shortId().equalsIgnoreCase(shortId))
                .findFirst();
    }

    /**
     * Finds the photo an item frame belongs to.
     */
    public Optional<Photo> findByFrame(UUID frameId) {
        return photos.values().stream()
                .filter(p -> p.isPlaced() && p.placement().frameIds().contains(frameId))
                .findFirst();
    }

    public Collection<Photo> all() {
        return photos.values();
    }
}
