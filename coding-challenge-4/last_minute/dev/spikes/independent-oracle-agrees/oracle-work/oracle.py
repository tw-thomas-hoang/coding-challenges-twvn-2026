#!/usr/bin/env python3
"""Reference quote engine. Usage: python3 oracle.py [data_directory]."""

import csv
import heapq
import json
import re
import sys
import unicodedata
from bisect import bisect_right
from dataclasses import dataclass
from datetime import date
from decimal import Decimal
from fractions import Fraction
from functools import lru_cache
from pathlib import Path


PREFIX = re.compile(
    r"^(?:thành phố|thị trấn|thị xã|tỉnh|quận|huyện|phường|xã|tp|tx|tt|q|h|p|x)[ .]+"
)
QUOTE_FIELDS = (
    "lane", "chargeable_g", "base", "surcharge", "total", "distance_km",
    "pickup_date", "promised_date",
)


@lru_cache(maxsize=8192)
def normalize(name):
    """Apply the common name comparison rules, removing at most one prefix."""
    name = " ".join(unicodedata.normalize("NFC", name).split()).casefold()
    return PREFIX.sub("", name, count=1)


def positive_integer(value):
    """Return an exact positive integer, or None for an invalid JSON value."""
    if isinstance(value, bool) or not isinstance(value, (int, float, Decimal)):
        return None
    if isinstance(value, Decimal) and not value.is_finite():
        return None
    if value <= 0:
        return None
    try:
        integer = int(value)
    except (ValueError, OverflowError):
        return None
    return integer if value == integer else None


def chargeable_weight(weight, dimensions):
    if not dimensions:
        return weight
    length, width, height = dimensions
    return max(weight, (length * width * height + 4) // 5)


def base_fee(weight, fees, lane):
    extra = max(0, weight - fees["first_block_g"])
    blocks = (extra + fees["extra_block_g"] - 1) // fees["extra_block_g"]
    return lane["first_block"] + blocks * lane["per_extra_block"]


def fuel_surcharge(base, fees, board, vehicle):
    settings = fees["fuel"][vehicle]
    steps = max(0, (board[settings["type"]] - settings["reference_price"]) // 1000)
    percent = min(fees["cap_percent"], steps * fees["surcharge_percent_per_step"])
    return int(base * percent // 100)


def rounded_total(base, surcharge):
    return (base + surcharge + 500) // 1000 * 1000


class Boards:
    """The same effective-date lookup for fuel and capacity boards."""

    def __init__(self, boards):
        self.boards = sorted(boards, key=lambda board: board["effective_from"])
        self.days = [date.fromisoformat(board["effective_from"]).toordinal()
                     for board in self.boards]

    def on(self, day):
        index = bisect_right(self.days, day) - 1
        return self.boards[index] if index >= 0 else None


@dataclass(frozen=True)
class Address:
    province: str
    district: str
    ward: str
    depot: str
    old_format: bool


class Oracle:
    def __init__(self, data_directory="./data"):
        directory = Path(data_directory)

        def read_json(name):
            with (directory / name).open(encoding="utf-8") as source:
                return json.load(source, parse_float=Decimal)

        self.fees = read_json("fees.json")
        self.provinces = {normalize(name) for name in read_json("provinces.json")}
        self.regions = {normalize(province): normalize(region)
                        for province, region in read_json("regions.json").items()}
        self.fuel = Boards(read_json("fuel-prices.json"))

        capacities = read_json("capacity.json")
        for board in capacities:
            for vehicle in ("motorbike", "truck"):
                key = vehicle + "_kg_per_day"
                board[key] = {normalize(hub): Fraction(kg) * 1000
                              for hub, kg in board[key].items()}
        self.capacity = Boards(capacities)

        self.old_addresses = {}
        self.new_addresses = {}
        self.merged_provinces = {}
        with (directory / "mapping.csv").open(encoding="utf-8", newline="") as source:
            rows = list(csv.DictReader(source))
        self.merger_day = date.fromisoformat(rows[0]["effective_from"]).toordinal()
        for row in rows:
            old_province = normalize(row["old_province"])
            new_province = normalize(row["new_province"])
            new_ward = normalize(row["new_ward"])
            new_address = Address(new_province, "", new_ward, old_province, False)
            old_key = (old_province, normalize(row["old_district"]),
                       normalize(row["old_ward"]))
            self.old_addresses[old_key] = new_address
            self.new_addresses[new_province, new_ward] = new_address
            self.merged_provinces[old_province] = new_province

        roads = read_json("roads.json")
        self.distance_day = date.fromisoformat(roads["effective_from"]).toordinal()
        self.motorbike_max_km = roads["motorbike_max_km"]
        self.extra_day_km = roads["extra_day_km"]
        self.graph = {}
        for road in roads["roads"]:
            origin, destination = normalize(road["from"]), normalize(road["to"])
            self.graph.setdefault(origin, []).append((destination, road["km"]))
            self.graph.setdefault(destination, []).append((origin, road["km"]))
        self.distances = {}
        self.used = {}
        self.seen = {}

    def shortest_route(self, origin, destination):
        """Dijkstra search, cached once per unordered depot pair, including misses."""
        pair = tuple(sorted((origin, destination)))
        if pair in self.distances:
            return self.distances[pair]
        result = None
        if origin == destination:
            result = 0
        elif origin in self.graph and destination in self.graph:
            best = {origin: 0}
            pending = [(0, origin)]
            while pending:
                distance, depot = heapq.heappop(pending)
                if distance != best[depot]:
                    continue
                if depot == destination:
                    result = distance
                    break
                for neighbor, km in self.graph[depot]:
                    candidate = distance + km
                    if neighbor not in best or candidate < best[neighbor]:
                        best[neighbor] = candidate
                        heapq.heappush(pending, (candidate, neighbor))
        self.distances[pair] = result
        return result

    @staticmethod
    def read_address(address):
        province = normalize(address["province"])
        district = address.get("district", "")
        return Address(province, normalize(district), normalize(address.get("ward", "")),
                       province, bool(district.strip()))

    def convert_address(self, address):
        if address.old_format:
            converted = self.old_addresses.get(
                (address.province, address.district, address.ward))
            return converted, "UNKNOWN_WARD"
        return self.new_addresses.get((address.province, address.ward)), "UNKNOWN_NEW_ADDRESS"

    def hub_on(self, address, vehicle, day):
        if vehicle == "truck":
            return self.regions[address.province]
        if day >= self.merger_day and address.old_format:
            return self.merged_provinces.get(address.province, address.province)
        return address.province

    def dispatch(self, address, vehicle, order_day, weight):
        day = order_day
        while True:
            hub = self.hub_on(address, vehicle, day)
            capacity = self.capacity.on(day)[vehicle + "_kg_per_day"][hub]
            if day == order_day and weight > capacity:
                return None
            key = (vehicle, hub, day)
            used = self.used.get(key, 0)
            if used + weight <= capacity:
                self.used[key] = used + weight
                return day
            day += 1

    def quote(self, order):
        order_id = order["order_id"]
        if order_id in self.seen:
            return dict(self.seen[order_id], duplicate=True)
        result = self._quote(order)
        self.seen[order_id] = result.copy()
        return result

    def _quote(self, order):
        result = {"order_id": order["order_id"], "status": "rejected",
                  **dict.fromkeys(QUOTE_FIELDS), "duplicate": False, "reason": None}

        def reject(reason):
            result["reason"] = reason
            return result

        order_day = date.fromisoformat(order["created_at"]).toordinal()
        board = self.fuel.on(order_day)
        if board is None:
            return reject("NO_PRICE_BOARD")
        origin = self.read_address(order["from"])
        destination = self.read_address(order["to"])
        if any(address.province not in self.provinces for address in (origin, destination)):
            return reject("UNKNOWN_PROVINCE")
        after_merger = order_day >= self.merger_day
        if not after_merger and not (origin.old_format and destination.old_format):
            return reject("MISSING_DISTRICT")
        weight = positive_integer(order.get("weight_g"))
        if weight is None:
            return reject("BAD_WEIGHT")
        raw_dimensions = [order.get(key) for key in ("length_cm", "width_cm", "height_cm")]
        dimensions = []
        if any(value is not None for value in raw_dimensions):
            dimensions = [positive_integer(value) for value in raw_dimensions]
            if any(value is None for value in dimensions):
                return reject("BAD_DIMENSIONS")
        if after_merger:
            origin, reason = self.convert_address(origin)
            if origin is None:
                return reject(reason)
            destination, reason = self.convert_address(destination)
            if destination is None:
                return reject(reason)

        if origin.province == destination.province:
            same_place = (origin.ward == destination.ward if after_merger
                          else origin.district == destination.district)
            lane_name = "LOCAL" if same_place else "SAME_PROVINCE"
        elif self.regions[origin.province] == self.regions[destination.province]:
            lane_name = "SAME_REGION"
        else:
            lane_name = "CROSS_REGION"
        lane = self.fees["lanes"][lane_name]
        vehicle = lane["vehicle"]
        distance = None
        extra_days = 0
        if order_day >= self.distance_day:
            distance = self.shortest_route(origin.depot, destination.depot)
            if distance is None:
                return reject("NO_ROUTE")
            vehicle = "motorbike" if distance <= self.motorbike_max_km else "truck"
            extra_days = distance // self.extra_day_km

        chargeable = chargeable_weight(weight, dimensions)
        base = base_fee(chargeable, self.fees, lane)
        surcharge = fuel_surcharge(base, self.fees, board, vehicle)
        pickup_day = self.dispatch(origin, vehicle, order_day, chargeable)
        if pickup_day is None:
            return reject("TOO_HEAVY")
        result.update(status="quoted", lane=lane_name, chargeable_g=chargeable,
                      base=base, surcharge=surcharge, total=rounded_total(base, surcharge),
                      distance_km=distance, pickup_date=date.fromordinal(pickup_day).isoformat(),
                      promised_date=date.fromordinal(
                          pickup_day + lane["transit_days"] + extra_days).isoformat())
        return result


def main():
    oracle = Oracle(sys.argv[1] if len(sys.argv) > 1 else "./data")
    sys.stdin.reconfigure(encoding="utf-8")
    sys.stdout.reconfigure(encoding="utf-8")
    for line in sys.stdin:
        order = json.loads(line, parse_float=Decimal)
        quote = oracle.quote(order)
        sys.stdout.write(json.dumps(quote, ensure_ascii=False, separators=(",", ":")) + "\n")


if __name__ == "__main__":
    main()
