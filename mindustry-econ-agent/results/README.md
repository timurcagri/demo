Raw output of the runs quoted in the top-level README (one run each; budgeted planners depend on wall-clock time,
so a re-run differs by a few percent).

| file | command |
|---|---|
| `fullbench-12x2400.txt` | `java -Xmx4g -cp core/build/classes/java/main econ.bench.FullBench 12 2400` |
| `abstract-60-instances.txt` | `java -Xmx2g -cp core/build/classes/java/main econ.bench.Bench 60` |
| `engine-drills-only-sweep.txt` | `econ.mod.EngineBench sweep 420,600,1200 100,200` |
| `engine-full-sweep-3600s.txt` | `econ.mod.EngineFull sweep 3600` (three maps, mid-game start) |
| `engine-full-shard-capped.txt` | `econ.mod.EngineFull serpulo/facility32m 3600 mid 50 2000` and the same on `serpulo/frontier` (adds the Shard-capped value) |
| `live-full-facility32m.txt` | `econ.mod.LiveTest serpulo/facility32m 1800 4 200 full` |
