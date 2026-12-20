#!/usr/bin/env python3
"""Generate R.java for each vendored AndroidX library in app/libs-manual.

The manual build pipeline links library resources with aapt2 but, unlike
AGP, gets no per-library R classes out of it. Library bytecode reads its
own package's R fields (e.g. androidx.recyclerview.R$dimen), so this
script rebuilds those classes the way AGP does: take the symbol list
from each AAR's bundled R.txt and the final IDs from the aapt2 link's
--output-text-symbols file.

Usage: genlibR.py <link R.txt> <libs-manual/aar dir> <output dir>
Writes <output dir>/<package path>/R.java for every library.
Symbols with no final ID are emitted as 0 and reported on stderr.
"""
import os
import re
import sys

SCALAR = re.compile(r"^int (\w+) (\S+) (0x[0-9a-fA-F]+|\d+)$")
STYLEABLE = re.compile(r"^int\[\] styleable (\S+) \{ ([^}]*) \}$")
STYLEABLE_IDX = re.compile(r"^int styleable (\S+) (\d+)$")


def parse_rtxt(path):
    """Return (scalars, styleables): scalars maps (type, name) -> value
    string; styleables maps name -> list of hex strings. Styleable index
    fields come back as scalars with type 'styleable'."""
    scalars = {}
    styleables = {}
    with open(path, encoding="utf-8") as fh:
        for line in fh:
            line = line.strip()
            m = STYLEABLE.match(line)
            if m:
                vals = [v.strip() for v in m.group(2).split(",") if v.strip()]
                styleables[m.group(1)] = vals
                continue
            m = STYLEABLE_IDX.match(line)
            if m:
                scalars[("styleable", m.group(1))] = m.group(2)
                continue
            m = SCALAR.match(line)
            if m:
                scalars[(m.group(1), m.group(2))] = m.group(3)
    return scalars, styleables


def main():
    link_rtxt, aar_dir, out_dir = sys.argv[1], sys.argv[2], sys.argv[3]
    final_scalars, final_styleables = parse_rtxt(link_rtxt)
    missing = []
    for name in sorted(os.listdir(aar_dir)):
        lib = os.path.join(aar_dir, name)
        rtxt = os.path.join(lib, "R.txt")
        pkgfile = os.path.join(lib, "package.txt")
        if not (os.path.isfile(rtxt) and os.path.isfile(pkgfile)):
            continue
        package = open(pkgfile, encoding="utf-8").read().strip()
        lib_scalars, lib_styleables = parse_rtxt(rtxt)
        # Group scalar fields by resource type.
        by_type = {}
        for (typ, sym), _ in sorted(lib_scalars.items()):
            val = final_scalars.get((typ, sym))
            if val is None:
                missing.append(f"{package}: {typ} {sym}")
                val = "0"
            by_type.setdefault(typ, []).append((sym, val))
        lines = [f"package {package};", "public final class R {"]
        for typ, fields in sorted(by_type.items()):
            if typ == "styleable":
                continue  # emitted below, with the arrays
            lines.append(f"  public static final class {typ} {{")
            for sym, val in fields:
                lines.append(f"    public static final int {sym} = {val};")
            lines.append("  }")
        if lib_styleables or any(t == "styleable" for t, _ in lib_scalars):
            lines.append("  public static final class styleable {")
            for sym, _vals in sorted(lib_styleables.items()):
                vals = final_styleables.get(sym)
                if vals is None:
                    missing.append(f"{package}: styleable {sym} (array)")
                    vals = []
                body = ", ".join(vals)
                lines.append(
                    f"    public static final int[] {sym} = new int[] {{ {body} }};")
            for sym, val in by_type.get("styleable", []):
                lines.append(f"    public static final int {sym} = {val};")
            lines.append("  }")
        lines.append("}")
        dest = os.path.join(out_dir, package.replace(".", "/"))
        os.makedirs(dest, exist_ok=True)
        with open(os.path.join(dest, "R.java"), "w", encoding="utf-8") as fh:
            fh.write("\n".join(lines) + "\n")
        print(f"generated R for {package}")
    for m in missing:
        print(f"WARNING: no final id for {m}", file=sys.stderr)


if __name__ == "__main__":
    main()
