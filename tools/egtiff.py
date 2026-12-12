#!/usr/bin/env python3
"""egtiff: inspect the radiometric TIFFs Emberglass saves (32-bit float degrees C, JSON in ImageDescription).

Only the standard library is used: the TIFF is parsed with struct and the PNG is written with zlib.

  egtiff.py info FILE            size, min/max/mean and the JSON settings
  egtiff.py csv FILE [-o OUT]    temperature matrix as CSV (one image row per line)
  egtiff.py png FILE [-o OUT] [--min C] [--max C] [--scale N]
                                 false-colour PNG (iron palette)
  egtiff.py spot FILE X Y        temperature of pixel X,Y (0,0 = top left)
"""
import argparse
import json
import math
import struct
import sys
import zlib

TYPE_SIZES = {1: 1, 2: 1, 3: 2, 4: 4, 5: 8, 6: 1, 7: 1, 8: 2, 9: 4, 10: 8, 11: 4, 12: 8, 16: 8}
TYPE_FMT = {1: "B", 3: "H", 4: "I", 6: "b", 8: "h", 9: "i", 11: "f", 12: "d", 16: "Q"}


class TiffError(Exception):
    pass


class Thermogram:
    def __init__(self, width, height, pixels, description, tags):
        self.width, self.height, self.pixels = width, height, pixels   # pixels: row-major list of floats
        self.description, self.tags = description, tags

    def at(self, x, y):
        if not (0 <= x < self.width and 0 <= y < self.height):
            raise TiffError("pixel %d,%d is outside the %dx%d image" % (x, y, self.width, self.height))
        return self.pixels[y * self.width + x]

    def settings(self):
        """The JSON metadata as a dict, or None if the description is not JSON."""
        try:
            v = json.loads(self.description)
        except ValueError:
            return None
        return v if isinstance(v, dict) else None


def read_tiff(path):
    """Reads the first image of an uncompressed, single-sample 32-bit float TIFF (either byte order)."""
    with open(path, "rb") as f:
        data = f.read()
    if len(data) < 8 or data[:2] not in (b"II", b"MM"):
        raise TiffError("%s: not a TIFF file" % path)
    e = "<" if data[:2] == b"II" else ">"
    magic, ifd = struct.unpack_from(e + "HI", data, 2)
    if magic != 42:
        raise TiffError("%s: unsupported TIFF variant (magic %d; BigTIFF is not supported)" % (path, magic))
    try:
        (n,) = struct.unpack_from(e + "H", data, ifd)
        tags = {}
        for i in range(n):
            tag, typ, count, raw = struct.unpack_from(e + "HHI4s", data, ifd + 2 + 12 * i)
            size = TYPE_SIZES.get(typ)
            if size is None:
                continue
            off = ifd + 2 + 12 * i + 8
            if size * count > 4:
                (off,) = struct.unpack_from(e + "I", raw)
            if typ in (2, 7):                                    # ASCII / UNDEFINED: bytes
                tags[tag] = data[off:off + count]
            elif typ in (5, 10):                                 # RATIONAL: (num, den) pairs
                fmt = "I" if typ == 5 else "i"
                v = struct.unpack_from(e + fmt * (2 * count), data, off)
                tags[tag] = [(v[k], v[k + 1]) for k in range(0, len(v), 2)]
            else:
                tags[tag] = list(struct.unpack_from(e + TYPE_FMT[typ] * count, data, off))
    except struct.error:
        raise TiffError("%s: truncated or corrupt TIFF directory" % path)

    def one(tag, default=None):
        v = tags.get(tag)
        if v is None:
            if default is None:
                raise TiffError("%s: required TIFF tag %d missing" % (path, tag))
            return default
        return v[0]

    w, h = one(256), one(257)
    bits, comp, spp, fmt = one(258, 1), one(259, 1), one(277, 1), one(339, 1)
    if comp != 1:
        raise TiffError("%s: compressed TIFF (compression %d) is not supported" % (path, comp))
    if spp != 1 or bits != 32 or fmt != 3:
        raise TiffError("%s: expected one 32-bit float sample per pixel (got %d x %d-bit, format %d); "
                        "is this an Emberglass radiometric TIFF?" % (path, spp, bits, fmt))
    offsets, counts = tags.get(273), tags.get(279)
    if not offsets:
        raise TiffError("%s: no image data (tiled TIFFs are not supported)" % path)
    if counts is None or len(counts) != len(offsets):
        counts = [w * h * 4 // len(offsets)] * len(offsets)
    pixel_bytes = b"".join(data[o:o + c] for o, c in zip(offsets, counts))
    if len(pixel_bytes) < w * h * 4:
        raise TiffError("%s: image data truncated (%d of %d bytes)" % (path, len(pixel_bytes), w * h * 4))
    pixels = list(struct.unpack_from(e + "%df" % (w * h), pixel_bytes))
    desc = tags.get(270, b"").split(b"\0", 1)[0].decode("ascii", "replace")
    return Thermogram(w, h, pixels, desc, tags)


def finite(values):
    return [v for v in values if not (math.isnan(v) or math.isinf(v))]


# iron palette: black, deep blue, purple, red, orange, yellow, white
IRON = [(0.00, (0, 0, 0)), (0.15, (32, 0, 140)), (0.35, (145, 0, 155)), (0.55, (225, 50, 30)),
        (0.75, (250, 150, 0)), (0.90, (255, 225, 60)), (1.00, (255, 255, 255))]


def iron(t):
    t = 0.0 if t != t else min(1.0, max(0.0, t))
    for (p0, c0), (p1, c1) in zip(IRON, IRON[1:]):
        if t <= p1:
            k = (t - p0) / (p1 - p0)
            return tuple(int(round(a + (b - a) * k)) for a, b in zip(c0, c1))
    return IRON[-1][1]


def write_png(path, width, height, rows):
    """rows: list of bytes objects, each width*3 RGB bytes."""
    def chunk(kind, body):
        return struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body) & 0xffffffff)
    raw = b"".join(b"\0" + r for r in rows)
    with open(path, "wb") as f:
        f.write(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
                + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b""))


def fmt(v):
    return "%.2f" % v if v == v else "nan"


def cmd_info(args):
    t = read_tiff(args.file)
    vals = finite(t.pixels)
    print("file:     %s" % args.file)
    print("size:     %d x %d" % (t.width, t.height))
    if vals:
        lo, hi = min(vals), max(vals)
        print("min:      %s C at %d,%d" % (fmt(lo), *divmod(t.pixels.index(lo), t.width)[::-1]))
        print("max:      %s C at %d,%d" % (fmt(hi), *divmod(t.pixels.index(hi), t.width)[::-1]))
        print("mean:     %s C" % fmt(sum(vals) / len(vals)))
    if len(vals) < len(t.pixels):
        print("invalid pixels: %d" % (len(t.pixels) - len(vals)))
    for tag, name in ((305, "software"), (306, "date")):
        if tag in t.tags:
            print("%-10s%s" % (name + ":", t.tags[tag].split(b"\0", 1)[0].decode("ascii", "replace")))
    s = t.settings()
    if s is not None:
        print("settings:")
        print(json.dumps(s, indent=2, sort_keys=False, ensure_ascii=False))
    elif t.description:
        print("description: %s" % t.description)


def cmd_csv(args):
    t = read_tiff(args.file)
    out = open(args.output, "w", newline="") if args.output else sys.stdout
    try:
        for y in range(t.height):
            out.write(",".join(("%.*f" % (args.decimals, v)) if v == v else "" for v in
                               t.pixels[y * t.width:(y + 1) * t.width]) + "\n")
    finally:
        if out is not sys.stdout:
            out.close()


def cmd_png(args):
    t = read_tiff(args.file)
    vals = finite(t.pixels)
    if not vals:
        raise TiffError("%s: no valid temperatures" % args.file)
    lo = args.min if args.min is not None else min(vals)
    hi = args.max if args.max is not None else max(vals)
    span = (hi - lo) or 1.0
    lut = [bytes(iron(i / 255.0)) for i in range(256)]
    s = max(1, args.scale)
    rows = []
    for y in range(t.height):
        line = b"".join(lut[int(round(min(1.0, max(0.0, (v - lo) / span)) * 255))] if v == v else lut[0]
                        for v in t.pixels[y * t.width:(y + 1) * t.width] for _ in range(s))
        rows.extend([line] * s)
    out = args.output or (args.file.rsplit(".", 1)[0] + ".png")
    write_png(out, t.width * s, t.height * s, rows)
    print("wrote %s (%d x %d, %s .. %s C)" % (out, t.width * s, t.height * s, fmt(lo), fmt(hi)))


def cmd_spot(args):
    t = read_tiff(args.file)
    print("%s C" % fmt(t.at(args.x, args.y)))


def main(argv=None):
    p = argparse.ArgumentParser(prog="egtiff", description="Inspect Emberglass radiometric TIFFs (float32 degrees C).")
    sub = p.add_subparsers(dest="cmd", metavar="COMMAND")
    sub.required = True
    s = sub.add_parser("info", help="size, min/max/mean and the JSON settings")
    s.add_argument("file")
    s.set_defaults(func=cmd_info)
    s = sub.add_parser("csv", help="export the temperature matrix as CSV")
    s.add_argument("file")
    s.add_argument("-o", "--output", help="output file (default: stdout)")
    s.add_argument("-d", "--decimals", type=int, default=2, help="decimal places (default 2)")
    s.set_defaults(func=cmd_csv)
    s = sub.add_parser("png", help="false-colour PNG with an iron palette")
    s.add_argument("file")
    s.add_argument("-o", "--output", help="output file (default: FILE with .png)")
    s.add_argument("--min", type=float, help="temperature mapped to black (default: image min)")
    s.add_argument("--max", type=float, help="temperature mapped to white (default: image max)")
    s.add_argument("--scale", type=int, default=1, help="integer upscale factor (default 1)")
    s.set_defaults(func=cmd_png)
    s = sub.add_parser("spot", help="temperature at pixel X Y (0 0 = top left)")
    s.add_argument("file")
    s.add_argument("x", type=int)
    s.add_argument("y", type=int)
    s.set_defaults(func=cmd_spot)
    args = p.parse_args(argv)
    try:
        args.func(args)
    except BrokenPipeError:              # e.g. piped into head
        sys.stderr.close()
        return 0
    except (TiffError, OSError) as ex:
        print("egtiff: error: %s" % ex, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
