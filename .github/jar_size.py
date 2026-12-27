import json
import re
from collections import Counter
from pathlib import Path
from zipfile import ZipFile


def measure(jar):
    groups = Counter()
    with ZipFile(jar) as archive:
        for entry in archive.infolist():
            if entry.is_dir():
                continue
            parts = entry.filename.split("/")
            if entry.filename.startswith("io/th0rgal/oraxen/shaded/"):
                group = ".".join(parts[:5])
            elif entry.filename.startswith("io/th0rgal/oraxen/"):
                group = ".".join(parts[:4])
            elif entry.filename.endswith(".class"):
                group = ".".join(parts[:3])
            else:
                group = parts[0]
            groups[group] += entry.compress_size
    size = jar.stat().st_size
    groups["ZIP overhead"] = size - sum(groups.values())
    return {"size": size, "groups": groups}


def report(current, base):
    size = current["size"]
    print("## Plugin JAR size\n")
    if not base:
        print(f"The JAR is {size:,} bytes. No base measurement is available.")
        return

    old = base["size"]
    delta = size - old
    print("| Base | Current | Change | Percent |")
    print("| ---: | ---: | ---: | ---: |")
    print(f"| {old:,} B | {size:,} B | {delta:+,} B | {delta / old:+.2%} |")
    if delta >= 100_000:
        print("\n> [!WARNING]" if delta >= 500_000 else "\n> [!IMPORTANT]")
        print(f"> The plugin grew by {delta / 1000:,.1f} kB.")

    growth = Counter(current["groups"]) - Counter(base["groups"])
    if growth:
        print("\n### Largest increases\n")
        print("| Package or resource | Compressed growth |")
        print("| --- | ---: |")
        for group, change in growth.most_common(5):
            label = re.sub(r"[^\w. +$-]", "_", group[:100])
            print(f"| `{label}` | +{change:,} B |")


if __name__ == "__main__":
    jar, = (p for p in Path("build/libs").glob("oraxen-*.jar")
            if not p.name.endswith("-plain.jar"))
    current = measure(jar)
    Path("jar-size.json").write_text(json.dumps(current))
    baseline = Path("baseline/jar-size.json")
    report(current, json.loads(baseline.read_text()) if baseline.exists() else None)
