"""Writes unoMaps' own light and dark map styles over the OpenMapTiles schema (served by OpenFreeMap).
usage: python make_styles.py   (run from anywhere; edit the palettes below)
"""
import json
import pathlib

PALETTES = {
    "light": dict(land="#f1f3f4", water="#a5c8f0", green="#cdeacb", building="#e8eaed",
                  casing="#cfd4da", motorway="#f2a654", trunk="#f7c873", primary="#fbe29a",
                  road="#ffffff", path="#b9ae9c", rail="#b4b4bc", border="#9b8fb0",
                  text="#2f2b27", subtext="#6b655d", halo="#ffffff"),
    "dark": dict(land="#17191d", water="#0f2a40", green="#1b2b22", building="#2a2d33",
                 casing="#101216", motorway="#b9772f", trunk="#96692f", primary="#7d6a38",
                 road="#454a54", path="#3a3e46", rail="#4a4d57", border="#6f6388",
                 text="#e8e6e3", subtext="#a9a6a1", halo="#17191d"),
}
NAME = ["coalesce", ["get", "name:pl"], ["get", "name"]]


def width(*stops):
    return ["interpolate", ["exponential", 1.5], ["zoom"], *stops]


def classes(*values):
    return ["match", ["get", "class"], list(values), True, False]


def style(p):
    layers = [{"id": "land", "type": "background", "paint": {"background-color": p["land"]}}]

    def add(kind, ident, source_layer, **extra):
        layers.append({"id": ident, "type": kind, "source": "omt", "source-layer": source_layer, **extra})

    add("fill", "wood", "landcover", filter=classes("wood", "grass"), paint={"fill-color": p["green"]})
    add("fill", "park", "park", paint={"fill-color": p["green"], "fill-opacity": 0.7})
    add("fill", "water", "water", paint={"fill-color": p["water"]})
    add("line", "waterway", "waterway", paint={"line-color": p["water"], "line-width": width(8, 0.5, 16, 4)})
    add("fill", "building", "building", minzoom=13, maxzoom=15, paint={"fill-color": p["building"]})
    add("line", "path", "transportation", minzoom=14, filter=classes("path", "track"),
        paint={"line-color": p["path"], "line-width": 1, "line-dasharray": [2, 2]})
    add("line", "rail", "transportation", minzoom=11, filter=classes("rail", "transit"),
        paint={"line-color": p["rail"], "line-width": width(11, 0.6, 18, 3)})

    roads = [  # id, classes, colour, minzoom, width stops
        ("minor", ("minor", "service"), p["road"], 12, (12, 0.6, 14, 2.5, 18, 14)),
        ("secondary", ("secondary", "tertiary"), p["road"], 9, (9, 0.6, 14, 5, 18, 20)),
        ("primary", ("primary",), p["primary"], 7, (7, 0.6, 14, 6, 18, 24)),
        ("trunk", ("trunk",), p["trunk"], 5, (5, 0.6, 14, 6.5, 18, 26)),
        ("motorway", ("motorway",), p["motorway"], 4, (4, 0.7, 14, 7, 18, 28)),
    ]
    layout = {"line-cap": "round", "line-join": "round"}
    for ident, names, _, minzoom, stops in roads:  # casings first, so junctions merge cleanly
        casing = [v + 1.6 if i % 2 else v for i, v in enumerate(stops)]
        add("line", f"{ident}-casing", "transportation", minzoom=max(minzoom, 11), filter=classes(*names),
            layout=layout, paint={"line-color": p["casing"], "line-width": width(*casing)})
    for ident, names, colour, minzoom, stops in roads:
        add("line", ident, "transportation", minzoom=minzoom, filter=classes(*names),
            layout=layout, paint={"line-color": colour, "line-width": width(*stops)})

    add("line", "border", "boundary", filter=["all", ["<=", ["get", "admin_level"], 4], ["!=", ["get", "maritime"], 1]],
        paint={"line-color": p["border"], "line-width": 1.2, "line-dasharray": [3, 2]})
    add("fill-extrusion", "building-3d", "building", minzoom=15,
        paint={"fill-extrusion-color": p["building"], "fill-extrusion-opacity": 0.7,
               "fill-extrusion-height": ["coalesce", ["get", "render_height"], 6],
               "fill-extrusion-base": ["coalesce", ["get", "render_min_height"], 0]})

    def text(ident, source_layer, size, colour, font="Noto Sans Regular", field=NAME, **extra):
        layout = {"text-field": field, "text-font": [font], "text-size": size, **extra.pop("layout", {})}
        add("symbol", ident, source_layer, layout=layout,
            paint={"text-color": colour, "text-halo-color": p["halo"], "text-halo-width": 1.4}, **extra)

    text("road-name", "transportation_name", 12, p["subtext"], minzoom=13,
         layout={"symbol-placement": "line"})
    text("road-ref", "transportation_name", 11, p["text"], "Noto Sans Bold", ["get", "ref"], minzoom=8,
         filter=["all", ["has", "ref"], classes("motorway", "trunk", "primary")],
         layout={"symbol-placement": "line", "text-rotation-alignment": "viewport", "symbol-spacing": 400})
    text("house", "housenumber", 10, p["subtext"], field=["get", "housenumber"], minzoom=17)
    text("poi", "poi", 11, p["subtext"], minzoom=15, filter=["<=", ["get", "rank"], 20],
         layout={"text-max-width": 8})
    text("water-name", "water_name", 12, p["subtext"], "Noto Sans Italic")
    text("village", "place", 12, p["text"], minzoom=10, filter=classes("village", "suburb", "neighbourhood"))
    text("town", "place", 14, p["text"], minzoom=7, filter=classes("town"))
    text("city", "place", width(4, 12, 12, 22), p["text"], "Noto Sans Bold", filter=classes("city"))
    text("country", "place", 14, p["subtext"], "Noto Sans Bold", maxzoom=7, filter=classes("country"))

    return {
        "version": 8,
        # Soft light, or the walls of 3D buildings turn nearly black.
        "light": {"anchor": "viewport", "color": "#ffffff", "intensity": 0.15},
        "glyphs": "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf",
        "sources": {"omt": {"type": "vector", "url": "https://tiles.openfreemap.org/planet"}},
        "layers": layers,
    }


assets = pathlib.Path(__file__).resolve().parent.parent / "androidApp/src/main/assets"
for name, palette in PALETTES.items():
    (assets / f"style-{name}.json").write_text(json.dumps(style(palette), indent=1), encoding="utf-8")
    print("wrote", f"style-{name}.json")
