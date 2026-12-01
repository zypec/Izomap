<!--
  Everything Izomap's front page says. Change it here and the page follows; nothing else needs touching.

  ## A heading             starts a section; ## Gallery {#gallery} gives it the id the links use
  A paragraph             with **bold**, *italic*, `code` and [a link](wiki/#filters)

  A block starts with "::: kind" and ends with ":::". Its fields come first, one a line, up to the first
  empty line; after that is what it says. A field can be given more than once, and a | splits it in parts.
  The kinds this page knows:

  hero      kicker, title, badge, button: Words | address | primary (any number), note,
            image: picture | what it shows | maps across x down, toggle: Name | picture | what it shows (a
            switch named Name, on while the image shows, off for the other picture),
            readout: Label | Value (any number: the camera's settings for the picture, written over it as a
            viewfinder does, the first half along its top and the rest along its foot); then the opening words
  feature   name, code (the few letters a camera marks the function with: LV, ISO, AF), image (a photo of it,
            shown in the slide's window); then what it says. Features are slides of one film, side by side
  step      name, scene: what its frame shows | picture (place, the camera taken from the hotbar and set down
            on a block, its view opening at the isometric angle, drawn and needing no picture; aim, the picture swinging into frame with the map in hand following it; hang,
            the photo, four maps across and three down and already framed, going up on a stone wall map by map;
            scenes/README.txt says how it is made); then what it says. Steps are the next frames of the
            same film, run through a projector beside the words of all of them, one frame after another
  gallery   picture: file | caption | how it was shot (any number); the pictures are frames on a strip of
            film, and a picture opens large when clicked
  filters   folder (where the filter pictures are), filter: file name | button (any number, the first is shown first),
            link: Words | address; then what it says
  notice    just its words
-->

::: hero
kicker: Isometric photography for Minecraft servers
title: Izomap
badge: Coming soon
button: Try it | try.html | primary
button: Read the docs | wiki/
note: Paper 26.3 and Java 25. Free and open source under the MIT license.
image: gallery/fog.png | A cathedral and a town at dusk, the land behind fading into the sky, photographed by Izomap | 16x9
toggle: Fog | gallery/hero.png | The same cathedral and town without fog, the sea open to the horizon
readout: Maps | 16x9
readout: Size | 2048x1152
readout: Sky | Dusk
readout: Pitch | 3°
readout: Zoom | 0.31
readout: Filter | Vivid

Put a camera in your world, aim it with a live preview and take a photo of what it sees. Izomap casts a ray
for every pixel, then prints the picture onto maps that hang on any wall: from a single map to a 16x9 mural,
seen by every player, with no resource pack.
:::

## What it does

::: feature
name: A live preview in your hand
code: LV
image: gallery/town.png

The map in your off hand shows what the camera sees, updated with every click. Turn, tilt, zoom and move it
until the frame is right, before a single photo is taken.
:::

::: feature
name: Isometric, or the horizon
code: ISO
image: gallery/village.png

An orthographic camera, like an isometric game: the classic 30 degree view of a whole town, or a low shot
across the sea with a sky behind it.
:::

::: feature
name: Light, shadow and sky
code: SKY
image: gallery/night.png

Sun shadows, ambient occlusion and dark interiors. Dawn, day, dusk and night skies, with the sun, the moon in
its phase and stars that stay put as the camera turns.
:::

::: feature
name: Depth of field
code: AF
image: gallery/focus.png

Keep one distance sharp and let the rest fall away: a miniature tilt-shift look on a tilted camera, a subject
lifted off its background on a level one.
:::

::: feature
name: Real maps on real walls
code: MAP
image: gallery/fog.png

Every photo is cut into 128x128 maps in item frames. They survive restarts, never change unless you retake
them, and come down whole if a frame is broken.
:::

::: feature
name: Every cost is yours to set
code: SET
image: gallery/textures.png

Permissions decide how large and how expensive a photo may be, per group. Colors, filters, frames and every
message are plain files you can change.
:::

## How it works

::: step
name: Place a camera
scene: place

Right-click a block with the camera from `/izocam item`. It starts at the classic isometric angle.
:::

::: step
name: Aim it
scene: aim | gallery/town.png

Click the camera to turn, tilt, zoom or move it, and watch the preview map in your off hand follow.
:::

::: step
name: Take it, hang it
scene: hang | scenes/photo.png

Pick a size from one map to 16x9, take the photo, and hang it on any wall with a ghost that shows where it will go.
:::

## Gallery {#gallery}

Every picture on this page is a photo Izomap took, at the size it took it.

::: gallery
picture: gallery/dawn.png | Dawn over the town, the sun drawn where the shadows fall from | 8x5 maps, dawn, pitch 3°
picture: gallery/night.png | The same view at night, under the moon and stars fixed to the sky | 8x5 maps, night, pitch 3°
picture: gallery/town.png | Isometric, with sun shadows, ambient occlusion and block light | 8x5 maps, day, pitch 35°
picture: gallery/village.png | Water shaded by its depth, flowers in their own colors | 8x5 maps, day, pitch 35°
picture: gallery/focus.png | Depth of field, focused on the hilltop houses | 8x5 maps, day, focus 80
picture: gallery/water.png | Lakes and a river: the shoreline draws itself | 8x5 maps, day, pitch 40°
picture: gallery/textures.png | Block textures: grass blades, cobblestone, planks and copper, still in map colors | 8x5 maps, day, zoom 1.6, textures
picture: gallery/textures-flat.png | The same view in one map color per block | 8x5 maps, day, zoom 1.6
picture: gallery/textures-cathedral.png | The cathedral at dusk with block textures, its stone told apart | 8x5 maps, dusk, pitch 3°, textures
:::

## Color filters {#filters}

::: filters
folder: gallery/filters/
filter: original | Original
filter: warm | Warm
filter: cool | Cool
filter: vivid | Vivid
filter: sepia | Sepia
filter: grayscale | Black and white
filter: noir | Noir
link: Write your own filter | wiki/#filters

Seven filters ship with the plugin, and a server can write its own: chains of brightness, contrast,
saturation, tint and more, applied before every color is matched to the map palette. They cost nothing per pixel.
:::

## Coming soon

::: notice
Izomap is in its last round of testing before its first release, as a free and open source plugin. Until then,
[the documentation](wiki/) is already complete.
:::
