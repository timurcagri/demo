"""Independent re-verification of every program z3 reported (parse fmt string -> run_ref on exhaustive len<=12 + 2000 random len 40)."""
import re, sys, json
from isa import OP_LUT, OP_IN, OP_OUT, OP_JNZ, run_ref, has_backward_jnz
from run_isa_search import verify
def parse(s):
    prog = []
    for ins in s.split("; "):
        m = re.fullmatch(r"r(\d)=lut([01]{4})\(r(\d),r(\d)\)", ins)
        if m: prog.append((OP_LUT, int(m[1]), int(m[3]), int(m[4]), int(m[2], 2), 0)); continue
        m = re.fullmatch(r"IN r(\d)", ins)
        if m: prog.append((OP_IN, int(m[1]), 0, 0, 0, 0)); continue
        m = re.fullmatch(r"OUT r(\d)", ins)
        if m: prog.append((OP_OUT, 0, int(m[1]), 0, 0, 0)); continue
        m = re.fullmatch(r"JNZ r(\d),(\d+)", ins)
        if m: prog.append((OP_JNZ, 0, int(m[1]), 0, 0, int(m[2]))); continue
        raise ValueError(ins)
    return prog
if __name__ == "__main__":
    for fn in sys.argv[1:]:
        for l in open(fn):
            r = json.loads(l)
            if r.get("status") == "found":
                p = parse(r["prog"])
                print(r["task"], r["n"], verify(p, r["task"]), r["prog"])
