# FAQ

### The photo is empty, or half of it is

The camera is looking nearly level. Rays in an isometric camera are parallel, so a level one never reaches the ground's surface. Tilt it down, between 20 and 45 degrees. If every photo is empty no matter the tilt, check `photo.frame-shift` in `config.yml`: it should be `0.0`.

### There are square transparent holes in the photo

Those are chunks that could not be copied, and the log says how many. Either they were never generated (`settings.generate-missing-chunks` is off, as it should be on most servers) or `settings.load-missing-chunks` is off.

### A straight empty band runs across the top of the photo

The rays ran out of distance before reaching the far ground. Raise `settings.render-depth`, or `settings.max-capture-area` if the shot is very wide.

### "The frame is too wide"

The photo would need more chunks than `settings.max-capture-area` allows. Zoom in, or raise the limit on a server that can afford it (see [Performance](#performance)).

### The preview does not open

Your off hand has to be empty: the preview is a map held there.

### Can other players change my camera?

No. Anyone can click your camera to watch its preview, but only you and players with `izomap.admin` can turn it, take photos with it or pick it up.

### The colors are not the ones the vanilla map shows

On purpose, in three places: tuff and flowers get colors closer to the real block (`settings.correct-vanilla-colors`), grass, leaves and water take their biome's color (`photo.biome-tint`), and thin blocks blend into what is behind them (`photo.coverage`). Each can be turned off. See [Block colors](#block-colors).

### I changed a color and the photo on the wall did not change

Photos are saved as the image they were taken as. Retake it (right-click it, or `/izocam retake <camera>/<photo>`).

### The night sky photo is still bright

A photo's sky sets how bright the ground is: under a night sky open ground is two shades darker, while torches and lanterns keep what they light. A town lit along every path therefore stays fairly bright at night. `photo.shading.night-light` sets how dark the night is; at `15` night photos are drawn in daylight. A transparent sky is always daylight.

### Can players see photos without a resource pack?

Yes. Photos are ordinary maps in item frames.

### Does it work on Spigot or Folia?

No. Izomap uses Paper's API (the dialog screens among others) and is tested on Paper only.

### Where do I report a bug?

On the [issue tracker](https://github.com/zypec/Izomap/issues). Include your Paper version, the plugin version and anything the console printed.
