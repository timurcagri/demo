import sys, json, time
from sat_transducer import *
from tasks import SPECS
probes = [("T3",1,2,5),("T7",1,4,5),("ADD3",3,2,10)]
out = open("../results/bfn_probe_flat.jsonl","a")
for name,n_in,m,g in probes:
    r = synth_cegis(SPECS[name], n_in, m, g, conf_budget=1_000_000)
    rec = dict(task=name, m=m, g=g, status=r['status'], conflicts=r['conflicts'], secs=round(r['secs'],1), iters=r['iters'], bits=r.get('bits'))
    print(json.dumps(rec), flush=True); out.write(json.dumps(rec)+"\n"); out.flush()
