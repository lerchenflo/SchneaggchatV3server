#!/usr/bin/env python3
"""Build src/main/resources/seed/schneaggguess_regions.json: the regions of the game Schneaggguess.

Usage: python3 scripts/schneaggguess_regions.py [--cache DIR]

  --cache DIR   keep the downloads in DIR and reuse them on the next run

Needs shapely >= 2.1 (python3 -m venv venv && venv/bin/pip install shapely).

A new region: add a line to REGIONS with its official code and its OpenStreetMap relation id, run the
script, release the server. The app needs no update.
"""

import argparse
import json
import math
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
from pathlib import Path

import shapely
from shapely.geometry import LineString, MultiPolygon, Point, box, mapping, shape
from shapely.ops import polygonize, unary_union
from shapely.prepared import prep

ROOT = Path(__file__).resolve().parent.parent
SEED_FILE = ROOT / "src" / "main" / "resources" / "seed" / "schneaggguess_regions.json"

USER_AGENT = "region-outline-builder"
OVERPASS = "https://overpass-api.de/api/interpreter"
NATURAL_EARTH = "https://raw.githubusercontent.com/nvkelso/natural-earth-vector/v5.1.2/geojson"
COUNTRIES_FILE = "ne_50m_admin_0_countries.geojson"
PLACES_FILE = "ne_10m_populated_places_simple.geojson"

DOWNLOAD_ATTEMPTS = 6
DOWNLOAD_TIMEOUT_SECONDS = 90

# Same radius as GeoUtils on the server.
EARTH_RADIUS_METERS = 6_371_000.0

CREDITS = [
    "Region outlines: © OpenStreetMap contributors, Open Database License (ODbL)",
    "Outline of Europe and the sample points: Natural Earth, public domain",
]

# West of the Azores to the Urals, south of Crete to the North Cape: cuts off overseas territories.
EUROPE_BOX = box(-25.0, 34.5, 60.0, 72.0)
# Arctic islands (Svalbard, Franz Josef Land, Novaya Zemlya) would only stretch the diagonal.
EUROPE_MAX_ISLAND_LATITUDE = 72.0
# The simplified coast must not leave harbours and beaches outside of the outline.
EUROPE_COAST_BUFFER_DEGREES = 0.05


@dataclass(frozen=True)
class Region:
    id: str
    parent_id: str | None
    level: str
    names: tuple[str, str, str]  # en, de, it
    osm_relation: int | None = None


@dataclass(frozen=True)
class OutlineDetail:
    tolerance_degrees: float
    decimals: int


# 0.001 degrees are about 110 m north-south and 75 m east-west in Vorarlberg.
DETAIL_BY_LEVEL = {
    "CONTINENT": OutlineDetail(0.03, 3),
    "COUNTRY": OutlineDetail(0.003, 4),
    "STATE": OutlineDetail(0.001, 4),
    "DISTRICT": OutlineDetail(0.0006, 5),
    "MUNICIPALITY": OutlineDetail(0.0002, 5),
}

REGIONS = [
    Region("world", None, "WORLD", ("World", "Welt", "Mondo")),
    Region("europe", "world", "CONTINENT", ("Europe", "Europa", "Europa")),
    Region("AT", "europe", "COUNTRY", ("Austria", "Österreich", "Austria"), 16239),
    Region("AT-8", "AT", "STATE", ("Vorarlberg", "Vorarlberg", "Vorarlberg"), 74942),
    Region("AT-8-801", "AT-8", "DISTRICT", ("Bludenz District", "Bezirk Bludenz", "Distretto di Bludenz"), 74804),
    Region("AT-8-802", "AT-8", "DISTRICT", ("Bregenz District", "Bezirk Bregenz", "Distretto di Bregenz"), 74231),
    Region("AT-8-803", "AT-8", "DISTRICT", ("Dornbirn District", "Bezirk Dornbirn", "Distretto di Dornbirn"), 75111),
    Region("AT-8-804", "AT-8", "DISTRICT", ("Feldkirch District", "Bezirk Feldkirch", "Distretto di Feldkirch"), 75152),
    Region("AT-8-80103", "AT-8-801", "MUNICIPALITY", ("Bludenz", "Bludenz", "Bludenz"), 76717),
    Region("AT-8-80207", "AT-8-802", "MUNICIPALITY", ("Bregenz", "Bregenz", "Bregenz"), 75073),
    Region("AT-8-80215", "AT-8-802", "MUNICIPALITY", ("Hard", "Hard", "Hard"), 75805),
    Region("AT-8-80301", "AT-8-803", "MUNICIPALITY", ("Dornbirn", "Dornbirn", "Dornbirn"), 75110),
    Region("AT-8-80302", "AT-8-803", "MUNICIPALITY", ("Hohenems", "Hohenems", "Hohenems"), 75358),
    Region("AT-8-80303", "AT-8-803", "MUNICIPALITY", ("Lustenau", "Lustenau", "Lustenau"), 75369),
    Region("AT-8-80404", "AT-8-804", "MUNICIPALITY", ("Feldkirch", "Feldkirch", "Feldkirch"), 75155),
    Region("AT-8-80408", "AT-8-804", "MUNICIPALITY", ("Götzis", "Götzis", "Götzis"), 75231),
    Region("AT-8-80412", "AT-8-804", "MUNICIPALITY", ("Mäder", "Mäder", "Mäder"), 75186),
    Region("AT-8-80414", "AT-8-804", "MUNICIPALITY", ("Rankweil", "Rankweil", "Rankweil"), 75177),
]


def download(url: str, form: dict | None = None) -> bytes:
    body = urllib.parse.urlencode(form).encode() if form else None
    for attempt in range(1, DOWNLOAD_ATTEMPTS + 1):
        try:
            request = urllib.request.Request(url, data=body, headers={"User-Agent": USER_AGENT})
            with urllib.request.urlopen(request, timeout=DOWNLOAD_TIMEOUT_SECONDS) as response:
                return response.read()
        except (urllib.error.URLError, TimeoutError) as error:
            if attempt == DOWNLOAD_ATTEMPTS:
                raise
            wait_seconds = 2 ** attempt
            print(f"{url}: {error}, next try in {wait_seconds} s", file=sys.stderr)
            time.sleep(wait_seconds)
    raise AssertionError("unreachable")


def cached_json(cache: Path | None, name: str, url: str, form: dict | None = None) -> dict:
    if cache and (cache / name).exists():
        return json.loads((cache / name).read_bytes())
    content = download(url, form)
    parsed = json.loads(content)
    if cache:
        cache.mkdir(parents=True, exist_ok=True)
        (cache / name).write_bytes(content)
    return parsed


def load_osm_relations(cache: Path | None) -> dict[int, dict]:
    ids = sorted(region.osm_relation for region in REGIONS if region.osm_relation)
    query = f"[out:json][timeout:60];rel(id:{','.join(map(str, ids))});out geom;"
    cache_name = f"osm_{'_'.join(map(str, ids))}.json"
    relations = {element["id"]: element for element in cached_json(cache, cache_name, OVERPASS, {"data": query})["elements"]}
    missing = set(ids) - relations.keys()
    if missing:
        raise SystemExit(f"OpenStreetMap returned no relation for {sorted(missing)}")
    return relations


def check_official_code(region: Region, relation: dict) -> None:
    tags = relation["tags"]
    codes = {tags.get("ISO3166-1"), tags.get("ISO3166-2"), tags.get("ref:at:gkz")}
    if region.id not in codes and region.id.rsplit("-", 1)[-1] not in codes:
        raise SystemExit(f"Relation {relation['id']} ({tags.get('name')}) does not carry the code of {region.id}")


def relation_outline(relation: dict):
    def rings(role: str):
        ways = [
            LineString([(point["lon"], point["lat"]) for point in member["geometry"]])
            for member in relation["members"]
            if member["type"] == "way" and (member["role"] or "outer") == role
        ]
        return unary_union(list(polygonize(ways)))

    outline = rings("outer").difference(rings("inner"))
    if outline.is_empty:
        raise SystemExit(f"Relation {relation['id']} has no closed outline")
    return outline


def europe_outline(countries: dict):
    mainlands_and_islands = [
        polygon
        for feature in countries["features"]
        if feature["properties"]["CONTINENT"] == "Europe"
        for polygon in as_polygons(shape(feature["geometry"]).buffer(0))
        if polygon.bounds[3] <= EUROPE_MAX_ISLAND_LATITUDE or is_mainland(polygon)
    ]
    clipped = unary_union(mainlands_and_islands).intersection(EUROPE_BOX)
    return clipped.buffer(EUROPE_COAST_BUFFER_DEGREES)


def is_mainland(polygon) -> bool:
    return polygon.bounds[1] < 60.0


def as_polygons(geometry) -> list:
    return [part for part in getattr(geometry, "geoms", [geometry]) if part.geom_type == "Polygon" and part.area > 0]


def simplify_level(level: str, outlines: dict[str, object]) -> dict[str, MultiPolygon]:
    """Neighbours of one level are simplified together, so their shared border stays the same line."""
    detail = DETAIL_BY_LEVEL[level]
    ids = list(outlines)
    simplified = shapely.coverage_simplify([outlines[region_id] for region_id in ids], detail.tolerance_degrees)
    result = {}
    for region_id, geometry in zip(ids, simplified):
        rounded = shapely.set_precision(geometry, 10 ** -detail.decimals)
        # Counter-clockwise outer rings, as GeoJSON (RFC 7946) wants them.
        polygons = [shapely.geometry.polygon.orient(polygon) for polygon in as_polygons(rounded)]
        result[region_id] = MultiPolygon(sorted(polygons, key=lambda polygon: -polygon.area))
    return result


def haversine_meters(lon1: float, lat1: float, lon2: float, lat2: float) -> float:
    phi1, phi2 = math.radians(lat1), math.radians(lat2)
    h = (math.sin((phi2 - phi1) / 2) ** 2
         + math.cos(phi1) * math.cos(phi2) * math.sin(math.radians(lon2 - lon1) / 2) ** 2)
    return 2 * EARTH_RADIUS_METERS * math.atan2(math.sqrt(h), math.sqrt(1 - h))


def diagonal_meters(outline: MultiPolygon | None) -> int:
    if outline is None:
        return round(math.pi * EARTH_RADIUS_METERS)
    west, south, east, north = outline.bounds
    return round(haversine_meters(west, south, east, north))


def rounded_coordinates(outline: MultiPolygon, decimals: int) -> list:
    return [
        [[[round(lon, decimals), round(lat, decimals)] for lon, lat in ring] for ring in polygon]
        for polygon in mapping(outline)["coordinates"]
    ]


def places_inside(places: dict, outline: MultiPolygon | None) -> list:
    contains = prep(outline).contains if outline else lambda _: True
    points = {tuple(round(value, 2) for value in feature["geometry"]["coordinates"][:2]) for feature in places["features"]}
    return [list(point) for point in sorted(points) if contains(Point(point))]


def build_seed(cache: Path | None) -> dict:
    with ThreadPoolExecutor() as pool:
        relations_job = pool.submit(load_osm_relations, cache)
        countries_job = pool.submit(cached_json, cache, COUNTRIES_FILE, f"{NATURAL_EARTH}/{COUNTRIES_FILE}")
        places_job = pool.submit(cached_json, cache, PLACES_FILE, f"{NATURAL_EARTH}/{PLACES_FILE}")
        relations, countries, places = relations_job.result(), countries_job.result(), places_job.result()

    exact_by_level: dict[str, dict[str, object]] = {}
    for region in REGIONS:
        if region.level == "WORLD":
            continue
        if region.osm_relation:
            check_official_code(region, relations[region.osm_relation])
            outline = relation_outline(relations[region.osm_relation])
        else:
            outline = europe_outline(countries)
        exact_by_level.setdefault(region.level, {})[region.id] = outline

    outlines = {
        region_id: outline
        for level, exact in exact_by_level.items()
        for region_id, outline in simplify_level(level, exact).items()
    }

    entries = []
    for region in REGIONS:
        outline = outlines.get(region.id)
        entry = {
            "id": region.id,
            "parentId": region.parent_id,
            "level": region.level,
            "names": dict(zip(("en", "de", "it"), region.names)),
            "diagonalMeters": diagonal_meters(outline),
            "outline": rounded_coordinates(outline, DETAIL_BY_LEVEL[region.level].decimals) if outline else None,
        }
        if region.level in ("WORLD", "CONTINENT"):
            entry["samplePoints"] = places_inside(places, outline)
        entries.append(entry)

    report_quality(exact_by_level, outlines, entries)
    return {"credits": CREDITS, "regions": entries}


def report_quality(exact_by_level: dict, outlines: dict[str, MultiPolygon], entries: list[dict]) -> None:
    exact = {region_id: outline for level in exact_by_level.values() for region_id, outline in level.items()}
    print(f"{'region':<12}{'polygons':>9}{'points':>8}{'KB':>7}{'diagonal km':>13}{'area error':>12}{'in parent':>11}{'samples':>9}")
    for entry in entries:
        outline = outlines.get(entry["id"])
        parent = exact.get(entry["parentId"])
        kilobytes = len(json.dumps(entry["outline"], separators=(",", ":"))) / 1024
        area_error = in_parent = ""
        if outline:
            if not outline.is_valid:
                raise SystemExit(f"Outline of {entry['id']} is invalid: {shapely.is_valid_reason(outline)}")
            area_error = f"{outline.symmetric_difference(exact[entry['id']]).area / exact[entry['id']].area:.2%}"
            if parent:
                in_parent = f"{exact[entry['id']].intersection(parent).area / exact[entry['id']].area:.1%}"
        points = shapely.get_num_coordinates(outline) if outline else 0
        polygons = len(outline.geoms) if outline else 0
        print(f"{entry['id']:<12}{polygons:>9}{points:>8}{kilobytes:>7.1f}{entry['diagonalMeters'] / 1000:>13.1f}"
              f"{area_error:>12}{in_parent:>11}{len(entry.get('samplePoints', [])):>9}")


def write_seed(seed: dict) -> None:
    """One line per region keeps the git diff of a new region readable."""
    lines = ",\n".join("    " + json.dumps(region, ensure_ascii=False, separators=(",", ":")) for region in seed["regions"])
    credits_json = json.dumps(seed["credits"], ensure_ascii=False)
    SEED_FILE.write_text(f'{{\n  "credits": {credits_json},\n  "regions": [\n{lines}\n  ]\n}}\n', encoding="utf-8")
    print(f"\n{SEED_FILE.relative_to(ROOT)}: {SEED_FILE.stat().st_size / 1024:.0f} KB")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--cache", type=Path)
    write_seed(build_seed(parser.parse_args().cache))


if __name__ == "__main__":
    main()
