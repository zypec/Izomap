package dev.zypec.izomap.ui;

import dev.zypec.izomap.Izomap;
import dev.zypec.izomap.camera.Camera;
import dev.zypec.izomap.camera.CameraManager;
import dev.zypec.izomap.config.Permissions;
import dev.zypec.izomap.map.GridLayouts;
import dev.zypec.izomap.map.Photo;
import dev.zypec.izomap.map.PhotoManager;
import dev.zypec.izomap.render.AspectRatio;
import dev.zypec.izomap.render.ColorFilter;
import dev.zypec.izomap.render.PhotoStyle;
import dev.zypec.izomap.render.SceneDepth;
import dev.zypec.izomap.render.SkyOption;
import dev.zypec.izomap.util.Format;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Paper Dialog API screens for taking photos and managing them.
 *
 * <p>Two screens. The <b>capture</b> one sets up the shot: a name, color filter, photo
 * style, sky and grid, with aspect ratio as a button that reopens the dialog so the grid options
 * follow it. Confirming only <i>takes</i> the photo. Zoom is not among them — it is
 * adjusted by clicking the camera, where the preview shows the result, and a second
 * way to set it here only wrote that value back over the one being looked at.</p>
 *
 * <p>The <b>list</b> screen is what the photo goes into, one row per photo:
 * rename, hang or take down, delete, retake. Hanging leaves the dialog and hands over
 * to the ghost preview, so the player picks the spot themselves.</p>
 */
public final class CameraDialogs {

    private static final String INPUT_NAME = "photo_name";
    private static final String INPUT_RENAME = "new_name";
    private static final String INPUT_FOCUS = "focus";
    private static final String INPUT_SUN_YAW = "sun_yaw";
    private static final String INPUT_SUN_PITCH = "sun_pitch";
    private static final String INPUT_FOG_START = "fog_start";
    private static final String INPUT_FOG_END = "fog_end";

    /**
     * How the focus slider prints itself: the label, then the value. Minecraft fills the
     * two {@code %s} itself, so this is a format and not a message.
     */
    private static final String FOCUS_FORMAT = "%s: %s";
    private static final String ANGLE_FORMAT = "%s: %s°";

    /**
     * Degrees per notch of the sun's direction slider: finer than this moves a shadow by
     * less than a block on anything the frame can hold.
     */
    private static final float SUN_YAW_STEP = 5.0f;

    /**
     * How far off the camera's own direction the side-light suggestion puts the sun.
     */
    private static final float SIDE_LIGHT = 60.0f;

    /**
     * The side-light suggestion's height: low enough for shadows a block or two long.
     */
    private static final float SIDE_LIGHT_HEIGHT = 35.0f;

    /**
     * Buttons per row on the capture screen: the ratios, the three look settings and
     * the three actions each come to three, so the grid reads as rows of like things.
     */
    private static final int COLUMNS = 3;

    /**
     * A row is four buttons wide, so the list flows one photo per row.
     */
    private static final int LIST_COLUMNS = 4;

    /**
     * Beyond this the dialog turns into a wall of buttons; the rest are reachable by
     * name through the commands.
     */
    private static final int MAX_LIST_ROWS = 10;

    private final Izomap plugin;
    private final CameraManager cameraManager;
    private final PhotoManager photoManager;

    public CameraDialogs(Izomap plugin, CameraManager cameraManager, PhotoManager photoManager) {
        this.plugin = plugin;
        this.cameraManager = cameraManager;
        this.photoManager = photoManager;
    }

    // --- capture screen ---

    public void openCaptureDialog(Player player, Camera camera) {
        openCaptureDialog(player, camera, camera.name());
    }

    private void openCaptureDialog(Player player, Camera camera, String initialName) {
        var width = plugin.config().dialogBodyWidth();
        List<DialogInput> inputs = new ArrayList<>();
        inputs.add(DialogInput.text(INPUT_NAME, plugin.messages().get("dialog.name-label"))
                .initial(initialName).width(width).build());
        Dialog dialog = Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(plugin.messages().get("dialog.title"))
                        .body(List.of(DialogBody.plainMessage(infoLine(camera), width)))
                        .inputs(inputs)
                        .build())
                .type(DialogType.multiAction(captureButtons(player, camera), cancelButton(), COLUMNS)));

        player.showDialog(dialog);
    }

    /**
     * The focus slider, in blocks from the camera.
     *
     * <p>Its far end is this camera's own ray distance rather than a fixed number, so
     * every part of the slider points at something the photo can actually contain: on a
     * zoomed-in shot the whole travel covers a few dozen blocks, and dragging it moves
     * the focus a block at a time instead of skipping over the subject.</p>
     *
     * <p>The value only reaches the server when a button is pressed — the dialog has no
     * live channel — so the focus moves on the next click, together with everything else
     * on the form.</p>
     */
    private DialogInput focusInput(Camera camera, int width) {
        var range = plugin.render().focusRange(camera);
        var initial = camera.focusDistance() > 0.0f ? camera.focusDistance() : range.suggested();
        return DialogInput.numberRange(INPUT_FOCUS, plugin.messages().get("dialog.focus-label"),
                        1.0f, (float) Math.ceil(range.limit()))
                .width(width)
                .labelFormat(FOCUS_FORMAT)
                .initial((float) Math.min(initial, range.limit()))
                .step(1.0f)
                .build();
    }

    /**
     * The capture screen's buttons, in the order the three-column grid lays them out:
     * the aspect ratios, then what the shot looks like, then what to do with it, and
     * the two that undo a camera last.
     */
    private List<ActionButton> captureButtons(Player viewer, Camera camera) {
        List<ActionButton> buttons = new ArrayList<>();
        // The ratio and the layout are one question, how the photo is cut, asked on a
        // screen of their own: the ratios and the layouts of the one chosen.
        var layout = GridLayouts.chosenFor(viewer, camera, plugin.config().maxMapTiles());
        buttons.add(button("frame-button", plugin.messages().get("dialog.frame-button",
                        Placeholder.unparsed("ratio", camera.aspectRatio().label()),
                        Placeholder.unparsed("grid", layout.label())),
                (view, audience) -> applyAndOpen(view, audience, camera,
                        (player, name) -> openFrameDialog(player, camera, name))));

        // Cycled rather than picked from a list: each is a handful of values, and a
        // button can show the one in force while a closed dropdown cannot.
        var filters = choices(plugin.filters().all(), camera.colorFilter(),
                filter -> Permissions.filter(viewer, filter));
        if (filters.size() > 1) {
            buttons.add(cycleButton(camera, "dialog.filter-button", "filter.",
                    camera.colorFilter().id(),
                    target -> target.colorFilter(after(filters, target.colorFilter()))));
        }

        var styles = choices(List.of(PhotoStyle.values()), camera.style(),
                style -> Permissions.style(viewer, style));
        if (styles.size() > 1) {
            buttons.add(cycleButton(camera, "dialog.style-button", "style.",
                    camera.style().name(),
                    target -> target.style(after(styles, target.style()))));
        }

        // Only where the server has textures loaded: a switch that changes nothing is noise.
        // Kept for a camera that has it on, as the cycled settings are, so it can be taken off.
        if (plugin.render().texturesAvailable() && (Permissions.textures(viewer) || camera.textures())) {
            buttons.add(button("textures-button", plugin.messages().get(
                            camera.textures() ? "dialog.textures-button-active" : "dialog.textures-button"),
                    (view, audience) -> applyAndReopen(view, audience, camera,
                            target -> target.textures(!target.textures()))));
        }

        // The one setting with a screen of its own: it is two questions now (which sky,
        // and what is in it), and a button that cycles cannot ask two.
        if (skyChoices(viewer, camera).size() > 1 || maySeeBodies(viewer, camera) || sunShows(camera)
            || maySeeFog(viewer, camera)) {
            buttons.add(button("sky-button", plugin.messages().get("dialog.sky-button",
                            Placeholder.component("value", plugin.messages().getOr(
                                    "sky." + camera.sky().name(), camera.sky().name()))),
                    (view, audience) -> applyAndOpen(view, audience, camera,
                            (player, name) -> openSkyDialog(player, camera, name))));
        }

        // Shown to a camera that already has it on even without the permission, for the
        // same reason the cycled settings are: an effect nobody can see is an effect
        // nobody can take off, and every capture would keep paying for it.
        if (Permissions.focus(viewer) || camera.focusEnabled()) {
            buttons.add(button("focus-button", plugin.messages().get(
                            camera.focusEnabled() ? "dialog.focus-button-active" : "dialog.focus-button"),
                    (view, audience) -> applyAndOpen(view, audience, camera,
                            (player, name) -> openFocusDialog(player, camera, name))));
        }

        buttons.add(button("thirds-button", plugin.messages().get(
                        camera.thirdsGuide() ? "dialog.thirds-button-active" : "dialog.thirds-button"),
                (view, audience) -> applyAndReopen(view, audience, camera,
                        target -> target.thirdsGuide(!target.thirdsGuide()))));
        // Counted the way the list it opens is filled, so the two never disagree: an
        // admin shooting somebody else's camera owns the photos they take with it.
        buttons.add(button("photos-button", plugin.messages().get("dialog.photos-button",
                        Placeholder.unparsed("count", String.valueOf(
                                photoManager.takenWith(viewer.getUniqueId(), camera.name()).size()))),
                (view, audience) -> applyAndRun(view, audience, camera, player -> openPhotoList(player, camera))));

        // A full camera keeps the button, so the row does not reshuffle, but says what
        // it would do instead of doing it.
        var full = photoManager.atLimit(viewer, camera);
        buttons.add(button(full ? "capture-full" : "capture", plugin.messages().get(full ? "dialog.capture-full" : "dialog.capture",
                        Placeholder.unparsed("limit", String.valueOf(photoManager.limitFor(viewer)))),
                (view, audience) -> onCapture(view, audience, camera)));

        if (Permissions.edit(viewer, camera))
            buttons.add(button("pickup-button", plugin.messages().get("dialog.pickup-button"),
                    (view, audience) -> applyAndRun(view, audience, camera,
                            player -> openPickupDialog(player, camera))));
        buttons.add(button("reset-button", plugin.messages().get("dialog.reset-button"),
                (view, audience) -> applyAndRun(view, audience, camera,
                        player -> resetAiming(player, camera))));
        return buttons;
    }

    /**
     * Turns depth of field on or off, giving it somewhere to focus the first time.
     *
     * <p>A camera switched on with no distance yet would put its focus plane at the lens
     * and blur the entire photo, which reads as a broken render rather than an effect it
     * has to be told about. It starts on the ground the frame is aimed at instead — the
     * subject, on nearly every shot — and the slider takes it from there. Main thread
     * only: the suggestion reads the world.</p>
     */
    private void toggleFocus(Camera camera) {
        var enabled = !camera.focusEnabled();
        camera.focusEnabled(enabled);
        if (enabled && camera.focusDistance() <= 0.0f) {
            // What the middle of the frame is aimed at, when the preview has seen it.
            var scene = camera.sceneDepth();
            camera.focusDistance(scene != null && scene.center() > 0.0
                    ? (float) scene.center()
                    : (float) plugin.render().focusRange(camera).suggested());
        }
    }

    // --- focus screen ---

    /**
     * Depth of field: the switch, the distance, and what the frame offers to focus on.
     *
     * <p>Its own screen, like the sky's: the slider needs a line beside it saying what
     * its numbers mean in this frame, and that line is read off the camera's last
     * preview, which records how far every pixel is. It names what the middle of the
     * frame is aimed at (the subject, on nearly every shot), the nearest ground and where
     * most of it lies, and offers each as a button. Only shown with the effect on: a
     * slider that moves nothing is a question asked too early.</p>
     */
    private void openFocusDialog(Player player, Camera camera, String photoName) {
        var width = plugin.config().dialogBodyWidth();
        List<DialogBody> body = new ArrayList<>();
        List<DialogInput> inputs = new ArrayList<>();
        List<ActionButton> buttons = new ArrayList<>();
        var scene = camera.sceneDepth();

        buttons.add(button("focus-button", plugin.messages().get(
                        camera.focusEnabled() ? "dialog.focus-button-active" : "dialog.focus-button"),
                (view, audience) -> onFocusScreen(view, audience, camera, this::toggleFocus,
                        p -> openFocusDialog(p, camera, photoName))));

        if (camera.focusEnabled()) {
            var limit = (float) Math.ceil(plugin.render().focusRange(camera).limit());
            body.add(DialogBody.plainMessage(focusHint(scene), width));
            inputs.add(focusInput(camera, width));
            if (scene != null) {
                if (scene.center() > 0.0)
                    buttons.add(focusSuggestion("dialog.focus-suggest-center", scene.center(), limit,
                            camera, photoName));
                buttons.add(focusSuggestion("dialog.focus-suggest-near", scene.near(), limit, camera, photoName));
                buttons.add(focusSuggestion("dialog.focus-suggest-median", scene.median(), limit, camera, photoName));
            }
        } else {
            body.add(DialogBody.plainMessage(plugin.messages().get("dialog.focus-body-off"), width));
        }
        buttons.add(button("focus-confirm", plugin.messages().get("dialog.focus-confirm"),
                (view, audience) -> onFocusScreen(view, audience, camera, target -> {
                }, p -> openCaptureDialog(p, camera, photoName))));

        Dialog dialog = Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(plugin.messages().get("dialog.focus-title"))
                        .body(body)
                        .inputs(inputs)
                        .build())
                .type(DialogType.multiAction(buttons, cancelButton(), COLUMNS)));
        player.showDialog(dialog);
    }

    private ActionButton focusSuggestion(String key, double distance, float limit, Camera camera, String photoName) {
        var blocks = (int) Math.max(1, Math.min(Math.round(distance), limit));
        return button(key.substring("dialog.".length()), plugin.messages().get(key, Placeholder.unparsed("blocks", String.valueOf(blocks))),
                (view, audience) -> onFocusScreen(view, audience, camera, target -> target.focusDistance(blocks),
                        p -> openFocusDialog(p, camera, photoName)));
    }

    /**
     * What the frame's depths say about where to focus.
     */
    private Component focusHint(SceneDepth scene) {
        if (scene == null)
            return plugin.messages().get("dialog.focus-hint-none");

        var near = Placeholder.unparsed("near", String.valueOf(Math.round(scene.near())));
        var median = Placeholder.unparsed("median", String.valueOf(Math.round(scene.median())));
        var far = Placeholder.unparsed("far", String.valueOf(Math.round(scene.far())));
        if (scene.center() <= 0.0)
            return plugin.messages().get("dialog.focus-hint-sky", near, median, far);
        return plugin.messages().get("dialog.focus-hint", near, median, far,
                Placeholder.unparsed("center", String.valueOf(Math.round(scene.center()))));
    }

    /**
     * A focus screen button: the slider travels with every press, then the button's own
     * change.
     */
    private void onFocusScreen(DialogResponseView view, Audience audience, Camera camera,
                               Consumer<Camera> change, Consumer<Player> then) {
        Float focus = view.getFloat(INPUT_FOCUS);
        onPlayer(audience, p -> {
            apply(p, camera, target -> {
                if (focus != null)
                    target.focusDistance(focus);
                change.accept(target);
            });
            then.accept(p);
        });
    }

    // --- sky screen ---

    /**
     * The skies this player may shoot against, the camera's own always among them.
     */
    private List<SkyOption> skyChoices(Player viewer, Camera camera) {
        return choices(List.of(SkyOption.values()), camera.sky(), sky -> Permissions.sky(viewer, sky));
    }

    /**
     * Whether the bodies switch belongs on this player's screen. A camera that already
     * has them on keeps it either way, for the same reason the settings do: an effect
     * nobody can see is an effect nobody can turn off.
     */
    private static boolean maySeeBodies(Player viewer, Camera camera) {
        return Permissions.skyBodies(viewer) || camera.skyBodies();
    }

    /**
     * Which sky, and what is in it.
     *
     * <p>Its own screen rather than another button on the capture one: the six skies
     * read better listed than cycled, and the bodies are a second question about the
     * same thing. Picking a sky goes back to the capture screen, since that is the
     * answer; toggling the bodies stays here, where the state is visible.</p>
     *
     * @param photoName what the capture screen's name field held, so leaving and coming
     *                  back does not throw away a typed name
     */
    private void openSkyDialog(Player player, Camera camera, String photoName) {
        List<ActionButton> buttons = new ArrayList<>();
        for (SkyOption option : skyChoices(player, camera)) {
            var current = option == camera.sky();
            buttons.add(button("sky-option", plugin.messages().get(
                            current ? "dialog.sky-option-active" : "dialog.sky-option",
                            Placeholder.component("value", plugin.messages().getOr(
                                    "sky." + option.name(), option.name()))),
                    (view, audience) -> onSkyScreen(view, audience, camera, target -> target.sky(option),
                            p -> openCaptureDialog(p, camera, photoName))));
        }

        // Nothing to carry the bodies on a transparent sky, so the switch is not offered
        // there; the body line says why.
        if (camera.sky().draws() && maySeeBodies(player, camera)) {
            buttons.add(button("sky-bodies", plugin.messages().get(camera.skyBodies()
                            ? "dialog.sky-bodies-active" : "dialog.sky-bodies"),
                    (view, audience) -> onSkyScreen(view, audience, camera,
                            target -> target.skyBodies(!target.skyBodies()),
                            p -> openSkyDialog(p, camera, photoName))));
        }
        if (maySeeFog(player, camera)) {
            buttons.add(button("fog-button", plugin.messages().get(camera.fogEnabled()
                            ? "dialog.fog-button-active" : "dialog.fog-button"),
                    (view, audience) -> onSkyScreen(view, audience, camera,
                            target -> target.fogEnabled(!target.fogEnabled()),
                            p -> openSkyDialog(p, camera, photoName))));
        }
        var scene = camera.sceneDepth();
        var fogLimit = (float) Math.ceil(plugin.render().focusRange(camera).limit());
        if (camera.fogEnabled() && scene != null && scene.deep()) {
            buttons.add(button("fog-suggest", plugin.messages().get("dialog.fog-suggest",
                            Placeholder.unparsed("start", String.valueOf(scene.suggestedStart())),
                            Placeholder.unparsed("end", String.valueOf(
                                    (int) Math.min(scene.suggestedEnd(), fogLimit)))),
                    (view, audience) -> onSkyScreen(view, audience, camera,
                            target -> target.fogRange(scene.suggestedStart(),
                                    Math.min(scene.suggestedEnd(), fogLimit)),
                            p -> openSkyDialog(p, camera, photoName))));
        }
        if (sunShows(camera)) {
            if (plugin.config().shading().sunShadow()) {
                buttons.add(button("sun-suggest-side", plugin.messages().get("dialog.sun-suggest-side"),
                        (view, audience) -> onSkyScreen(view, audience, camera, target -> {
                            target.sunYaw(target.camYaw() + SIDE_LIGHT);
                            target.sunPitch(SIDE_LIGHT_HEIGHT);
                        }, p -> openSkyDialog(p, camera, photoName))));
            }
            if (camera.skyBodies()) {
                buttons.add(button("sun-suggest-frame", plugin.messages().get("dialog.sun-suggest-frame"),
                        (view, audience) -> onSkyScreen(view, audience, camera, target -> {
                            target.sunYaw(target.camYaw() + 180.0f);
                            target.sunPitch(inFrameHeight(target));
                        }, p -> openSkyDialog(p, camera, photoName))));
            }
        }
        buttons.add(button("sky-confirm", plugin.messages().get("dialog.sky-confirm"),
                (view, audience) -> onSkyScreen(view, audience, camera, target -> {
                }, p -> openCaptureDialog(p, camera, photoName))));

        var width = plugin.config().dialogBodyWidth();
        List<DialogBody> body = new ArrayList<>();
        body.add(DialogBody.plainMessage(plugin.messages().get(
                camera.sky().draws() ? "dialog.sky-body" : "dialog.sky-body-none"), width));
        List<DialogInput> inputs = new ArrayList<>();
        if (sunShows(camera)) {
            body.add(DialogBody.plainMessage(sunHint(camera), width));
            inputs.add(DialogInput.numberRange(INPUT_SUN_YAW, plugin.messages().get("dialog.sun-yaw-label"),
                            0.0f, 360.0f - SUN_YAW_STEP)
                    .width(width)
                    .labelFormat(ANGLE_FORMAT)
                    .initial(Math.round(camera.sunYaw() / SUN_YAW_STEP) * SUN_YAW_STEP % 360.0f)
                    .step(SUN_YAW_STEP)
                    .build());
            inputs.add(DialogInput.numberRange(INPUT_SUN_PITCH, plugin.messages().get("dialog.sun-pitch-label"),
                            Camera.MIN_SUN_PITCH, Camera.MAX_SUN_PITCH)
                    .width(width)
                    .labelFormat(ANGLE_FORMAT)
                    .initial((float) Math.round(camera.sunPitch()))
                    .step(1.0f)
                    .build());
        }

        if (camera.fogEnabled()) {
            body.add(DialogBody.plainMessage(fogHint(camera, scene), width));
            var step = fogLimit > 512.0f ? 4.0f : 1.0f;
            inputs.add(DialogInput.numberRange(INPUT_FOG_START, plugin.messages().get("dialog.fog-start-label"),
                            0.0f, fogLimit)
                    .width(width)
                    .labelFormat(FOCUS_FORMAT)
                    .initial(Math.min(Math.round(camera.fogStart() / step) * step, fogLimit))
                    .step(step)
                    .build());
            inputs.add(DialogInput.numberRange(INPUT_FOG_END, plugin.messages().get("dialog.fog-end-label"),
                            step, fogLimit)
                    .width(width)
                    .labelFormat(FOCUS_FORMAT)
                    .initial(Math.max(step, Math.min(Math.round(camera.fogEnd() / step) * step, fogLimit)))
                    .step(step)
                    .build());
        }

        Dialog dialog = Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(plugin.messages().get("dialog.sky-title"))
                        .body(body)
                        .inputs(inputs)
                        .build())
                .type(DialogType.multiAction(buttons, cancelButton(), COLUMNS)));

        player.showDialog(dialog);
    }

    /**
     * Where the sun stands relative to the camera, and what that does to the shot.
     *
     * <p>The sun's yaw is the way its light travels, so the same yaw as the camera puts
     * it behind the lens: faces turned to the viewer are lit and every shadow falls
     * behind what casts it, out of sight. Opposite, the scene is backlit. Across the
     * view, shadows fall over the ground beside things, which is where a photo shows
     * them best; the side-light suggestion turns it {@link #SIDE_LIGHT} degrees off the
     * camera, at {@link #SIDE_LIGHT_HEIGHT} degrees, for shadows long enough to read.</p>
     */
    private Component sunHint(Camera camera) {
        var relative = Math.abs(((camera.sunYaw() - camera.camYaw()) % 360.0f + 540.0f) % 360.0f - 180.0f);
        var where = relative < 45.0f ? "behind" : relative > 135.0f ? "front" : "side";
        var height = camera.sunPitch() < 25.0f ? "low" : camera.sunPitch() > 60.0f ? "high" : "mid";
        return plugin.messages().get("dialog.sun-hint",
                Placeholder.component("where", plugin.messages().get("dialog.sun-where." + where)),
                Placeholder.component("height", plugin.messages().get("dialog.sun-height." + height)));
    }

    /**
     * How high the sun should stand to be drawn in the upper part of this camera's frame:
     * the frame spans the hemisphere around the view, so a sun about 30 degrees above
     * the view axis sits halfway up.
     */
    private static float inFrameHeight(Camera camera) {
        return Math.max(5.0f, Math.min(60.0f, 30.0f - camera.camPitch()));
    }

    /**
     * Whether the sun's position changes anything in this camera's photo: it casts the
     * shadows when the server has them on, and it is the sun drawn in the sky. With
     * neither, sliders for it would move nothing.
     */
    private boolean sunShows(Camera camera) {
        return plugin.config().shading().sunShadow()
               || (camera.skyBodies() && plugin.config().skyBodies().sun());
    }

    /**
     * Whether the fog switch belongs on this player's screen: with the permission, or on
     * a camera that has it on already, so it can be taken off.
     */
    private static boolean maySeeFog(Player viewer, Camera camera) {
        return Permissions.fog(viewer) || camera.fogEnabled();
    }

    /**
     * What the frame's depths say about where fog should go.
     *
     * <p>Read off the last preview render, which records how far each pixel is: the
     * nearest, typical and furthest ground, and how much of the frame is sky. Fog that
     * begins at the typical ground and is full at the furthest keeps the near half clear
     * and lets the far edge melt into the sky. A camera looking down sees its ground at
     * nearly one depth, and fog would only veil it; the hint says so instead.</p>
     */
    private Component fogHint(Camera camera, SceneDepth scene) {
        if (plugin.config().fogFromSky() && !camera.sky().draws())
            return plugin.messages().get("dialog.fog-needs-sky");
        if (scene == null)
            return plugin.messages().get("dialog.fog-hint-none");

        var near = Placeholder.unparsed("near", String.valueOf(Math.round(scene.near())));
        var far = Placeholder.unparsed("far", String.valueOf(Math.round(scene.far())));
        if (!scene.deep())
            return plugin.messages().get("dialog.fog-hint-flat", near, far);

        return plugin.messages().get("dialog.fog-hint", near, far,
                Placeholder.unparsed("median", String.valueOf(Math.round(scene.median()))),
                Placeholder.unparsed("start", String.valueOf(scene.suggestedStart())),
                Placeholder.unparsed("end", String.valueOf(scene.suggestedEnd())),
                Placeholder.unparsed("sky", String.valueOf(Math.round(scene.skyShare() * 100))));
    }

    /**
     * A sky screen button: the sliders travel with every press, since the dialog only
     * sends them along with one, then the button's own change.
     */
    private void onSkyScreen(DialogResponseView view, Audience audience, Camera camera,
                             Consumer<Camera> change, Consumer<Player> then) {
        Float yaw = view.getFloat(INPUT_SUN_YAW);
        Float pitch = view.getFloat(INPUT_SUN_PITCH);
        Float fogStart = view.getFloat(INPUT_FOG_START);
        Float fogEnd = view.getFloat(INPUT_FOG_END);
        onPlayer(audience, p -> {
            apply(p, camera, target -> {
                if (yaw != null)
                    target.sunYaw(yaw);
                if (pitch != null)
                    target.sunPitch(pitch);
                if (fogStart != null && fogEnd != null)
                    target.fogRange(Math.min(fogStart, fogEnd), Math.max(fogStart, fogEnd));
                change.accept(target);
            });
            then.accept(p);
        });
    }

    /**
     * Changes a camera setting, persisting and re-rendering only if the shot moved.
     * Main thread only.
     */
    private void apply(Player player, Camera camera, Consumer<Camera> change) {
        var before = imageState(camera);
        change.accept(camera);
        applyIfChanged(player, camera, before);
    }

    // --- ratio and layout screen ---

    /**
     * How the photo is cut: the ratios the player may shoot, then the layouts of the one
     * chosen, each with its size, and Done back to the capture screen. A layout that does
     * not fit a newly chosen ratio falls back to that ratio's first.
     */
    private void openFrameDialog(Player player, Camera camera, String photoName) {
        var width = plugin.config().dialogBodyWidth();
        List<ActionButton> buttons = new ArrayList<>();
        for (AspectRatio ratio : choices(List.of(AspectRatio.values()), camera.aspectRatio(),
                allowed -> Permissions.ratio(player, allowed))) {
            var current = ratio == camera.aspectRatio();
            buttons.add(button("ratio-button", plugin.messages().get(current ? "dialog.ratio-button-active" : "dialog.ratio-button",
                            Placeholder.unparsed("ratio", ratio.label())),
                    (view, audience) -> onPlayer(audience, p -> {
                        apply(p, camera, target -> target.aspectRatio(ratio));
                        openFrameDialog(p, camera, photoName);
                    })));
        }
        var chosen = GridLayouts.chosenFor(player, camera, plugin.config().maxMapTiles());
        for (var option : GridLayouts.allowedFor(player, camera.aspectRatio(), plugin.config().maxMapTiles())) {
            var current = option.label().equals(chosen.label());
            buttons.add(button("layout-button", plugin.messages().get(current ? "dialog.layout-button-active" : "dialog.layout-button",
                            Placeholder.unparsed("grid", option.label()),
                            Placeholder.unparsed("count", String.valueOf(option.tileCount())),
                            Placeholder.unparsed("wpx", String.valueOf(option.widthPx())),
                            Placeholder.unparsed("hpx", String.valueOf(option.heightPx()))),
                    (view, audience) -> onPlayer(audience, p -> {
                        camera.layout(option.label());
                        cameraManager.persist();
                        openFrameDialog(p, camera, photoName);
                    })));
        }
        buttons.add(button("frame-confirm", plugin.messages().get("dialog.frame-confirm"),
                (view, audience) -> onPlayer(audience, p -> openCaptureDialog(p, camera, photoName))));
        Dialog dialog = Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(plugin.messages().get("dialog.layout-title"))
                        .body(List.of(DialogBody.plainMessage(plugin.messages().get("dialog.layout-body"), width)))
                        .build())
                .type(DialogType.multiAction(buttons, cancelButton(), COLUMNS)));
        player.showDialog(dialog);
    }

    /**
     * A button that shows a setting's current value and moves to the next on click.
     *
     * <p>The value's own colour comes from its display message ({@code filter.WARM} and
     * friends), so a server owner recolours a setting where they rename it.</p>
     */
    private ActionButton cycleButton(Camera camera, String labelKey, String valuePrefix,
                                     String valueName, Consumer<Camera> advance) {
        var label = plugin.messages().get(labelKey, Placeholder.component("value",
                plugin.messages().getOr(valuePrefix + valueName, valueName)));
        return button(labelKey.substring("dialog.".length()), label,
                (view, audience) -> applyAndReopen(view, audience, camera, advance));
    }

    /**
     * The values this player may cycle through, in their own order.
     *
     * <p>The camera's current value is always among them, even when the player may not
     * use it: a camera set to something expensive by somebody else would otherwise show
     * no button at all, leaving them looking at a setting they can neither see nor
     * change while the capture keeps being refused. Included, it is visible and one
     * click from being replaced — and the capture stays refused until it is.</p>
     */
    private static <T> List<T> choices(List<T> all, T current, Predicate<T> allowed) {
        List<T> choices = new ArrayList<>(all.size());
        for (var value : all) {
            if (value.equals(current) || allowed.test(value))
                choices.add(value);
        }
        return choices;
    }

    /**
     * The value after this one, wrapping at the end. A current value that is not on the
     * list — nothing here puts one there, but a reload might — moves to the first.
     */
    private static <T> T after(List<T> values, T current) {
        var index = values.indexOf(current);
        return values.get(index < 0 ? 0 : (index + 1) % values.size());
    }

    /**
     * Puts the aiming back where a new camera starts: pointing the way the player is
     * facing, at the configured pitch, unzoomed.
     *
     * <p>Only what a click adjusts is reset. The ratio, colour, style and sky are picked
     * deliberately and are one click from being changed back, so throwing them away too
     * would make this button the more destructive one. Main thread only.</p>
     */
    private void resetAiming(Player player, Camera camera) {
        camera.camYaw(player.getLocation().getYaw());
        camera.camPitch((float) plugin.config().defaultPitch());
        camera.zoom(1.0f);
        cameraManager.applyAndPersist(camera);
        plugin.preview().refresh(player, camera);
        plugin.messages().send(player, "camera.reset", Placeholder.unparsed("name", camera.name()));
        openCaptureDialog(player, camera);
    }


    // --- list screen ---

    /**
     * Lists the camera's photos, one row of actions each.
     */
    public void openPhotoList(Player player, Camera camera) {
        var photos = photoManager.takenWith(player.getUniqueId(), camera.name());
        var shown = photos.size() > MAX_LIST_ROWS ? photos.subList(0, MAX_LIST_ROWS) : photos;

        List<DialogBody> body = new ArrayList<>();
        body.add(DialogBody.plainMessage(plugin.messages().get(
                photos.isEmpty() ? "dialog.photos-empty" : "dialog.photos-body",
                Placeholder.unparsed("camera", camera.name()),
                Placeholder.unparsed("count", String.valueOf(photos.size())))));
        if (photos.size() > shown.size()) {
            body.add(DialogBody.plainMessage(plugin.messages().get("dialog.photos-truncated",
                    Placeholder.unparsed("count", String.valueOf(photos.size() - shown.size())))));
        }

        List<ActionButton> buttons = new ArrayList<>();
        if (shown.isEmpty()) {
            // A multi-action dialog needs at least one button, and "go back and shoot
            // one" is the only thing left to do here anyway.
            buttons.add(button("photos-back", plugin.messages().get("dialog.photos-back"),
                    (view, audience) -> onPlayer(audience, p -> openCaptureDialog(p, camera))));
        }
        for (var photo : shown) {
            buttons.add(button("photo-name", plugin.messages().get("dialog.photo-name",
                            Placeholder.unparsed("name", photo.name())),
                    (view, audience) -> onPhoto(audience, photo.id(),
                            (p, current) -> openRenameDialog(p, camera, current))));
            buttons.add(button(photo.isPlaced() ? "photo-unplace" : "photo-place", plugin.messages().get(
                            photo.isPlaced() ? "dialog.photo-unplace" : "dialog.photo-place"),
                    (view, audience) -> onPhoto(audience, photo.id(),
                            (p, current) -> togglePlacement(p, camera, current))));
            buttons.add(button("photo-delete", plugin.messages().get("dialog.photo-delete"),
                    (view, audience) -> onPhoto(audience, photo.id(),
                            (p, current) -> openDeleteDialog(p, camera, current))));
            buttons.add(button("photo-retake", plugin.messages().get("dialog.photo-retake"),
                    (view, audience) -> onPhoto(audience, photo.id(), (p, current) -> {
                        photoManager.retake(p, current, camera);
                        openPhotoList(p, camera);
                    })));
        }

        Dialog dialog = Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(plugin.messages().get("dialog.photos-title"))
                        .body(body)
                        .build())
                .type(DialogType.multiAction(buttons, cancelButton(), LIST_COLUMNS)));

        player.showDialog(dialog);
    }

    /**
     * Hangs an unplaced photo through the ghost preview, or takes a hanging one down.
     */
    private void togglePlacement(Player player, Camera camera, Photo photo) {
        if (photo.isPlaced()) {
            photoManager.unplace(photo);
            plugin.messages().send(player, "map.photo-taken-down",
                    Placeholder.unparsed("name", photo.name()));
            openPhotoList(player, camera);
            return;
        }
        plugin.placement().start(player, photo);
    }

    /**
     * Asks before taking a camera back, since its photos go with it.
     *
     * <p>Reached from the capture screen and from {@code /izocam pickup}; the command
     * skips it when there is nothing to lose.</p>
     */
    public void openPickupDialog(Player player, Camera camera) {
        var photos = photoManager.countFor(camera.owner(), camera.name());
        Dialog dialog = Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(plugin.messages().get("dialog.pickup-title"))
                        .body(List.of(DialogBody.plainMessage(plugin.messages().get(
                                photos > 0 ? "dialog.pickup-body" : "dialog.pickup-body-empty",
                                Placeholder.unparsed("name", camera.name()),
                                Placeholder.unparsed("count", String.valueOf(photos))))))
                        .build())
                .type(DialogType.multiAction(List.of(
                        button("pickup-confirm", plugin.messages().get("dialog.pickup-confirm"),
                                (view, audience) -> onPlayer(audience, p -> pickUp(p, camera))),
                        button(null, plugin.messages().get("dialog.pickup-cancel"),
                                (view, audience) -> onPlayer(audience,
                                        p -> openCaptureDialog(p, camera)))), cancelButton(), 2)));

        player.showDialog(dialog);
    }

    /**
     * Takes the camera back and reports what became of it. Main thread only.
     */
    public void pickUp(Player player, Camera camera) {
        // Asked again: the screen may have been opened before a permission was lost.
        if (!Permissions.edit(player, camera))
            return;
        var result = cameraManager.pickup(player, camera);
        plugin.messages().send(player,
                result.itemReturned() ? "camera.picked-up" : "camera.picked-up-no-item",
                Placeholder.unparsed("name", camera.name()),
                Placeholder.unparsed("count", String.valueOf(result.photos())));
        if (result.dropped()) {
            plugin.messages().send(player, "camera.item-dropped");
        }
    }

    private void openRenameDialog(Player player, Camera camera, Photo photo) {
        Dialog dialog = Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(plugin.messages().get("dialog.rename-title"))
                        .body(List.of(DialogBody.plainMessage(plugin.messages().get("dialog.rename-body",
                                Placeholder.unparsed("name", photo.name())))))
                        .inputs(List.of(DialogInput.text(INPUT_RENAME,
                                        plugin.messages().get("dialog.name-label"))
                                .initial(photo.name()).width(220).build()))
                        .build())
                .type(DialogType.multiAction(List.of(
                        button("rename-confirm", plugin.messages().get("dialog.rename-confirm"), (view, audience) -> {
                            var name = view.getText(INPUT_RENAME);
                            onPhoto(audience, photo.id(), (p, current) -> {
                                if (name == null || name.isBlank()) {
                                    openPhotoList(p, camera);
                                    return;
                                }
                                if (!photoManager.rename(current, name)) {
                                    plugin.messages().send(p, "map.name-taken",
                                            Placeholder.unparsed("name", name));
                                }
                                openPhotoList(p, camera);
                            });
                        })), cancelButton(), 1)));

        player.showDialog(dialog);
    }

    private void openDeleteDialog(Player player, Camera camera, Photo photo) {
        Dialog dialog = Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(plugin.messages().get("dialog.delete-title"))
                        .body(List.of(DialogBody.plainMessage(plugin.messages().get("dialog.delete-body",
                                Placeholder.unparsed("name", photo.name())))))
                        .build())
                .type(DialogType.multiAction(List.of(
                        button("delete-confirm", plugin.messages().get("dialog.delete-confirm"),
                                (view, audience) -> onPhoto(audience, photo.id(), (p, current) -> {
                                    photoManager.delete(current);
                                    plugin.messages().send(p, "map.photo-deleted",
                                            Placeholder.unparsed("name", current.name()));
                                    openPhotoList(p, camera);
                                })),
                        button(null, plugin.messages().get("dialog.delete-cancel"),
                                (view, audience) -> onPhoto(audience, photo.id(),
                                        (p, current) -> openPhotoList(p, camera)))), cancelButton(), 2)));

        player.showDialog(dialog);
    }

    // --- inputs ---


    // --- button actions; the thread is not guaranteed, so work moves to the main one ---

    /**
     * Shared flow for buttons that keep the dialog open: read the form, apply the
     * change, refresh the preview and reopen the dialog in the new state, which also
     * refreshes the grid options when the ratio changed.
     */
    private void applyAndReopen(DialogResponseView view, Audience audience, Camera camera,
                                Consumer<Camera> change) {
        applyForm(view, audience, camera, change, (player, name) ->
                openCaptureDialog(player, camera, name));
    }

    /**
     * Keeps the form's edits without reopening the capture screen, for buttons that
     * lead somewhere else.
     */
    private void applyAndRun(DialogResponseView view, Audience audience, Camera camera,
                             Consumer<Player> next) {
        applyForm(view, audience, camera, target -> {
        }, (player, name) -> next.accept(player));
    }

    /**
     * The same, for a screen that has to know what the name field held: the sky screen
     * comes back to the capture one, and a typed name should still be there.
     */
    private void applyAndOpen(DialogResponseView view, Audience audience, Camera camera,
                              FormAction then) {
        applyForm(view, audience, camera, target -> {
        }, then);
    }

    private void applyForm(DialogResponseView view, Audience audience, Camera camera,
                           Consumer<Camera> change, FormAction then) {
        if (!(audience instanceof Player player)) {
            return;
        }
        String name = valueOr(view.getText(INPUT_NAME), camera.name());

        plugin.runOnMain(() -> {
            var before = imageState(camera);
            change.accept(camera);
            applyIfChanged(player, camera, before);
            then.run(player, name);
        });
    }

    /**
     * Everything the previewed image depends on, as a value to compare against.
     */
    private static List<Object> imageState(Camera camera) {
        return List.of(camera.aspectRatio(), camera.thirdsGuide(), camera.zoom(),
                camera.colorFilter(), camera.style(), camera.sky(), camera.skyBodies(),
                camera.focusEnabled(), camera.focusDistance(), camera.sunYaw(), camera.sunPitch(),
                camera.fogEnabled(), camera.fogStart(), camera.fogEnd(), camera.textures());
    }

    /**
     * Persists and re-renders only when the shot actually changed.
     *
     * <p>Every button on the capture screen goes through the form, and a re-render is
     * the most expensive thing this plugin does — it copies the chunks the frame covers
     * on the main thread. Firing one for a button that only navigates somewhere else
     * meant the next screen opened behind that copy, which is what made the photo list
     * feel slow to reach. Main thread only.</p>
     */
    private void applyIfChanged(Player player, Camera camera, List<Object> before) {
        if (imageState(camera).equals(before))
            return;

        cameraManager.applyAndPersist(camera);
        plugin.preview().refresh(player, camera);
    }

    private interface FormAction {
        void run(Player player, String name);
    }

    private void onCapture(DialogResponseView view, Audience audience, Camera camera) {
        if (!(audience instanceof Player player)) {
            return;
        }
        String name = valueOr(view.getText(INPUT_NAME), camera.name());

        plugin.runOnMain(() -> photoManager.capture(player, camera, name,
                GridLayouts.chosenFor(player, camera, plugin.config().maxMapTiles())));
    }

    /**
     * Runs a photo action on the main thread, against the record as it stands now: the
     * dialog was built from a copy, and a retake or a rename may have replaced it since.
     */
    private void onPhoto(Audience audience, UUID photoId, PhotoAction action) {
        if (!(audience instanceof Player player)) {
            return;
        }
        plugin.runOnMain(() -> photoManager.byId(photoId)
                .ifPresent(photo -> action.run(player, photo)));
    }

    private interface PhotoAction {
        void run(Player player, Photo photo);
    }

    private void onPlayer(Audience audience, Consumer<Player> action) {
        if (audience instanceof Player player) {
            plugin.runOnMain(() -> action.accept(player));
        }
    }

    // --- helpers ---

    /**
     * A button with a click and, unless {@code tooltip} is null, the line under
     * {@code dialog.tooltip.} the client shows while the pointer rests on it: what the
     * button does, which a label of two words cannot say.
     */
    private ActionButton button(String tooltip, Component label, ButtonAction action) {
        return ActionButton.builder(label)
                .tooltip(tooltip != null ? plugin.messages().get("dialog.tooltip." + tooltip) : null)
                .action(DialogAction.customClick(action::run, ClickCallback.Options.builder().build()))
                .build();
    }

    private interface ButtonAction {
        void run(DialogResponseView view, Audience audience);
    }

    private ActionButton cancelButton() {
        return ActionButton.builder(plugin.messages().get("dialog.cancel")).build();
    }

    /**
     * What the shot is set to, for a screen that no longer lets any of it be edited:
     * zoom and the angles are all adjusted by clicking the camera.
     */
    private Component infoLine(Camera camera) {
        return plugin.messages().get("dialog.info",
                Placeholder.unparsed("camera", camera.name()),
                Placeholder.unparsed("ratio", camera.aspectRatio().label()),
                Placeholder.unparsed("scale", Format.zoom(camera.zoom())),
                Placeholder.unparsed("blocks",
                        Format.blocks(plugin.config().frameHeight(), camera.zoom())),
                Placeholder.unparsed("yaw", Format.degrees(camera.camYaw())),
                Placeholder.unparsed("pitch", Format.degrees(camera.camPitch())));
    }

    private static String valueOr(String value, String fallback) {
        return (value == null || value.isBlank()) ? fallback : value;
    }

}
