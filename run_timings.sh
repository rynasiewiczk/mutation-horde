#!/usr/bin/env bash
# Phase 3 timing loop: the four representative folders at N=1/2/4, one
# measure_folder.sh run at a time, then N=2 and N=4 compared to N=1. Run from
# mobile/app. Resumable: a (folder, N) with an rc=0 line in log.txt and a
# report json is skipped. Pause: touch mutation-reports/measure/STOP (exits
# before the next run). Halts on the first rc!=0 run.
m=mutation-reports/measure
for f in tours user comparison navigation; do
  for n in 1 2 4; do
    grep -q "lib/$f n=$n rc=0 " "$m/log.txt" && [ -f "$m/${f}_n$n.json" ] && continue
    if [ -f "$m/STOP" ]; then echo "STOPPED before $f n=$n"; exit 0; fi
    tool/mutation/measure_folder.sh "lib/$f" "$n"
    grep -q "lib/$f n=$n rc=0 " "$m/log.txt" || { echo "FAILED $f n=$n"; exit 1; }
  done
  for n in 2 4; do
    python tool/mutation/compare_runs.py "$m/${f}_n1.json" "$m/${f}_n$n.json" > "$m/${f}_cmp_n1_n$n.txt" 2>&1
    echo "== $f n1 vs n$n exit=$?"
  done
done
echo "ALL DONE"
