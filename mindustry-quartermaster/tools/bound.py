#!/usr/bin/env python3
"""Upper bound for what any player can achieve on a map, by linear programming.

Everything that makes the real problem hard is dropped, always in favour of the player: drills can be built in fractions and fit
together without gaps, belts run straight to the core and are filled to the brim, factories stand wherever they are useful, nothing
takes time to arrive, and the unit needs no time to fly. What is left are the ore tiles in the area, their distance from the core,
costs, build times, recipes, power, unloaders, the unit's time, and the capacity of the core. The value of the result is therefore at least as
high as the best possible score. (Taking down buildings for their refund is not considered.)

    gradle dump --args='serpulo/frozenForest 25 600 dump.json'
    python3 tools/bound.py dump.json

Needs scipy.
"""
import json
import math
import sys

import numpy as np
from scipy.optimize import linprog
from scipy.sparse import coo_matrix


class Program:
    """Collects the rows and columns of a linear program that is to be maximized."""

    def __init__(self):
        self.gain, self.upper = [], []
        self.rows = {"le": ([], [], [], []), "eq": ([], [], [], [])}

    def var(self, gain=0.0, upper=None):
        self.gain.append(gain)
        self.upper.append(upper)
        return len(self.gain) - 1

    def add(self, kind, terms, bound):
        r, c, v, b = self.rows[kind]
        for column, factor in terms:
            if factor:
                r.append(len(b))
                c.append(column)
                v.append(factor)
        b.append(bound)

    def solve(self):
        n = len(self.gain)

        def matrix(kind):
            r, c, v, b = self.rows[kind]
            return (coo_matrix((v, (r, c)), shape=(len(b), n)).tocsr(), b) if b else (None, None)

        a, b = matrix("le")
        ae, be = matrix("eq")
        res = linprog(-np.array(self.gain), a, b, ae, be, bounds=[(0, u) for u in self.upper], method="highs")
        if res.status != 0:
            raise RuntimeError(res.message)
        return -res.fun, res.x


def bound(d, step, tangents=12, only=None, without=()):
    """
    Highest score, or the largest amount of one item that can be produced if its number is given.
    What is listed in without, names of blocks or "water", is not available.
    """
    n = len(d["items"])
    items = range(n)
    horizon, cap, sat = d["horizon"], d["capacity"], d["satiation"]
    rho = d["impatience"] / horizon
    periods = round(horizon / step)
    p = Program()

    # ore by item and number of belt tiles that it needs at least, in classes of a few tiles
    classes = {}
    for i, gap, count in d["ore"]:
        key = (i, gap // 3 * 3)
        classes[key] = classes.get(key, 0) + count
    drills = [k for k in d["drills"] if k["name"] not in without]
    belts = d["belts"]
    crafters = [c for c in d["crafters"] if c["name"] not in without]
    pump = d.get("pump") if "water" not in without else None
    # on its way an item can be turned into fewer items that share the belt
    shrink = [1.0] * n
    for c in crafters:
        made = sum(c["out"])
        for i in items:
            if c["in"][i] > 0:
                shrink[i] = min(shrink[i], made / sum(c["in"]))

    stock = {i: None for i in items}      # variable for the stock at the end of the previous period
    sites = {}                            # (class, drill) -> variable for the ore tiles covered at the end of the previous period
    amount = {("belt", k): None for k in range(len(belts))}
    amount.update({("factory", k): None for k in range(len(crafters))})
    amount.update({("generator", k): None for k in range(len(d["generators"]))})
    amount[("unloader", 0)] = amount[("pump", 0)] = None
    total = []

    def tangent_rows(weight, terms, constant):
        """Adds a variable below the concave value of a stock and below its value in a full core."""
        for i in items:
            if d["price"][i] <= 0:
                continue
            w = p.var(weight * d["price"][i])
            for q in range(tangents + 1):
                a = cap * q / tangents
                slope = 1 - sat * a / cap
                value = a * (1 - sat * a / (2 * cap))
                # w <= value + slope * (x - a)
                p.add("le", [(w, 1.0)] + [(v, -slope * f) for v, f in terms[i]], value - slope * a + slope * constant[i])

    for k in range(periods):
        t0, t1 = k * step, (k + 1) * step
        spend = {i: [] for i in items}
        income = {i: [] for i in items}   # upper limits of what comes in, as terms
        early = {i: [] for i in items}    # the same, for the average over the period
        work = []                         # seconds of the unit

        def buy(var, block, share=1.0):
            for i in items:
                spend[i].append((var, block["cost"][i] * share))
            work.append((var, block["seconds"] * share / d["build"]))

        # drills
        flow = []
        power = []
        water = []
        now = {}
        for (i, gap), count in classes.items():
            cover = []
            for j, drill in enumerate(drills):
                rate = drill["rate"][i]
                if rate <= 0:
                    continue
                area = drill["size"] ** 2
                new = p.var()
                buy(new, drill, 1 / area)
                here = p.var()
                old = sites.get((i, gap, j))
                # tiles can change to another drill, but not without paying for it
                p.add("le", [(here, 1.0), (new, -1.0)] + ([(old, -1.0)] if old is not None else []), 0.0)
                now[(i, gap, j)] = here
                cover.append((here, 1.0))
                speed = [(here, rate)]
                if pump and drill["water"]:
                    wet = p.var()
                    p.add("le", [(wet, 1.0), (here, -1.0)], 0.0)
                    water.append((wet, drill["water"] / area))
                    speed.append((wet, rate * (drill["boost"] - 1)))
                mined = p.var()
                p.add("le", [(mined, 1.0)] + [(v, -f * step) for v, f in speed], 0.0)
                income[i].append((mined, 1.0))
                early[i] += [(v, f * step / 2) for v, f in speed]
                tiles = max(0, gap - 2 * (drill["size"] - 1))
                flow += [(v, f * tiles * shrink[i]) for v, f in speed]
                if drill["power"]:
                    power.append((here, drill["power"] / area))
            if cover:
                p.add("le", cover, count)
        sites = now

        def grow(kind, index, block):
            new, here = p.var(), p.var()
            buy(new, block)
            old = amount[(kind, index)]
            p.add("le", [(here, 1.0), (new, -1.0)] + ([(old, -1.0)] if old is not None else []), 0.0)
            amount[(kind, index)] = here
            return here

        if water:
            here = grow("pump", 0, pump)
            p.add("le", water + [(here, -pump["perTile"] * pump["size"] ** 2)], 0.0)
            p.add("le", [(here, pump["size"] ** 2)], pump["tiles"])

        # belts: tiles times items per second
        p.add("le", flow + [(grow("belt", j, b), -b["capacity"]) for j, b in enumerate(belts)], 0.0)

        # factories and their power; ingredients come directly from drills and other factories, or out of the core
        use = {i: [] for i in items}
        taken = {i: [] for i in items}
        unload = []
        for j, c in enumerate(crafters):
            here = grow("factory", j, c)
            run = p.var()                 # seconds of full operation
            p.add("le", [(run, 1.0), (here, -step)], 0.0)
            for i in items:
                if c["in"][i]:
                    core, carried = p.var(), p.var()
                    # what is neither unloaded nor carried by the unit has to come directly
                    direct = p.var()
                    p.add("le", [(run, c["in"][i]), (direct, -1.0), (core, -1.0), (carried, -1.0)], 0.0)
                    use[i].append((direct, 1.0))
                    taken[i] += [(core, 1.0), (carried, 1.0)]
                    unload.append((core, 1.0))
                    # one transfer to pick up a full load, and one for each factory that gets as much as it can hold
                    work.append((carried, d["carry"]["cooldown"] * (1 / d["carry"]["load"] + 1 / min(d["carry"]["load"], c["holds"]))))
                if c["out"][i]:
                    income[i].append((run, c["out"][i]))
                    early[i].append((run, c["out"][i]))
            if c["power"]:
                power.append((run, c["power"] / step))
        supply = []
        for j, g in enumerate(d["generators"]):
            here = grow("generator", j, g)
            run = p.var()
            p.add("le", [(run, 1.0), (here, -step)], 0.0)
            supply.append((run, -g["power"] / step))
            if g["burn"]:
                burnt = []
                for i in items:
                    if g["fuel"][i]:
                        b, core = p.var(), p.var()
                        use[i].append((b, 1.0))
                        taken[i].append((core, 1.0))
                        unload.append((core, 1.0))
                        burnt += [(b, -1.0), (core, -1.0)]
                p.add("le", [(run, g["burn"])] + burnt, 0.0)
        p.add("le", power + supply, 0.0)
        p.add("le", unload + ([(grow("unloader", 0, d["unloader"]), -d["unloader"]["rate"] * step)] if "unloader" in d else []), 0.0)
        for i in items:
            if use[i]:
                p.add("le", use[i] + [(v, -f) for v, f in income[i]], 0.0)

        # the unit either builds or mines
        for i in items:
            if d["hand"][i] > 0:
                h = p.var()
                work.append((h, 1 / d["hand"][i]))
                income[i].append((h, 1.0))
                early[i].append((h, 1.0))
        p.add("le", work, step)

        weight = math.exp(-rho * t0) - math.exp(-rho * t1)
        before = {i: [(stock[i], 1.0)] if stock[i] is not None else [] for i in items}
        start = [d["stock"][i] if k == 0 else 0.0 for i in items]
        if only is None:
            tangent_rows(weight, {i: before[i] + early[i] for i in items}, start)
        for i in items:
            s = p.var(upper=cap)
            p.add("le", [(s, 1.0)] + [(v, -f) for v, f in before[i] + income[i]] + spend[i] + use[i] + taken[i], start[i])
            stock[i] = s
        if only is not None:
            total += income[only]
    if only is None:
        tangent_rows(math.exp(-rho * horizon), {i: [(stock[i], 1.0)] for i in items}, [0.0] * n)
    else:
        for v, f in total:
            p.gain[v] += f
    value, x = p.solve()
    return value, {d["items"][i]: x[stock[i]] for i in items if x[stock[i]] > 0.5}


def within_reach(d, core):
    """Whether each item that the core costs could be there in the end; if not, nobody can build it in time."""
    return all(c <= d["stock"][i] + bound(d, d["horizon"] / 20, only=i)[0] for i, c in enumerate(core["cost"]) if c > 0)


def main():
    for name in sys.argv[1:]:
        d = json.load(open(name))
        # a larger core holds more and has a better unit; as long as one is within reach it is given away at the beginning
        note = ""
        while d["cores"] and within_reach(d, d["cores"][0]):
            core = d["cores"].pop(0)
            d.update((k, core[k]) for k in ("capacity", "hand", "build", "carry"))
            note = f" (starting with a {core['name']}, which might be within reach)"
        value, stock = bound(d, d["horizon"] / 60)
        print(f"{name}: no score above {value:.0f} is possible{note}; final stock then: " + ", ".join(f"{round(v)} {k}" for k, v in stock.items()), flush=True)


if __name__ == "__main__":
    main()
