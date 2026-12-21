import re, io, contextlib
with contextlib.redirect_stdout(io.StringIO()):
    import make_tables as mt
sec = {k: "\n".join(v).strip() for k, v in mt.SEC.items()}
E2TEXT = """What the table says:
- **LSTM** (2 layers, hidden 128; 3,000 steps on a 20,000-sequence pool of 8-tick streams; 1 seed) fits every task at the training length (≥ 0.995 all-outputs-correct) and **extrapolates exactly to 64 ticks on ADD, SUB, NEG, 3a, 5a, a+b+c and a+b+c+d (≥ 0.996)**, and nearly on 3a+2b (0.969). It **fails to extrapolate on 7a (0.003), 13a (0.000) and 3a+5b (0.000)**. Those are tasks needing more carry/delay state, and (7a aside) the same tasks that flat SAT could not solve within budget (13a, 3a+5b) but linking solved in 5,747 and 3,756 applications. So plain gradient descent on a recurrent net is a strong baseline on small finite-state arithmetic, and the failure point is state size, not "algebra" as such. Both facts are single-seed, fixed-budget observations.
- **Transformer** (causal, sinusoidal positions, d=128, 3 layers, lr 3×10⁻³, 3,000 steps) stayed at chance loss on ADD, 3a, 7a and a+b+c (loss 0.57–0.69, 0% exact). This is a **training failure** (the same as in Part I), not evidence about what transformers can learn; I did not tune it, and it ran on 4 tasks only.
- **Sample efficiency** (LSTM on ADD): 0 of 8 runs at ≤ 64 training sequences (≤ 512 labelled ticks) generalized; at 128 sequences (1,024 ticks) two runs reached 0.94 and 1.00; noisy above that. The SAT synthesizer found the exact 52-bit adder from **109 labelled ticks** (24 sequences of length 6, one SAT call). So the search needs about 10× fewer labelled ticks (5× fewer sequences), not the ≥ 100× I predicted. Rough compute: SAT 0.1–0.5 s per leaf, LSTM 40–110 s per task (measured under contention, indicative only)."""
E2SCORE = """| E2-a | LSTM ≥ 0.99 on ≥ 3 of {ADD, SUB, NEG, 3a, 5a}; < 0.90 on ≥ 2 of {13a, 3a+2b, a+b+c+d, 3a+5b} | **true** (5 of 5; 13a and 3a+5b at 0.000) |
| E2-b | transformer < 0.5 everywhere except possibly ADD/NEG; ≥ 0.9 on 3a, 7a or a+b+c would falsify | **true but uninformative**: it never trained (chance loss) |
| E2-c | LSTM needs ≥ 100× the examples of the search for 0.99 on ADD | **false**: ≈ 10× labelled ticks (≈ 1,024 vs 109) |"""
t = open("../REPORT_PART2.template.md").read()
for k, v in (("BIT", sec["BIT"]), ("ISA", sec["ISA"]), ("E1", sec["E1"]), ("E3", sec["E3"]), ("E2", sec["E2"]), ("E2TEXT", E2TEXT), ("E2SCORE", E2SCORE)):
    tok = f"@@{k}@@"; assert t.count(tok) == 1, tok; t = t.replace(tok, v)
assert "@@" not in t
open("../REPORT_PART2.md", "w").write(t); print("ok", len(t))
