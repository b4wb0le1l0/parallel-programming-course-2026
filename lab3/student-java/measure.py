"""Run from student-java after build.sh. Each query gets one warm-up and five timed runs."""
import csv
import os
import re
import statistics
import subprocess
from pathlib import Path

results = Path("../results")
results.mkdir(exist_ok=True)
p = os.cpu_count()
threads = sorted({2**i for i in range(p.bit_length()) if 2**i < p} | {p, 2*p})
points = [("seq", 1, 1, "1,2,6,11")]
for mode in ("static", "dynamic"):
    points.extend((mode, t, 1, "1,2,6,11") for t in threads)
points.extend(("dynamic", p, size, "1") for size in (2, 4, 8, 16, 32))
with (results / "times.csv").open("w") as file:
    table = csv.writer(file)
    table.writerow(["mode","threads","chunk","query","median_ms","runs_ms","routes_per_worker"])
    for mode,t,size,queries in points:
        run = subprocess.run(["java","-cp","out","lab3.RouteSearch",mode,str(t),str(size),queries,"6"],
                             capture_output=True,text=True,check=True)
        for q in queries.split(","):
            times = re.findall(r"^Q"+q+r" .* ms=([\d.]+)",run.stdout,re.M)[1:]
            work = re.search(r"^Q"+q+r" routes per worker \[(.*)\]",run.stderr,re.M)[1]
            table.writerow([mode,t,size,q,statistics.median(map(float,times))," ".join(times),work])
        file.flush()
