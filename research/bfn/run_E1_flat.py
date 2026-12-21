"""E1 flat baseline: whole-program SAT with the pre-registered oracle (m,g) per task, budget 2e6 conflicts."""
import json, sys
from sat_transducer import synth_cegis
from tasks import SPECS
REF = [("T3",1,2,5),("T5",1,3,5),("T6",1,3,5),("T7",1,4,5),("T9",1,4,5),("T10",1,4,5),("T15",1,5,5),("LIN21",2,2,5),
       ("CARRY",2,1,4),("BORROW",2,1,4),
       ("T13",1,5,10),("LIN32",2,4,10),("T3mB",2,3,10),("ADD3",3,2,10),("ADD4",4,3,15),("DOT35",2,6,15),("MUXAS",3,2,13)]
out = open("../results/bfn_E1_flat.jsonl", "a")
for name, n_in, m, g in REF:
    r = synth_cegis(SPECS[name], n_in, m, g, conf_budget=2_000_000)
    rec = dict(task=name, m=m, g=g, status=r['status'], conflicts=r['conflicts'], secs=round(r['secs'], 1), iters=r['iters'], bits=r.get('bits'))
    print(json.dumps(rec), flush=True); out.write(json.dumps(rec) + "\n"); out.flush()
