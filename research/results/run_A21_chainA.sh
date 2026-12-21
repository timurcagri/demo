#!/bin/bash
cd /home/user/demo/research/bfn
source /root/sandbox/env.sh
R=../results
python run_S1x.py --group X1 --spec ALLONE:1:2,CLK3:2:1,MOD4HI:2:3,ADD:1:5,SUB:1:5,T3:2:5 --methods RS --seeds 5 --budget 5e7 --procs 2 --out $R/bfn_A21_X1.jsonl > $R/bfn_A21_X1.log 2>&1
python run_S1x.py --group X5 --spec ADD:1:5,ADD:2:6,ADD:3:8,ADD:4:10 --methods HCA --seeds 5 --budget 5e7 --procs 2 --out $R/bfn_A21_X5.jsonl > $R/bfn_A21_X5.log 2>&1
python run_S1x.py --group X4 --spec T5:3:5,T6:3:5,T7:4:5,T9:4:5,T10:4:5,T15:5:5,LIN21:2:5,CARRY:1:4,BORROW:1:4,T13:5:10,LIN32:4:10,T3mB:3:10,ADD3:2:10,ADD4:3:15,DOT35:6:15,MUXAS:2:13 --methods HCA --seeds 5 --budget 5e7 --procs 2 --out $R/bfn_A21_X4.jsonl > $R/bfn_A21_X4.log 2>&1
