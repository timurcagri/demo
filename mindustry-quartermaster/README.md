# Quartermaster

A mod for [Mindustry](https://github.com/Anuken/Mindustry) that runs the economy of your team. You mark the area in which it may
build and the places that need an item. It does the rest: it mines, builds drills, belts, bridges, factories, solar panels and water
pipes, upgrades them, enlarges the core, and brings the items that you have asked for to turrets, factories, storages or bare tiles.

There is no machine learning in it and there are no rules such as "build ten copper drills first". It simulates what happens for
the next ten minutes and searches for the plan with the best outcome. When to reinvest, when to upgrade, and when to stop building
because nothing pays off any more all follow from that.

![The panel in the game](docs/panel.png)

## Install

You need a JDK (17 or newer) and [Gradle](https://gradle.org).

```sh
cd mindustry-quartermaster
gradle jar        # writes build/libs/Quartermaster.jar
```

In the game choose *Mods → Import Mod → Import File* and pick the jar; for a dedicated server copy it into `config/mods`. It is made
for version 160 of the game and has been tested with v160.9. It adds no blocks, so players without the mod can join a server that has
it; they use the chat commands instead of the panel.

## Use

Press the button with the drill at the left edge of the screen.

1. **Area**: drag over the tiles where it may build, or press the house for a square around the core. It never builds anything
   outside, and it never touches what you have built.
2. **Demand** (if you like): choose an item and click what should get it, or drag over several buildings. An empty tile works as well;
   a belt with that item will end there. Leave the rate empty to have it derived from what stands there.
3. Press **play**. Until then it only thinks, and the map shows what it is going to build first. It also thinks while the game is
   paused.

Everything can be changed at any time: the plan adapts to a different area, new demands, buildings that you put in its way, and
buildings that are destroyed. In a campaign it uses only what you have researched, and starts using new blocks as you discover them.

The same as chat commands (`/qm …`), or on the console of a server (`qm <team> …`):

| Command | Effect |
|---|---|
| `status` | what it is doing, income per minute, state of the demands |
| `start`, `stop` | |
| `zone radius <tiles>` | allow building around the core |
| `zone add` / `zone remove` `[x1 y1 x2 y2]` | change the area; without coordinates you tap two corners |
| `zone clear` | forbid building everywhere |
| `demand <item> [x1 y1 [x2 y2]] [rate <per second>] [priority <factor>]` | bring an item somewhere |
| `undemand [<item>] [x1 y1 [x2 y2]]`, `undemand all` | withdraw demands |
| `price <item> <number>`, `price <item> auto` | tell it what an item is worth to you |
| `reserve <item> <amount>` | never use up this much of an item |
| `done` | stop pointing at tiles |

`qm-access admin` on the console restricts it to admins.

## How it decides

The exact problem is hopeless: placing drills and belts contains packing and Steiner tree problems, and even deciding in which order
to buy things that increase your income is
[NP-hard](https://arxiv.org/abs/1808.07540). So the plan is approximately optimal, but every candidate is judged by its simulated
outcome at the end, never by its immediate benefit.

**What is good?** The stock in the core, averaged over the next ten minutes, plus the stock at the end, plus what the demands
have received; early results count somewhat more. Items are priced by what it takes to get them on this map with the technology that
you have: slow, scarce and deep ores are expensive, products cost their ingredients plus the factory plus power. A full core makes
more of the same item nearly worthless. Nothing of this is a table; the numbers for blocks and items are read from the running game.

**Where to build** (`qm.layout`). Large neighbourhood search: tear out a part of the ground plan, rebuild it with randomized
heuristics, keep it if the plan as a whole got better. The building blocks are exact: dynamic programming packs drills along both
sides of a belt, and one shortest path search routes from every tile to the closest sink at once, across other belts with
junctions and over obstacles with bridges. The first ground plans are drawn up with a rough idea of what ore, belts and factories
are worth. From then on the simulator judges every change of the ground plan together with the best order of construction for it.

**In which order** (`qm.plan.Scheduler`). A schedule is a sequence of steps such as "next titanium drill on belt 2" or "silicon
smelter at the core". The simulator (`qm.plan.Economy`) computes in some 50 µs when each step can be paid, what flows over which
belt, which factory runs short, and what the player owns at every moment. Several chains of simulated annealing with different
starting points compete; this is where it accepts a sacrifice now for more later.

**While playing** (`qm.game.Agent`). It never follows a plan blindly. Every twelve seconds it plans again from what has really
happened. As long as it finds better ground plans it goes on looking for them without a break, afterwards only every now and then.
In between it mines whatever the next steps are waiting for.

**Demands.** Every demand gets a belt of its own that never carries anything else, fed by an unloader at the core, by a filter in a
passing belt, by drills along the way, or by a branch of another demand's belt. Until that stands, or if it is not possible, the
unit carries the items by hand, as long as the plan says that this is worth the time.

## How good is it?

Ten minutes in the original game (without a window) on eight of its maps, with an area of 25 tiles around the core and nothing
but what the map gives you at the start. The score is what the plan aims at: value of the stock, averaged over the time, plus value
at the end, early results counting a little more.

<!-- @@TABLE@@ -->
*The comparison is being run again for the current version.*

- **The rules of thumb** always take the step that pays for itself soonest, or among the steps that they can afford first the one
  that does. Both were tried on the ground plan of the Quartermaster and on a simple one, and the table shows the best of these
  four. They know the exact cost and yield of every step from the same simulator, which a hand-written script would not.
- **The upper bound** comes from a linear program (`tools/bound.py`) in which drills fit together without gaps, belts run straight,
  factories stand anywhere, and flying takes no time. The best possible score lies somewhere between the two; how close to the bound
  one can really get is unknown.
- Results differ by a few percent from one run to the next, because the search is random and limited by time.

To check that everything works, random situations are generated on all 51 maps of the game: demands that come and go, areas that
change, players who build in the middle of everything, blocks that have not been researched. In the last two rounds there was no
mistake in 11,097 plans; the situations that once revealed one are part of the tests.

## What it does not do

- It is not proven to be optimal, only measured. See the distance to the bound above.
- It works on the economy only. It knows nothing about enemies, does not build turrets or units, and does not defend its drills. What
  is destroyed gets rebuilt if that still pays off.
- It uses a unit of its own, as a second player would. It does not control your unit.
- It plans with what Serpulo offers for items: drills, belts, bridges, junctions, sorters, gates, unloaders, factories for items
  that need nothing but items and power, solar panels, small combustion generators, pumps, pipes. No mass drivers, no plastanium or
  armored conveyors, no factories that need liquids, no large power grids, and nothing of Erekir.
- Laser drills are used only for ore that nothing smaller can mine, water only for drills.
- The larger the area, the longer it takes to find a good plan. A radius of 25 to 30 tiles is what it has been tuned and tested with.

## Working on it

```sh
gradle test                                                # a few minutes, runs the original game without a window
gradle play --args='default/veins 25 600' -Dqm.log=true    # let it play on a map and watch what it does
gradle dump --args='default/veins 25 600 build/veins.json' # what limits any player there ...
python3 tools/bound.py build/veins.json                    # ... and the upper bound that follows; needs scipy
```

| Package | Contents |
|---|---|
| `qm.model` | what the planner knows about blocks, items and the map; prices |
| `qm.layout` | ground plan of drills and belts |
| `qm.plan` | simulator, schedules, demands, water, panels; `Planner` ties them together |
| `qm.game` | everything that touches the game: observing, building, mining, carrying, commands, saved games |
| `qm.ui` | panel and markings on the map |
| `src/bench` | plays, benchmarks and disturbs the original game without a window; `Baseline` has the rules of thumb to compare with |

`qm.model`, `qm.layout` and `qm.plan` do not depend on the game.
