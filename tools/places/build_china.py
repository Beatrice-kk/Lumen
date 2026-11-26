"""Build a Chinese administrative lookup from public polygons and GeoNames labels."""

import argparse
from collections import defaultdict
import gzip
import json
from pathlib import Path
import re
import struct
import unicodedata
from zipfile import ZipFile

from opencc import OpenCC
import shapefile
from shapely import make_valid
from shapely.geometry import Point, shape


ADMIN_SUFFIX = re.compile(
    r"(?:\s+(?:autonomous|banner|city|county|district|municipality|prefecture|"
    r"qu|shi|xian|qi|zizhiqu|zizhixian|zizhiqi))+$"
)
HAN_NAME = re.compile(r"[\u3400-\u9fff·]+")
COUNTY_SUFFIX = ("县", "区", "市", "旗", "特区", "林区")
CITY_SUFFIX = ("市", "州", "盟", "地区")
SCALE = 100_000


def normalized_name(name):
    ascii_name = unicodedata.normalize("NFKD", name).encode("ascii", "ignore").decode().lower()
    return re.sub(r"[^a-z]", "", ADMIN_SUFFIX.sub("", ascii_name.strip()))


def chinese_name(aliases, suffixes, simplify):
    names = {
        simplify.convert(alias) for alias in aliases
        if len(alias) >= 2 and HAN_NAME.fullmatch(alias)
    }
    full_names = {name for name in names if name.endswith(suffixes)}
    # Some bare names already end in a suffix character, for example 杭州 and 杭州市.
    full_names = {name for name in full_names if not any(name + suffix in full_names for suffix in suffixes)}
    if len(full_names) == 1:
        return full_names.pop()
    return None


def geonames(path):
    simplify = OpenCC("t2s")
    cities, counties = {}, defaultdict(list)
    with ZipFile(path) as archive, archive.open("CN.txt") as rows:
        for line in rows:
            fields = line.decode("utf-8").split("\t")
            kind = fields[7]
            if kind not in ("ADM2", "ADM3"):
                continue
            aliases = fields[3].split(",")
            parent = (fields[10], fields[11])
            if kind == "ADM2":
                name = chinese_name(aliases, CITY_SUFFIX, simplify)
                if name:
                    cities[parent] = name
                continue
            name = chinese_name(aliases, COUNTY_SUFFIX, simplify)
            if not name:
                continue
            point = Point(float(fields[5]), float(fields[4]))
            for alias in {normalized_name(word) for word in fields[1:3] + aliases} - {""}:
                counties[alias].append((name, parent, point))
    return cities, counties


def polygon_parts(geometry):
    if geometry.geom_type == "Polygon":
        if not geometry.is_empty and geometry.area > 0:
            yield geometry
    elif geometry.geom_type in ("MultiPolygon", "GeometryCollection"):
        for part in geometry.geoms:
            yield from polygon_parts(part)


def polygons(geometry):
    return list(polygon_parts(geometry if geometry.is_valid else make_valid(geometry)))


def provinces(path):
    names, features = {}, []
    with shapefile.Reader(path) as regions:
        for region in regions.iterShapeRecords(
            fields=["adm0_a3", "gn_a1_code", "name_zh"],
        ):
            label = region.record.as_dict()
            code = label["gn_a1_code"].removeprefix("CN.")
            if label["adm0_a3"] != "CHN" or not (code.isascii() and code.isdigit()):
                continue
            name = label["name_zh"]
            names[code] = name
            features.append(((name, "", ""), polygons(shape(region.shape.__geo_interface__))))
    return names, features


def county_features(county_path, province_names, cities, counties):
    all_features = json.loads(county_path.read_text(encoding="utf-8"))["features"]
    matched = []
    for feature in all_features:
        label = feature["properties"]["shapeName"]
        candidates = counties[normalized_name(label)]
        if not candidates:
            continue
        geometry = shape(feature["geometry"])
        if not geometry.is_valid:
            geometry = make_valid(geometry)
        # Romanized district names repeat across China. Accept only an exact alias which also
        # has its own GeoNames administrative point inside this boundary.
        matches = {(name, parent) for name, parent, point in candidates if geometry.covers(point)}
        if len(matches) != 1:
            continue
        county, parent = matches.pop()
        province = province_names.get(parent[0])
        if not province:
            continue
        city = cities.get(parent, "")
        if city == province:
            city = ""
        matched.append(((province, city, county), list(polygon_parts(geometry))))
    return matched, len(all_features)


def write_unsigned(output, value):
    while value >= 128:
        output.write(bytes([(value & 127) | 128]))
        value >>= 7
    output.write(bytes([value]))


def write_signed(output, delta):
    write_unsigned(output, delta * 2 if delta >= 0 else -delta * 2 - 1)


def write_ring(output, ring):
    coords = [tuple(round(v * SCALE) for v in pair[:2]) for pair in ring.coords[:-1]]
    compact = [pair for i, pair in enumerate(coords) if i == 0 or pair != coords[i - 1]]
    if len(set(compact)) < 3:
        return False
    write_unsigned(output, len(compact))
    prev_x, prev_y = 0, 0
    for x, y in compact:
        write_signed(output, x - prev_x)
        write_signed(output, y - prev_y)
        prev_x, prev_y = x, y
    return True


def encode_parts(parts):
    from io import BytesIO

    encoded = []
    for polygon in parts:
        outer = BytesIO()
        if not write_ring(outer, polygon.exterior):
            continue
        rings = [outer.getvalue()]
        for ring in polygon.interiors:
            inner = BytesIO()
            if write_ring(inner, ring):
                rings.append(inner.getvalue())
        part = BytesIO()
        write_unsigned(part, len(rings))
        for ring in rings:
            part.write(ring)
        encoded.append(part.getvalue())
    return encoded


def write_asset(path, features):
    encoded = [(labels, encode_parts(parts)) for labels, parts in features]
    encoded = [(labels, parts) for labels, parts in encoded if parts]
    with path.open("wb") as raw, gzip.GzipFile(filename="", fileobj=raw, mode="wb", mtime=0) as output:
        output.write(b"LCN1")
        write_unsigned(output, len(encoded))
        for labels, parts in encoded:
            for label in labels:
                value = label.encode("utf-8")
                write_unsigned(output, len(value))
                output.write(value)
            write_unsigned(output, len(parts))
            for part in parts:
                output.write(part)
    return len(encoded)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("natural_earth_adm1", type=Path)
    parser.add_argument("geoboundaries_adm3", type=Path)
    parser.add_argument("geonames_cn", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    province_names, province_features = provinces(args.natural_earth_adm1)
    cities, counties = geonames(args.geonames_cn)
    matched, total = county_features(args.geoboundaries_adm3, province_names, cities, counties)
    count = write_asset(args.output, province_features + matched)
    print(f"Provinces: {len(province_features)}; labeled county boundaries: {count - len(province_features)}/{total}")
    print(f"Prefecture names represented: {len({labels[:2] for labels, _ in matched if labels[1]})}")
    print(f"Asset: {args.output.stat().st_size:,} bytes")


if __name__ == "__main__":
    main()
