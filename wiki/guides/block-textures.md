# Block textures

A vanilla map gives every block one color: a stone wall is one gray, a field one green. With textures on, Izomap paints each pixel with the texel of the block's own texture that the ray landed on, so planks show their grain, cobblestone its stones and a grass field its blades. The result is still a map: every pixel is snapped to the same 244 colors, and nothing is needed on the players' side.

Two switches decide it. `photo.textures.enabled` loads the textures on the server; it is off by default. Each camera then has its own **Textures** switch, on the capture screen and on the web editor's bar, so one photo can be textured and the next flat. The switch needs `izomap.textures`, which everyone has unless you take it away; the server setting is the real off switch. A photo remembers whether it was textured, so a retake looks the same.

Close views gain the most; from far away a block is a pixel or two and the texture mostly adds grain, which `dither` keeps smooth.

### Where the textures come from

The textures are Mojang's, so the plugin does not ship them. With `source: "download"` it fetches the client jar of the server's own version from Mojang once, the same file a launcher downloads, checks it against the hash Mojang publishes and keeps it in `plugins/Izomap/cache/`. Every later start reads it from there. A server with no internet access can put a client jar anywhere in the plugin's folder and name it in `source` instead.

`packs` lays resource packs over it, in order: a texture in a pack replaces the game's, so photos show what the server's players see. A pack only needs the textures it changes; the models and blockstates come from the jar under it.

### What is textured

Every block with full faces: stone, planks, logs (the right way round when they lie on their side), leaves, ores, terracotta and the rest. Blocks the game draws with a random rotation (grass, sand, stone) take one per position, so a field does not repeat one tile. Grass, leaves and water keep their [biome tint](#biome-tints).

Blocks too thin to have a face of their own (tufts of grass, flowers, rails, vines) take their texture's average color, still blended with what is behind them. Water and blocks drawn by the game as models of their own (chests, signs, banners) keep their map color.

<!--config:photo.textures-->

### Cost

Reading the textures takes a few seconds when the plugin starts, off the main thread; photos taken before it finishes are flat. A textured photo renders in about the time of a flat one: on the development server the difference was within the run-to-run spread, a few percent either way. The first start also downloads the client jar, about 40 MB.
