"""Prepares an OSM extract for building truck routing tiles.

Polish lorry weight signs are mapped as `maxweightrating` (the permitted mass on the vehicle's papers) or
`maxweight:hgv`. The router reads neither, only `maxweight`, so without this a 40 t truck is routed past a "no lorries
over 3.5 t" sign. Each such way gets a `maxweight` of the same value unless it already has a lower one.

A plate "except for access" or "except deliveries" is passed on in the one spelling the router reads,
`maxweight:conditional = none @ destination`. The router then lets a truck in to deliver and takes through trips another
way where there is one.

    pip install osmium
    python truck_tags.py poland.osm.pbf poland-trucks.osm.pbf
"""

import re
import sys

import osmium

SIGNS = ("maxweightrating", "maxweightrating:hgv", "maxweight:hgv")
PLATE = "maxweight:conditional"
EXCEPT_ACCESS = "none @ destination"


def tonnes(value):
    """A plain number of tonnes; anything with words, units or conditions is left to the warnings."""
    try:
        return float(value.strip().removesuffix("t").strip().replace(",", "."))
    except (AttributeError, ValueError):
        return None


def lets_access(value):
    """Whether a conditional value lifts the limit for access or deliveries, however it is spelt."""
    whom = re.findall(r"none\s*@\s*(\([^)]*\)|[^;]*)", value or "")
    return any("destination" in w or "delivery" in w for w in whom)


def rewritten(tags):
    """The tags the router should see, or None where the way can stay as it is."""
    if "highway" not in tags:
        return None
    limits = [n for n in (tonnes(tags.get(sign)) for sign in SIGNS) if n is not None]
    had = tonnes(tags.get("maxweight"))
    new = dict(tags)
    if limits and (had is None or had > min(limits)):
        new["maxweight"] = f"{min(limits):g}"
        # Only the plate under this sign counts: one on a higher limit must not open the lower one.
        if any(lets_access(tags.get(f"{sign}:conditional")) for sign in SIGNS):
            new[PLATE] = EXCEPT_ACCESS
        else:
            new.pop(PLATE, None)
    elif lets_access(tags.get(PLATE)):
        new[PLATE] = EXCEPT_ACCESS
    return None if new == tags else new


def rewrite(source, target):
    """Copies the file, changing only the ways that need it; the rest never passes through Python."""
    changed = 0
    with osmium.SimpleWriter(target, overwrite=True) as writer:
        ways = (
            osmium.FileProcessor(source)
            .with_filter(osmium.filter.EntityFilter(osmium.osm.WAY))
            .with_filter(osmium.filter.KeyFilter(*SIGNS, PLATE))
            .handler_for_filtered(writer)
        )
        for way in ways:
            tags = rewritten({tag.k: tag.v for tag in way.tags})
            if tags is None:
                writer.add_way(way)
                continue
            writer.add_way(way.replace(tags=tags))
            changed += 1
    return changed


if __name__ == "__main__":
    print(f"{rewrite(*sys.argv[1:3])} ways changed")
