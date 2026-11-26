# Offline place names

`app/src/main/assets/places.tsv` is generated from [GeoNames](https://www.geonames.org/)
(CC BY 4.0) so Lumen can name photo locations without any network call.

Regenerate:

```sh
curl -O https://download.geonames.org/export/dump/cities5000.zip
curl -O https://download.geonames.org/export/dump/admin1CodesASCII.txt
unzip cities5000.zip
python3 build_places.py cities5000.txt ../../app/src/main/assets/places.tsv
```

Format: a header line `<regionCount>\t<placeCount>`, then one region (state/province) name per
line, then one place per line: `lat\tlon\tname\tregionIndex\tcountryCode`.

## Offline Chinese administration

The Simplified Chinese interface uses `app/src/main/assets/china-admin.lcnb`. It is a
modified database distributed under the [Open Database License 1.0](https://opendatacommons.org/licenses/odbl/1-0/).
The same machine-readable file is bundled in the app and kept in the repository.

| Input | Credit and revision | SHA-256 |
| --- | --- | --- |
| `NE-ADM1.zip` | [Natural Earth 1:10m admin-1](https://naturalearth.s3.amazonaws.com/10m_cultural/ne_10m_admin_1_states_provinces.zip), version 5.1.1, [public domain](https://www.naturalearthdata.com/about/terms-of-use/) | `efc59726337323058f9446210adc96673179cd344e053666ee3d28cb58ba2b05` |
| `CHN-ADM3.geojson` | [geoBoundaries gbOpen, CHN ADM3 snapshot](https://www.geoboundaries.org/data/snapshots/1c423398df24ddf6e730b116567d2181c9782778d0459c3f3b76ca2f9f12b6bc/gbOpen/CHN/ADM3/geoBoundaries-CHN-ADM3_simplified.geojson), ODbL 1.0, Lee Beryman and [© OpenStreetMap contributors](https://www.openstreetmap.org/copyright) | `9ba89add862d9fd54bc414f1ceaa30598b483a91b5905541b87d564319e04c40` |
| `CN.zip` | [GeoNames country extract](https://download.geonames.org/export/dump/CN.zip), retrieved 2026-11-26, [CC BY 4.0](https://www.geonames.org/about.html) | `7285b91d1c84bb3756fefad00e0d48c5a035d04ef3bc666c5850f890d9fc6f8c` |

```sh
python -m pip install 'Shapely==2.1.2' 'pyshp==3.0.3' 'opencc-python-reimplemented==0.1.7'
python build_china.py NE-ADM1.zip CHN-ADM3.geojson CN.zip ../../app/src/main/assets/china-admin.lcnb
```

The generator chooses 31 mainland provincial units by Natural Earth’s GeoNames codes. It matches
county polygons only if a GeoNames administrative point with the same normalized alias falls
inside the polygon. The prefecture name comes from that county's GeoNames parent code.
Unmatched counties remain unlabeled. Boundaries are historical and simplified, so labels can
be coarse or unavailable around borders and places that have changed. The global GeoNames
gazetteer continues to serve places outside this coverage. The data describes administrative
areas and contains no street, address, or POI claims.

The gzip stream begins with `LCN1` followed by an unsigned base-128 feature count. Each
feature has three length-prefixed UTF-8 labels (province, prefecture, county), then multipart
polygons. Each part encodes a ring count and one ring of quantized longitude/latitude pairs for
the exterior, then any holes. Quantization uses 100,000 units per degree. Per-axis deltas start
at zero for each ring, use ZigZag encoding, and are stored as base-128 integers. Coordinates are
WGS-84. The app indexes polygons in one-degree cells on first use.

## Offline map outline

Places uses Natural Earth's public-domain [1:110m land](https://naturalearth.s3.amazonaws.com/110m_physical/ne_110m_land.zip)
when online maps are off or the provider fails. Version 4.1.0, SHA-256
`1926c621afd6ac67c3f36639bb1236134a48d82226dc675d3e3df53d02d2a3de`.
Generate the GeoJSON with `python build_land.py NE-land.zip ../../app/src/main/assets/places-world.geojson`.
