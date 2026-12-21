#!/bin/bash
cd /home/user/demo/research/bfn
source /root/sandbox/env.sh
R=../results
python run_A22.py --spec PAR5:4:4,PAR6:5:5,PAR7:6:6,ADD:1:5,MOD4HI:2:3 --burn 8 --seeds 5 --budget 5e7 --procs 2 --out $R/bfn_A22.jsonl > $R/bfn_A22.log 2>&1
python run_S1x.py --group X2hc --spec MOD3Z:2:5 --methods HCA,CD --seeds 5 --budget 5e7 --procs 2 --out $R/bfn_A21_X2hc.jsonl > $R/bfn_A21_X2hc.log 2>&1
for P in 2000 200000 2000000; do
python run_S1x.py --group A23 --patience $P --spec T13:5:10,LIN32:4:10,ADD3:2:10,PAR6:5:5,MOD3Z:2:5 --methods HCA --seeds 5 --budget 5e7 --procs 2 --out $R/bfn_A23.jsonl > $R/bfn_A23_P$P.log 2>&1
done
python run_S1x.py --group A23 --patience 20000 --spec MOD3Z:2:5 --methods HCA --seeds 5 --budget 5e7 --procs 2 --out $R/bfn_A23.jsonl > $R/bfn_A23_P20000.log 2>&1
