#!/bin/bash
cd /home/user/demo/research/bfn
source /root/sandbox/env.sh
R=../results
python run_A28.py ES --spec RUNPAR,PAR4,MOD4HI,MOD3Z,ADD,SUB,T3 --seeds 5 --budget 300000 --procs 3 --out $R/bfn_A28_ES.jsonl > $R/bfn_A28_ES.log 2>&1
python run_A28.py AP --spec ADD:1:5,T3:2:5,MOD4HI:2:3,PAR5:4:4 --seeds 5 --budget 50000000 --procs 3 --out $R/bfn_A28_AP.jsonl > $R/bfn_A28_AP.log 2>&1
python run_A28.py GA --spec ADD:1:5,T13:5:10,LIN32:4:10,ADD3:2:10,PAR6:5:5,MOD3Z:2:5,MUXAS:2:13 --seeds 5 --budget 50000000 --procs 3 --out $R/bfn_A28_GA.jsonl > $R/bfn_A28_GA.log 2>&1
