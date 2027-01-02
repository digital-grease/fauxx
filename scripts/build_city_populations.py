#!/usr/bin/env python3
"""
#421 offline preprocessing: fill the `population` field of city_coords.json.

Location Spoofing gives each persona a home city, drawn from its region in proportion to population,
so that most personas live where most people do. This developer tool (committed, not shipped) takes
the populations from Natural Earth's populated places (public domain): `pop_max`, which counts the
metropolitan area.

A city is matched to the place of the same name within 40 km, or failing that to the nearest place
within 8 km ("Bangalore" is "Bengaluru" there). Natural Earth has no entry for 27 of the cities,
small islands and a few suburbs of larger cities, and two entries that are not the city itself; they
take the round figures in ROUND_FIGURES. They are weights, not statistics. The script fails on a city
it cannot place rather than writing a partial asset.

Run:  python3 scripts/build_city_populations.py
Out:  app/src/main/assets/city_coords.json  (population filled in place)
"""
import hashlib
import json
import math
import os
import sys
import unicodedata
import urllib.request

URL = ("https://raw.githubusercontent.com/nvkelso/natural-earth-vector/v5.1.2/geojson/"
       "ne_10m_populated_places_simple.geojson")
SHA256 = "fd3fa867a320cbd5c5b6bb5bc550afeec2939fb2cef688e508007282a55ac42f"
ASSET = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets", "city_coords.json")

ROUND_FIGURES = {
    # Not in Natural Earth.
    "Anaheim, United States": 350_000, "Santa Ana, United States": 310_000, "Plano, United States": 290_000,
    "Henderson, United States": 320_000, "Chandler, United States": 280_000, "Pattaya, Thailand": 120_000,
    "Road Town, British Virgin Islands": 15_000, "Philipsburg, Sint Maarten": 2_000, "Chiba, Japan": 980_000,
    "Sakai, Japan": 820_000, "Karaganda, Kazakhstan": 500_000, "Ajman, United Arab Emirates": 490_000,
    "Yaren, Nauru": 1_000, "Mata-Utu, Wallis and Futuna": 1_000, "Midway Atoll, United States": 0,
    "Scarborough, Trinidad and Tobago": 17_000, "Charlotte Amalie, US Virgin Islands": 14_000,
    "Gustavia, Saint Barthélemy": 2_000, "Marigot, Saint Martin": 6_000, "St. Helier, Jersey": 36_000,
    "St. Peter Port, Guernsey": 19_000, "Ibiza, Spain": 50_000, "Nosy Be, Madagascar": 70_000,
    "Mahé, Seychelles": 80_000, "Jamestown, Saint Helena": 600, "Georgetown, Ascension Island": 450,
    "Edinburgh of the Seven Seas, Tristan da Cunha": 240,
    # The nearest entry is a small place beside it.
    "Saipan, Northern Mariana Islands": 48_000, "Mamoudzou, Mayotte": 71_000,
}


def plain(s):
    """Letters and digits only, without accents."""
    return "".join(c for c in unicodedata.normalize("NFKD", (s or "").lower()) if c.isalnum())


def km(lat1, lng1, lat2, lng2):
    a = (math.sin(math.radians(lat2 - lat1) / 2) ** 2 + math.cos(math.radians(lat1))
         * math.cos(math.radians(lat2)) * math.sin(math.radians(lng2 - lng1) / 2) ** 2)
    return 2 * 6371.0088 * math.asin(math.sqrt(a))


def population(city, places):
    if city["name"] in ROUND_FIGURES:
        return ROUND_FIGURES[city["name"]]
    near = sorted(
        ((km(city["lat"], city["lng"], lat, lng), i) for i, (lat, lng, _, _) in enumerate(places)
         if abs(lat - city["lat"]) < 0.6),
    )
    wanted = plain(city["name"].split(",")[0])
    for distance, i in near:
        if distance < 40 and wanted in places[i][2]:
            return places[i][3]
    if near and near[0][0] < 8:
        return places[near[0][1]][3]
    return None


def main():
    with urllib.request.urlopen(URL, timeout=60) as r:
        raw = r.read()
    if hashlib.sha256(raw).hexdigest() != SHA256:
        sys.exit("Natural Earth's file is not the one this was written for; check it, then update SHA256")
    places = [
        (f["geometry"]["coordinates"][1], f["geometry"]["coordinates"][0],
         {plain(f["properties"][k]) for k in ("name", "nameascii", "namealt")}, int(f["properties"]["pop_max"]))
        for f in json.loads(raw)["features"]
    ]
    with open(ASSET, encoding="utf-8") as f:
        cities = json.load(f)
    missing = []
    for city in cities:
        city["population"] = population(city, places)
        if city["population"] is None:
            missing.append(city["name"])
    if missing:
        sys.exit("No population for: " + "; ".join(missing))
    with open(ASSET, "w", encoding="utf-8") as f:
        json.dump(cities, f, ensure_ascii=False, indent=1)
        f.write("\n")
    print(f"{len(cities)} cities, {sum(c['population'] for c in cities):,} people")


if __name__ == "__main__":
    main()
