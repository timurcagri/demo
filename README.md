This repository contains two independent things: the tower defense game described below, and
[Quartermaster](mindustry-quartermaster/README.md), a mod for Mindustry that runs a team's economy.

# Tower Defense (Java)

A classic tower defense game written in plain Java Swing — no dependencies,
just a JDK (17+).

## Run it

```sh
javac -d out src/towerdefense/*.java
java -cp out towerdefense.TowerDefense
```

## How to play

Enemies march along the sand path from the blue entrance to the red exit.
Every enemy that gets through costs you a life (bosses cost 5). Survive all
**20 waves** to win.

- **Click a grass tile** to build the selected tower ($ permitting).
- **1–4** or click the sidebar to choose a tower type:

  | Key | Tower  | Cost | Specialty |
  |-----|--------|------|-----------|
  | 1   | Gunner | $50  | Cheap, fast-firing |
  | 2   | Cannon | $120 | Splash damage |
  | 3   | Frost  | $80  | Slows enemies |
  | 4   | Sniper | $150 | Long range, big hits |

- **Click a tower** to select it, then **U** to upgrade (up to level 3)
  or **S** to sell for 70% of what you spent.
- **Space** starts the next wave early (waves also auto-start).
- **R** restarts after a game over or victory.

Kills earn money, and each cleared wave pays a bonus. Enemies get tougher
every wave — fast runners appear from wave 3, tanks from wave 5, and a boss
shows up every 5th wave.
