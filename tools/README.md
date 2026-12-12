# tools

## egtiff.py

Command-line reader for the radiometric TIFFs Emberglass saves (`Documents/Emberglass/*.tif`): one
32-bit float per pixel = temperature in °C, oriented as displayed, with the capture settings as JSON in
the TIFF ImageDescription tag. Python 3.6+ and the standard library only (no Pillow, NumPy or tifffile).

```sh
python3 tools/egtiff.py info photo.tif                 # size, min/max/mean (with positions), JSON settings
python3 tools/egtiff.py csv photo.tif -o photo.csv     # matrix as CSV, one image row per line (-d decimals)
python3 tools/egtiff.py png photo.tif --scale 4        # iron-palette PNG next to the TIFF (-o, --min/--max °C)
python3 tools/egtiff.py spot photo.tif 128 96          # temperature at x=128, y=96 (0,0 = top left)
```

It reads uncompressed single-sample float32 TIFFs in either byte order. Anything else (compressed,
tiled, integer or RGB images) is rejected with an error message. `test/run.sh` runs `info` and `spot`
on the TIFF that `test/ProCheck.java` writes.
