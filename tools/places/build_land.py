"""Convert Natural Earth's public-domain 1:110m land to the local map fallback."""

import json
import sys
from pathlib import Path

import shapefile
from shapely import orient_polygons, set_precision
from shapely.geometry import mapping, shape


def main():
    source, output = map(Path, sys.argv[1:])
    with shapefile.Reader(source) as reader:
        features = []
        for outline in reader.iterShapes():
            geometry = orient_polygons(set_precision(shape(outline.__geo_interface__), 0.0001))
            if not geometry.is_empty:
                features.append({"type": "Feature", "geometry": mapping(geometry), "properties": {}})
    output.write_text(
        json.dumps({"type": "FeatureCollection", "features": features}, separators=(",", ":")),
        encoding="utf-8",
    )


if __name__ == "__main__":
    main()
