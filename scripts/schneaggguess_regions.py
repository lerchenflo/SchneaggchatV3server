#!/usr/bin/env python3
"""Build the seed files of the game Schneaggguess in src/main/resources/seed:

  schneaggguess_regions.json       the regions with their outlines
  schneaggguess_settlements.json   the towns and villages photos are taken from

Usage: python3 scripts/schneaggguess_regions.py [--cache DIR] [--osm-files DIR]

  --cache DIR       keep the downloads in DIR and reuse them on the next run
  --osm-files DIR   folder with OpenStreetMap files of whole countries from download.geofabrik.de
                    (e.g. austria-latest.osm.pbf), only read; countries without a file come from Overpass

Needs Python >= 3.10 and shapely >= 2.1, with --osm-files also osmium
(python3 -m venv venv && venv/bin/pip install shapely osmium).

A new region: add a line to REGIONS with its official code and its OpenStreetMap relation id, run the
script, release the server. The app needs no update.
"""

import argparse
import io
import json
import math
import random
import sys
import time
import urllib.parse
import urllib.request
import zipfile
from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
from pathlib import Path

import shapely
from shapely.affinity import scale
from shapely.geometry import LineString, MultiPolygon, Point, Polygon, box, mapping, shape
from shapely.ops import polygonize, unary_union
from shapely.prepared import prep

ROOT = Path(__file__).resolve().parent.parent
SEED_DIR = ROOT / "src" / "main" / "resources" / "seed"
REGIONS_FILE = SEED_DIR / "schneaggguess_regions.json"
SETTLEMENTS_FILE = SEED_DIR / "schneaggguess_settlements.json"

USER_AGENT = "region-outline-builder"
# Tried in turn: each of them is often too busy to answer
OVERPASS_SERVERS = [
    "https://overpass-api.de/api/interpreter",
    "https://overpass.private.coffee/api/interpreter",
    "https://overpass.kumi.systems/api/interpreter",
]
NATURAL_EARTH = "https://raw.githubusercontent.com/nvkelso/natural-earth-vector/v5.1.2/geojson"
COUNTRIES_FILE = "ne_50m_admin_0_countries.geojson"
DETAILED_COUNTRIES_FILE = "ne_10m_admin_0_countries.geojson"
GEONAMES = "https://download.geonames.org/export/dump/cities1000.zip"
PLACES_FILE = "ne_10m_populated_places_simple.geojson"

DOWNLOAD_ATTEMPTS = 12
DOWNLOAD_MAX_WAIT_SECONDS = 30
DOWNLOAD_TIMEOUT_SECONDS = 90

# Same radius as GeoUtils on the server.
EARTH_RADIUS_METERS = 6_371_000.0

CREDITS = [
    "Region outlines: © OpenStreetMap contributors, Open Database License (ODbL)",
    "Towns and villages of Austria: © OpenStreetMap contributors, Open Database License (ODbL)",
    "Towns of the other countries: GeoNames (geonames.org), CC BY 4.0",
    "Outlines of the continents and of the countries other than Austria and Liechtenstein, sample points of World and continents: Natural Earth, public domain",
]
SETTLEMENT_CREDITS = [
    "Settlements: © OpenStreetMap contributors, Open Database License (ODbL)",
]

# West of the Azores to the Urals, south of Crete to the North Cape: cuts off overseas territories.
EUROPE_BOX = box(-25.0, 34.5, 60.0, 72.0)
# Arctic islands (Svalbard, Franz Josef Land, Novaya Zemlya) would only stretch the diagonal.
EUROPE_MAX_ISLAND_LATITUDE = 72.0
# The simplified coast must not leave harbours and beaches outside of the outline.
EUROPE_COAST_BUFFER_DEGREES = 0.05


# Regions with exact settlement outlines; they count for every region below them too.
SETTLEMENT_REGIONS = ["AT-8", "LI"]
# Too big for outlines: photos are searched around the towns and villages instead.
OSM_PLACE_REGIONS = ["AT"]
# Names of the files in --osm-files, by country code
OSM_FILES = {
    "AT": "austria-latest.osm.pbf",
    "LI": "liechtenstein-latest.osm.pbf",
}

SETTLEMENT_LANDUSE = "residential|commercial|retail|industrial"
# Joins quarters across streets, rivers and small parks, and leaves a rim for the streets at the edge.
SETTLEMENT_JOIN_METERS = 100
SETTLEMENT_RIM_METERS = 50
# Towns and villages, no hamlets, farms or alps.
SETTLEMENT_MIN_SQUARE_METERS = 250_000
# Parks, schools and sports grounds inside a town belong to it.
SETTLEMENT_MAX_GAP_SQUARE_METERS = 100_000
SETTLEMENT_TOLERANCE_METERS = 25
SETTLEMENT_DECIMALS = 5


@dataclass(frozen=True)
class Region:
    id: str
    parent_id: str | None
    level: str
    names: tuple[str, str, str]  # en, de, it
    osm_relation: int | None = None


@dataclass(frozen=True)
class NaturalEarthArea:
    """Outline of a big region: countries of Natural Earth, cut to [clip]."""
    clip: object
    tolerance_degrees: float
    coast_buffer_degrees: float


# Places with fewer people only count where an area has no town
TOWN_MIN_POPULATION = 5000
# Quarters of a city, and places nobody lives in any more
GEONAMES_NO_TOWN = {"PPLX", "PPLH", "PPLCH", "PPLQ", "PPLW"}
# Enough for variety; a pool holds 1 to 3 photos per area anyway (S27)
TOWNS_PER_AREA = 10
AREAS_PER_DIAGONAL = 25
# Islands below this share of the whole region only make the outline bigger
MIN_ISLAND_SHARE = 0.0002
# On a continent islands of the size of Oahu (Honolulu) stay
CONTINENT_MIN_ISLAND_SQUARE_DEGREES = 0.3
# Twice the tolerance, so simplifying cuts off no city at the coast (Rio)
CONTINENT_COAST_BUFFER_DEGREES = 0.1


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
    "TOWN": OutlineDetail(0.0, 5),  # cut from the settlements, which are simplified already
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

BIG_REGIONS = [
    Region("asia", "world", "CONTINENT", ("Asia", "Asien", "Asia")),
    Region("africa", "world", "CONTINENT", ("Africa", "Afrika", "Africa")),
    Region("north-america", "world", "CONTINENT", ("North America", "Nordamerika", "America del Nord")),
    Region("south-america", "world", "CONTINENT", ("South America", "Südamerika", "America del Sud")),
    Region("oceania", "world", "CONTINENT", ("Oceania", "Ozeanien", "Oceania")),
    Region("LI", "europe", "COUNTRY", ("Liechtenstein", "Liechtenstein", "Liechtenstein"), 1155955),
    Region("IT", "europe", "COUNTRY", ("Italy", "Italien", "Italia")),
    Region("DE", "europe", "COUNTRY", ("Germany", "Deutschland", "Germania")),
    Region("CH", "europe", "COUNTRY", ("Switzerland", "Schweiz", "Svizzera")),
    Region("SI", "europe", "COUNTRY", ("Slovenia", "Slowenien", "Slovenia")),
    Region("HU", "europe", "COUNTRY", ("Hungary", "Ungarn", "Ungheria")),
    Region("SK", "europe", "COUNTRY", ("Slovakia", "Slowakei", "Slovacchia")),
    Region("CZ", "europe", "COUNTRY", ("Czechia", "Tschechien", "Cechia")),
    Region("FR", "europe", "COUNTRY", ("France", "Frankreich", "Francia")),
    Region("ES", "europe", "COUNTRY", ("Spain", "Spanien", "Spagna")),
    Region("PT", "europe", "COUNTRY", ("Portugal", "Portugal", "Portogallo")),
    Region("GB", "europe", "COUNTRY", ("United Kingdom", "Vereinigtes Königreich", "Regno Unito")),
    Region("IE", "europe", "COUNTRY", ("Ireland", "Irland", "Irlanda")),
    Region("NL", "europe", "COUNTRY", ("Netherlands", "Niederlande", "Paesi Bassi")),
    Region("BE", "europe", "COUNTRY", ("Belgium", "Belgien", "Belgio")),
    Region("PL", "europe", "COUNTRY", ("Poland", "Polen", "Polonia")),
    Region("HR", "europe", "COUNTRY", ("Croatia", "Kroatien", "Croazia")),
    Region("GR", "europe", "COUNTRY", ("Greece", "Griechenland", "Grecia")),
    Region("DK", "europe", "COUNTRY", ("Denmark", "Dänemark", "Danimarca")),
    Region("SE", "europe", "COUNTRY", ("Sweden", "Schweden", "Svezia")),
    Region("NO", "europe", "COUNTRY", ("Norway", "Norwegen", "Norvegia")),
    Region("FI", "europe", "COUNTRY", ("Finland", "Finnland", "Finlandia")),
    Region("US", "north-america", "COUNTRY", ("USA", "USA", "Stati Uniti")),
    Region("CA", "north-america", "COUNTRY", ("Canada", "Kanada", "Canada")),
    Region("BR", "south-america", "COUNTRY", ("Brazil", "Brasilien", "Brasile")),
    Region("JP", "asia", "COUNTRY", ("Japan", "Japan", "Giappone")),
    Region("AU", "oceania", "COUNTRY", ("Australia", "Australien", "Australia")),
]


def european_country(clip=EUROPE_BOX) -> NaturalEarthArea:
    return NaturalEarthArea(clip, 0.01, 0.01)


# The boxes cut off overseas areas and everything beyond the 180° meridian, which outlines must not cross.
NATURAL_EARTH_AREAS = {
    "asia": NaturalEarthArea(box(25, -12, 180, 72), 0.05, CONTINENT_COAST_BUFFER_DEGREES),
    "africa": NaturalEarthArea(box(-26, -36, 64, 38), 0.05, CONTINENT_COAST_BUFFER_DEGREES),
    "north-america": NaturalEarthArea(box(-170, 5, -50, 72), 0.05, CONTINENT_COAST_BUFFER_DEGREES),
    "south-america": NaturalEarthArea(box(-82, -56, -34, 13), 0.05, CONTINENT_COAST_BUFFER_DEGREES),
    "oceania": NaturalEarthArea(box(112, -48, 180, 21), 0.05, CONTINENT_COAST_BUFFER_DEGREES),
    **{country: european_country() for country in "IT DE CH SI HU SK CZ FR ES PT GB IE NL BE PL HR GR DK SE FI".split()},
    "NO": european_country(box(4, 57, 32, 72)),  # without Jan Mayen and Svalbard
    "US": NaturalEarthArea(box(-125, 24, -66, 50), 0.03, 0.01),  # the 48 states on the mainland
    "CA": NaturalEarthArea(box(-142, 41, -52, 72), 0.03, 0.01),
    "BR": NaturalEarthArea(box(-74, -34, -34, 6), 0.03, 0.01),
    "JP": NaturalEarthArea(box(122, 24, 146, 46), 0.02, 0.01),
    "AU": NaturalEarthArea(box(112, -44, 154, -10), 0.03, 0.01),
}
# Natural Earth counts all of Russia to Europe and French Guiana to France.
RUSSIA_IN_ASIA = box(60, 40, 180, 72)
FRENCH_GUIANA = box(-55, 1.5, -51, 6.5)

CITIES = {"Bludenz", "Bregenz", "Dornbirn", "Feldkirch", "Hohenems"}


def town_of(municipality: Region) -> Region:
    """The main town of a municipality as a region of its own: no mountains, forests or outlying villages."""
    kinds = ("city", "Stadt", "città") if municipality.names[1] in CITIES else ("town", "Ort", "paese")
    names = tuple(f"{name} ({kind})" for name, kind in zip(municipality.names, kinds))
    return Region(f"{municipality.id}-TOWN", municipality.id, "TOWN", names)


REGIONS += [town_of(region) for region in REGIONS if region.level == "MUNICIPALITY"] + BIG_REGIONS


def download(urls: list[str], parse, form: dict | None = None):
    """What [parse] makes of the answer; when it raises a ValueError, the download is tried again."""
    body = urllib.parse.urlencode(form).encode() if form else None
    for attempt in range(1, DOWNLOAD_ATTEMPTS + 1):
        url = urls[(attempt - 1) % len(urls)]
        try:
            request = urllib.request.Request(url, data=body, headers={"User-Agent": USER_AGENT})
            with urllib.request.urlopen(request, timeout=DOWNLOAD_TIMEOUT_SECONDS) as response:
                return parse(response.read())
        # ValueError: a busy Overpass server also answers 200 with an error page
        except (OSError, ValueError) as error:
            if attempt == DOWNLOAD_ATTEMPTS:
                raise
            wait_seconds = min(2 ** attempt, DOWNLOAD_MAX_WAIT_SECONDS)
            print(f"{url}: {error}, next try in {wait_seconds} s", file=sys.stderr)
            time.sleep(wait_seconds)
    raise AssertionError("unreachable")


def overpass_answer(content: bytes) -> dict:
    answer = json.loads(content)
    # Overpass answers 200 with a part of the data when a query runs out of time or memory
    if "remark" in answer:
        raise ValueError(answer["remark"])
    return answer


def cached(cache: Path | None, name: str, load) -> dict:
    if cache and (cache / name).exists():
        return json.loads((cache / name).read_bytes())
    content = load()
    if cache:
        cache.mkdir(parents=True, exist_ok=True)
        (cache / name).write_text(json.dumps(content), encoding="utf-8")
    return content


def natural_earth(cache: Path | None, name: str) -> dict:
    return cached(cache, name, lambda: download([f"{NATURAL_EARTH}/{name}"], json.loads))


def overpass(cache: Path | None, name: str, query: str) -> list[dict]:
    return cached(cache, name, lambda: download(OVERPASS_SERVERS, overpass_answer, {"data": query}))["elements"]


def osm_file(osm_files: Path | None, region_id: str) -> Path | None:
    """The file of the country [region_id] lies in, null when there is none."""
    name = OSM_FILES.get(region_id.split("-")[0])
    return osm_files / name if osm_files and name and (osm_files / name).exists() else None


def places_in_file(file: Path, kinds: list[str]) -> dict:
    """Like the answer of an Overpass query for the nodes with one of these place tags."""
    import osmium

    print(f"Reading the places of {file.name}", file=sys.stderr)
    wanted = osmium.filter.TagFilter(*(("place", kind) for kind in kinds))
    nodes = osmium.FileProcessor(str(file), osmium.osm.NODE).with_filter(wanted)
    return {"elements": [{"type": "node", "id": node.id, "lat": node.lat, "lon": node.lon} for node in nodes]}


def landuse_in_file(file: Path, outline) -> dict:
    """Like the answer of an Overpass query for the settlement land use in [outline], every area as a relation."""
    import osmium

    print(f"Reading the land use of {file.name}", file=sys.stderr)

    def member(role: str, ring) -> dict:
        return {"type": "way", "role": role, "geometry": [{"lat": node.lat, "lon": node.lon} for node in ring]}

    wanted = osmium.filter.TagFilter(*(("landuse", kind) for kind in SETTLEMENT_LANDUSE.split("|")))
    elements = []
    for area in osmium.FileProcessor(str(file)).with_areas(wanted).with_filter(wanted):
        if not area.is_area():
            continue
        members = []
        for ring in area.outer_rings():
            members.append(member("outer", ring))
            members += [member("inner", hole) for hole in area.inner_rings(ring)]
        element = {"type": "relation", "id": area.orig_id(), "members": members}
        if relation_outline(element).intersects(outline):
            elements.append(element)
    return {"elements": elements}


def geonames_towns(content: bytes) -> dict[str, list[dict]]:
    """By country code."""
    with zipfile.ZipFile(io.BytesIO(content)) as archive:
        lines = archive.read("cities1000.txt").decode("utf-8").splitlines()
    towns = defaultdict(list)
    for columns in (line.split("\t") for line in lines):
        lat, lon, kind, country, population = columns[4], columns[5], columns[7], columns[8], columns[14]
        if country in NATURAL_EARTH_AREAS and kind not in GEONAMES_NO_TOWN:
            towns[country].append({"lat": float(lat), "lon": float(lon), "population": int(population or 0)})
    return towns


def load_towns(cache: Path | None) -> dict[str, list[dict]]:
    return cached(cache, "geonames_towns.json", lambda: download([GEONAMES], geonames_towns))


def load_osm(cache: Path | None, osm_files: Path | None) -> tuple[dict[int, dict], dict[str, list[dict]], dict[str, list[dict]]]:
    relations = load_osm_relations(cache)
    return relations, load_osm_landuse(cache, osm_files, relations), load_osm_places(cache, osm_files)


def osm_relation_of(region_id: str) -> int:
    return next(region.osm_relation for region in REGIONS if region.id == region_id)


def osm_area_id(region_id: str) -> int:
    return 3_600_000_000 + osm_relation_of(region_id)


def load_osm_landuse(cache: Path | None, osm_files: Path | None, relations: dict[int, dict]) -> dict[str, list[dict]]:
    def load(region_id: str) -> list[dict]:
        name = f"osm_landuse_{region_id}.json"
        if file := osm_file(osm_files, region_id):
            outline = relation_outline(relations[osm_relation_of(region_id)])
            return cached(cache, name, lambda: landuse_in_file(file, outline))["elements"]
        return overpass(
            cache, name,
            f'[out:json][timeout:80];area({osm_area_id(region_id)})->.region;'
            f'(way(area.region)[landuse~"^({SETTLEMENT_LANDUSE})$"];'
            f'rel(area.region)[type=multipolygon][landuse~"^({SETTLEMENT_LANDUSE})$"];);out geom;',
        )

    return {region_id: load(region_id) for region_id in SETTLEMENT_REGIONS}


def load_osm_places(cache: Path | None, osm_files: Path | None) -> dict[str, list[dict]]:
    def load(region_id: str) -> list[dict]:
        name = f"osm_places_{region_id}.json"
        if file := osm_file(osm_files, region_id):
            return cached(cache, name, lambda: places_in_file(file, ["city", "town", "village"]))["elements"]
        return overpass(
            cache, name,
            f'[out:json][timeout:80];area({osm_area_id(region_id)})->.region;'
            f'node(area.region)[place~"^(city|town|village)$"];out skel;',
        )

    return {region_id: load(region_id) for region_id in OSM_PLACE_REGIONS}


def load_osm_relations(cache: Path | None) -> dict[int, dict]:
    ids = sorted(region.osm_relation for region in REGIONS if region.osm_relation)
    query = f"[out:json][timeout:60];rel(id:{','.join(map(str, ids))});out geom;"
    cache_name = f"osm_{'_'.join(map(str, ids))}.json"
    relations = {element["id"]: element for element in overpass(cache, cache_name, query)}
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


def natural_earth_outline(region: Region, countries: dict, detailed_countries: dict) -> MultiPolygon:
    area = NATURAL_EARTH_AREAS[region.id]

    def parts(features: dict, wanted) -> list:
        return [shape(feature["geometry"]).buffer(0) for feature in features["features"] if wanted(feature["properties"])]

    if region.level == "COUNTRY":
        shapes = parts(detailed_countries, lambda country: country["ISO_A2_EH"] == region.id)
    else:
        shapes = parts(countries, lambda country: country["CONTINENT"] == region.names[0] and country["ISO_A2_EH"] != "GL")
        if region.id == "asia":
            shapes += [part.intersection(RUSSIA_IN_ASIA) for part in parts(countries, lambda country: country["ISO_A2_EH"] == "RU")]
        if region.id == "south-america":
            shapes += [part.intersection(FRENCH_GUIANA) for part in parts(countries, lambda country: country["ISO_A2_EH"] == "FR")]
    if not shapes:
        raise SystemExit(f"Natural Earth has no country for {region.id}")

    whole = unary_union(shapes).intersection(area.clip).buffer(area.coast_buffer_degrees).simplify(area.tolerance_degrees)
    rounded = shapely.set_precision(whole.intersection(box(-180, -90, 180, 90)), 10 ** -DETAIL_BY_LEVEL["CONTINENT"].decimals)
    polygons = [Polygon(polygon.exterior) for polygon in as_polygons(rounded)] if region.level == "CONTINENT" else as_polygons(rounded)
    min_island = rounded.area * MIN_ISLAND_SHARE
    if region.level == "CONTINENT":
        min_island = min(min_island, CONTINENT_MIN_ISLAND_SQUARE_DEGREES)
    kept = [polygon for polygon in polygons if polygon.area >= min_island]
    return MultiPolygon([shapely.geometry.polygon.orient(polygon) for polygon in sorted(kept, key=lambda polygon: -polygon.area)])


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


def decimals_of(region: Region) -> int:
    return DETAIL_BY_LEVEL["CONTINENT" if region.id in NATURAL_EARTH_AREAS else region.level].decimals


def places_inside(places: dict, outline: MultiPolygon | None) -> list:
    contains = prep(outline).contains if outline else lambda _: True
    points = {tuple(round(value, 2) for value in feature["geometry"]["coordinates"][:2]) for feature in places["features"]}
    return [list(point) for point in sorted(points) if contains(Point(point))]


def osm_places_inside(nodes: list[dict], outline: MultiPolygon) -> list:
    """Three decimals (about 100 m): the search box around a village is only 2 km wide."""
    contains = prep(outline).contains
    points = {(round(node["lon"], 3), round(node["lat"], 3)) for node in nodes}
    return [list(point) for point in sorted(points) if contains(Point(point))]


def spread_towns(towns: list[dict], outline: MultiPolygon, diagonal: int) -> list:
    """Up to TOWNS_PER_AREA random ones per area of the server's grid, so crowded areas don't fill the seed."""
    cell_degrees = diagonal / AREAS_PER_DIAGONAL / (math.pi * EARTH_RADIUS_METERS / 180)

    def by_area(places: list[dict]) -> dict[tuple, list]:
        areas = defaultdict(list)
        for lon, lat in osm_places_inside(places, outline):
            row = math.floor(lat / cell_degrees)
            column = math.floor(lon * math.cos(math.radians((row + 0.5) * cell_degrees)) / cell_degrees)
            areas[row, column].append([lon, lat])
        return areas

    chosen = by_area(towns) | by_area([town for town in towns if town["population"] >= TOWN_MIN_POPULATION])
    chooser = random.Random(0)  # the same seed file from the same data
    return sorted(point for points in chosen.values() for point in chooser.sample(points, min(len(points), TOWNS_PER_AREA)))


def landuse_polygon(element: dict):
    if element["type"] == "relation":
        return relation_outline(element)
    points = [(point["lon"], point["lat"]) for point in element["geometry"]]
    return Polygon(points).buffer(0) if len(points) >= 4 and points[0] == points[-1] else Polygon()


def settlement_outlines(landuse: list[dict]) -> list[Polygon]:
    """Towns and villages, the biggest first."""
    land = unary_union([landuse_polygon(element) for element in landuse])
    # Buffers and areas in meters: degrees scaled at the middle latitude, exact enough for one state
    meters_per_degree = math.pi * EARTH_RADIUS_METERS / 180
    x_scale = meters_per_degree * math.cos(math.radians((land.bounds[1] + land.bounds[3]) / 2))
    in_meters = scale(land, x_scale, meters_per_degree, origin=(0, 0))

    joined = in_meters.buffer(SETTLEMENT_JOIN_METERS).buffer(SETTLEMENT_RIM_METERS - SETTLEMENT_JOIN_METERS)
    settlements = []
    for polygon in sorted(as_polygons(joined), key=lambda part: -part.area):
        if polygon.area < SETTLEMENT_MIN_SQUARE_METERS:
            continue
        gaps = [ring for ring in polygon.interiors if Polygon(ring).area > SETTLEMENT_MAX_GAP_SQUARE_METERS]
        simplified = Polygon(polygon.exterior, gaps).simplify(SETTLEMENT_TOLERANCE_METERS)
        in_degrees = scale(simplified, 1 / x_scale, 1 / meters_per_degree, origin=(0, 0))
        rounded = shapely.set_precision(in_degrees, 10 ** -SETTLEMENT_DECIMALS)
        settlements += [shapely.geometry.polygon.orient(part) for part in as_polygons(rounded)]
    return settlements


def town_outline(settlements: list[Polygon], municipality: MultiPolygon) -> MultiPolygon:
    """The biggest settlement inside the municipality, without gaps, so a guess counts anywhere in the town."""
    parts = [part for settlement in settlements for part in as_polygons(settlement.intersection(municipality))]
    biggest = max(parts, key=lambda part: part.area)
    rounded = shapely.set_precision(Polygon(biggest.exterior), 10 ** -DETAIL_BY_LEVEL["TOWN"].decimals)
    return MultiPolygon([shapely.geometry.polygon.orient(max(as_polygons(rounded), key=lambda part: part.area))])


def build_seeds(cache: Path | None, osm_files: Path | None) -> tuple[dict, dict]:
    with ThreadPoolExecutor() as pool:
        osm_job = pool.submit(load_osm, cache, osm_files)
        countries_job = pool.submit(natural_earth, cache, COUNTRIES_FILE)
        detailed_job = pool.submit(natural_earth, cache, DETAILED_COUNTRIES_FILE)
        places_job = pool.submit(natural_earth, cache, PLACES_FILE)
        towns_job = pool.submit(load_towns, cache)
        (relations, landuse, osm_places), country_towns = osm_job.result(), towns_job.result()
        countries, detailed_countries, places = countries_job.result(), detailed_job.result(), places_job.result()

    exact_by_level: dict[str, dict[str, object]] = {}
    for region in REGIONS:
        if region.level in ("WORLD", "TOWN") or region.id in NATURAL_EARTH_AREAS:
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

    settlements = {region_id: settlement_outlines(landuse[region_id]) for region_id in SETTLEMENT_REGIONS}
    all_settlements = [polygon for polygons in settlements.values() for polygon in polygons]
    towns = {region.id: town_outline(all_settlements, outlines[region.parent_id]) for region in REGIONS if region.level == "TOWN"}
    big = {region.id: natural_earth_outline(region, countries, detailed_countries) for region in REGIONS if region.id in NATURAL_EARTH_AREAS}
    outlines |= towns | big
    exact_by_level |= {"TOWN": towns, "NATURAL_EARTH": big}

    entries = []
    for region in REGIONS:
        outline = outlines.get(region.id)
        entry = {
            "id": region.id,
            "parentId": region.parent_id,
            "level": region.level,
            "names": dict(zip(("en", "de", "it"), region.names)),
            "diagonalMeters": diagonal_meters(outline),
            "outline": rounded_coordinates(outline, decimals_of(region)) if outline else None,
        }
        if region.level in ("WORLD", "CONTINENT"):
            entry["samplePoints"] = places_inside(places, outline)
        elif region.id in OSM_PLACE_REGIONS:
            entry["samplePoints"] = osm_places_inside(osm_places[region.id], outline)
        elif region.level == "COUNTRY" and region.id not in SETTLEMENT_REGIONS:
            entry["samplePoints"] = spread_towns(country_towns[region.id], outline, entry["diagonalMeters"])
        entries.append(entry)

    report_quality(exact_by_level, outlines, entries)
    report_settlements(settlements, outlines)
    return {"credits": CREDITS, "regions": entries}, {"credits": SETTLEMENT_CREDITS, "settlements": settlements}


def report_quality(exact_by_level: dict, outlines: dict[str, MultiPolygon], entries: list[dict]) -> None:
    exact = {region_id: outline for level in exact_by_level.values() for region_id, outline in level.items()}
    print(f"{'region':<16}{'polygons':>9}{'points':>8}{'KB':>7}{'diagonal km':>13}{'area error':>12}{'in parent':>11}{'samples':>9}")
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
        print(f"{entry['id']:<16}{polygons:>9}{points:>8}{kilobytes:>7.1f}{entry['diagonalMeters'] / 1000:>13.1f}"
              f"{area_error:>12}{in_parent:>11}{len(entry.get('samplePoints', [])):>9}")


def report_settlements(settlements: dict[str, list[Polygon]], outlines: dict[str, MultiPolygon]) -> None:
    for region_id, polygons in settlements.items():
        built_up = unary_union(polygons)
        print(f"\n{region_id}: {len(polygons)} settlements, share of each region:")
        for region in REGIONS:
            if region.id == region_id or region.id.startswith(f"{region_id}-"):
                inside = outlines[region.id].intersection(built_up)
                print(f"  {region.id:<16}{region.names[1]:<20}{inside.area / outlines[region.id].area:>6.0%}")


def one_per_line(values: list, indent: str) -> str:
    """Keeps the git diff of a new region or settlement readable."""
    return ",\n".join(indent + json.dumps(value, ensure_ascii=False, separators=(",", ":")) for value in values)


def write_file(file: Path, content: str) -> None:
    file.write_text(content, encoding="utf-8")
    print(f"{file.relative_to(ROOT)}: {file.stat().st_size / 1024:.0f} KB")


def write_seeds(regions: dict, settlements: dict) -> None:
    print()
    credits_json = json.dumps(regions["credits"], ensure_ascii=False)
    write_file(REGIONS_FILE, f'{{\n  "credits": {credits_json},\n  "regions": [\n{one_per_line(regions["regions"], "    ")}\n  ]\n}}\n')

    credits_json = json.dumps(settlements["credits"], ensure_ascii=False)
    by_region = ",\n".join(
        f'    "{region_id}": [\n{one_per_line(rounded_coordinates(MultiPolygon(polygons), SETTLEMENT_DECIMALS), "      ")}\n    ]'
        for region_id, polygons in settlements["settlements"].items()
    )
    write_file(SETTLEMENTS_FILE, f'{{\n  "credits": {credits_json},\n  "settlements": {{\n{by_region}\n  }}\n}}\n')


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--cache", type=Path)
    parser.add_argument("--osm-files", type=Path)
    args = parser.parse_args()
    write_seeds(*build_seeds(args.cache, args.osm_files))


if __name__ == "__main__":
    main()
