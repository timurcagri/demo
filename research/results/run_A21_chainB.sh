#!/bin/bash
cd /home/user/demo/research/bfn
source /root/sandbox/env.sh
R=../results
python run_S1x.py --group X2sweep --spec MOD3Z:2:5,MOD3Z:2:6,MOD3Z:2:7,MOD3Z:3:4,MOD3Z:3:5,MOD3Z:3:6,MOD3Z:2:8,MOD3Z:3:7 --methods SAT --seeds 1 --sat_budget 2000000 --procs 2 --out $R/bfn_A21_X2sweep.jsonl > $R/bfn_A21_X2sweep.log 2>&1
python run_S1x.py --group X3 --spec PAR3:2:2,PAR4:3:3,PAR5:4:4,PAR6:5:5,PAR7:6:6 --methods HCA,CD,SAT --seeds 5 --budget 5e7 --sat_budget 1000000 --procs 2 --out $R/bfn_A21_X3.jsonl > $R/bfn_A21_X3.log 2>&1
