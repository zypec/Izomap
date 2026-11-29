package dev.zypec.izomap.camera;

import dev.zypec.izomap.render.AspectRatio;
import dev.zypec.izomap.render.CaptureProgress;
import dev.zypec.izomap.render.ColorFilter;
import dev.zypec.izomap.render.PhotoStyle;
import dev.zypec.izomap.render.SceneDepth;
import dev.zypec.izomap.render.SkyOption;
import org.bukkit.Location;

import java.util.UUID;

/**
 * State of a single camera.
 *
 * <p>A camera exists in the world as two entities: a display model and an
 * {@code Interaction} entity for clicks. This class only holds state; entity work
 * belongs to {@link CameraManager}.</p>
 */
public final class Camera {

    /** Widest shot: 50x the frame height. */
    public static final float MIN_ZOOM = 0.02f;
    /** Closest shot: 1/16 of the frame height. */
    public static final float MAX_ZOOM = 16.0f;

    /** No preview map has been created for this camera yet. */
    public static final int NO_PREVIEW_MAP = -1;

    private final UUID id;
    private final UUID owner;
    private String name;

    /** World location the entities sit at. */
    private Location anchor;

    private UUID displayEntityId;
    private UUID interactionEntityId;

    /** Info hologram floating above the model, or {@code null} when it has none. */
    private UUID hologramEntityId;

    /** View angles the photo direction is derived from. */
    private float camYaw;
    private float camPitch;
    private float zoom;

    private AspectRatio aspectRatio;
    private ColorFilter colorFilter;
    private PhotoStyle style;
    private SkyOption sky;
    /** Whether the sun, the moon and the stars are drawn into that sky. */
    private boolean skyBodies;
    private boolean placedFromItem;

    private boolean thirdsGuide;
    /** The layout a photo is taken at, as its label ("4x2"), or null for the ratio's first. */
    private String layout;
    /** The height of the plane the frame is drawn on, or NaN to read the ground under it. */
    private double aimY = Double.NaN;

    /**
     * Depth of field. Off until the player asks for it, and then a distance in blocks
     * from the camera plane; {@code 0} means it has never been set and the capture
     * screen should offer the ground the frame is aimed at instead.
     */
    private boolean focusEnabled;
    private float focusDistance;

    /**
     * Distance fog, kept on the camera like focus: whether it is on, and the depths in
     * blocks where it begins and where it is full.
     */
    private boolean fogEnabled;
    private boolean textures;
    private float fogStart;
    private float fogEnd;
    /**
     * How far the last preview saw, for the fog hint. Runtime only; written by the render
     * pool, read on the main thread.
     */
    private transient volatile SceneDepth sceneDepth;

    /**
     * Where the sun stands for this camera's shots: the direction its light comes from
     * and its height, in degrees. It casts the shadows and is the sun drawn in the sky,
     * so it is part of the picture and belongs to the camera rather than the server.
     */
    private float sunYaw;
    private float sunPitch;

    /** Id of the reused preview map, or {@link #NO_PREVIEW_MAP}. */
    private int previewMapId = NO_PREVIEW_MAP;

    /** Not persisted: which property the owner is currently adjusting. */
    private transient EditProperty editProperty = EditProperty.YAW;
    /**
     * How far the capture running on this camera has come, or {@code null} when none
     * is. Runtime only: a shutter that was open when the server stopped is not open
     * when it starts again.
     */
    private transient CaptureProgress captureProgress;

    public static final float MIN_SUN_PITCH = 1.0f;
    public static final float MAX_SUN_PITCH = 89.0f;

    public Camera(UUID id, UUID owner, String name, Location anchor) {
        this.id = id;
        this.owner = owner;
        this.name = name;
        this.anchor = anchor;
        this.camYaw = anchor.getYaw();
        this.camPitch = anchor.getPitch();
        this.zoom = 1.0f;
        this.aspectRatio = AspectRatio.RATIO_1_1;
        this.colorFilter = ColorFilter.ORIGINAL;
        this.style = PhotoStyle.SHARP;
        this.sky = SkyOption.NONE;
        this.thirdsGuide = false;
    }

    public UUID id() {
        return id;
    }

    public UUID owner() {
        return owner;
    }

    public String name() {
        return name;
    }

    public void name(String name) {
        this.name = name;
    }

    public Location anchor() {
        return anchor.clone();
    }

    public void anchor(Location anchor) {
        this.anchor = anchor.clone();
    }

    public UUID displayEntityId() {
        return displayEntityId;
    }

    public void displayEntityId(UUID displayEntityId) {
        this.displayEntityId = displayEntityId;
    }

    public UUID interactionEntityId() {
        return interactionEntityId;
    }

    public void interactionEntityId(UUID interactionEntityId) {
        this.interactionEntityId = interactionEntityId;
    }

    public UUID hologramEntityId() {
        return hologramEntityId;
    }

    public void hologramEntityId(UUID hologramEntityId) {
        this.hologramEntityId = hologramEntityId;
    }

    public float camYaw() {
        return camYaw;
    }

    public void camYaw(float camYaw) {
        this.camYaw = normalizeYaw(camYaw);
    }

    public float camPitch() {
        return camPitch;
    }

    public void camPitch(float camPitch) {
        this.camPitch = Math.clamp(camPitch, -90.0f, 90.0f);
    }

    /**
     * Zoom multiplier: the frame covers {@code photo.frame-height / zoom} blocks.
     * Unrelated to the model's visual size, which is {@code camera.model-scale}.
     */
    public float zoom() {
        return zoom;
    }

    public void zoom(float zoom) {
        this.zoom = Math.clamp(zoom, MIN_ZOOM, MAX_ZOOM);
    }

    public AspectRatio aspectRatio() {
        return aspectRatio;
    }

    public void aspectRatio(AspectRatio aspectRatio) {
        this.aspectRatio = aspectRatio;
    }

    /**
     * Held as a resolved filter rather than an id, so the render path never looks one up.
     */
    public ColorFilter colorFilter() {
        return colorFilter;
    }

    public PhotoStyle style() {
        return style;
    }

    public void style(PhotoStyle style) {
        this.style = style;
    }

    public SkyOption sky() {
        return sky;
    }

    public void sky(SkyOption sky) {
        this.sky = sky;
    }

    /**
     * Whether the sky this camera shoots against carries the sun, the moon and the
     * stars. Off on a transparent sky, which has nothing to carry them.
     */
    public boolean skyBodies() {
        return skyBodies && sky.draws();
    }

    public void skyBodies(boolean skyBodies) {
        this.skyBodies = skyBodies;
    }

    /**
     * Whether this camera was put down with a camera item, and therefore has one to
     * give back when it is picked up. Cameras made by command have none.
     */
    public boolean placedFromItem() {
        return placedFromItem;
    }

    public void placedFromItem(boolean placedFromItem) {
        this.placedFromItem = placedFromItem;
    }

    public void colorFilter(ColorFilter colorFilter) {
        this.colorFilter = colorFilter;
    }

    /**
     * Rule-of-thirds guide. Drawn on the live preview only, never on a capture.
     */
    /**
     * The height of the plane the frame is drawn on and aimed at, set where the camera was
     * last aimed at a spot (the web editor's frame). NaN reads the ground under the frame's
     * middle instead, which on roofs and slopes moves as the camera does.
     */
    public double aimY() {
        return aimY;
    }

    public void aimY(double aimY) {
        this.aimY = aimY;
    }

    /** The layout chosen for this camera's photos, as its label, or null for none chosen. */
    public String layout() {
        return layout;
    }

    public void layout(String layout) {
        this.layout = layout;
    }

    public boolean thirdsGuide() {
        return thirdsGuide;
    }

    public void thirdsGuide(boolean thirdsGuide) {
        this.thirdsGuide = thirdsGuide;
    }

    /**
     * Whether this camera blurs what is not at {@link #focusDistance()}. Unlike the
     * thirds guide, this one is part of the picture and goes into every capture.
     */
    public boolean focusEnabled() {
        return focusEnabled;
    }

    public void focusEnabled(boolean focusEnabled) {
        this.focusEnabled = focusEnabled;
    }

    /**
     * Distance from the camera plane that stays sharp, in blocks. {@code 0} is "not
     * chosen yet", not "focus on the lens".
     */
    public float focusDistance() {
        return focusDistance;
    }

    public void focusDistance(float focusDistance) {
        this.focusDistance = Math.max(0.0f, focusDistance);
    }

    public boolean fogEnabled() {
        return fogEnabled;
    }

    /**
     * Whether photos paint blocks with their textures, where the server has them.
     */
    public boolean textures() {
        return textures;
    }

    public void textures(boolean textures) {
        this.textures = textures;
    }

    public void fogEnabled(boolean fogEnabled) {
        this.fogEnabled = fogEnabled;
    }

    public float fogStart() {
        return fogStart;
    }

    public float fogEnd() {
        return fogEnd;
    }

    /**
     * Sets both ends at once, keeping the end past the start so the fade has room.
     */
    public void fogRange(float start, float end) {
        this.fogStart = Math.max(0.0f, start);
        this.fogEnd = Math.max(this.fogStart + 1.0f, end);
    }

    public SceneDepth sceneDepth() {
        return sceneDepth;
    }

    public void sceneDepth(SceneDepth sceneDepth) {
        this.sceneDepth = sceneDepth;
    }

    public float sunYaw() {
        return sunYaw;
    }

    public void sunYaw(float sunYaw) {
        var yaw = sunYaw % 360.0f;
        this.sunYaw = yaw < 0.0f ? yaw + 360.0f : yaw;
    }

    public float sunPitch() {
        return sunPitch;
    }

    /**
     * Kept above the horizon and short of straight up: a sun at 0 lights nothing from
     * above, and at 90 the shadow ray has no direction to fall in.
     */
    public void sunPitch(float sunPitch) {
        this.sunPitch = Math.max(MIN_SUN_PITCH, Math.min(MAX_SUN_PITCH, sunPitch));
    }

    /**
     * Map the live preview is drawn on, reused for the camera's whole life. Every
     * session creating its own would spend a map id per open and close.
     */
    public int previewMapId() {
        return previewMapId;
    }

    public void previewMapId(int previewMapId) {
        this.previewMapId = previewMapId;
    }

    public boolean capturing() {
        return captureProgress != null;
    }

    public CaptureProgress captureProgress() {
        return captureProgress;
    }

    public void captureProgress(CaptureProgress captureProgress) {
        this.captureProgress = captureProgress;
    }

    public EditProperty editProperty() {
        return editProperty;
    }

    public void editProperty(EditProperty editProperty) {
        this.editProperty = editProperty;
    }

    private static float normalizeYaw(float yaw) {
        var y = yaw % 360.0f;
        if (y >= 180.0f) {
            y -= 360.0f;
        } else if (y < -180.0f) {
            y += 360.0f;
        }
        return y;
    }
}
