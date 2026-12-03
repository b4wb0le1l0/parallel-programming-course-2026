"""Generate offline SVG plots from the saved measurements (run from student-java)."""
import csv
import math
from pathlib import Path

root = Path("../results")
rows = list(csv.DictReader((root / "times.csv").open()))
colors = ["#2563aa", "#bd561a", "#36825b"]


def plot(name, xlabel, ylabel, series, *, log=False, bars=False, floor=0, ceiling=None):
    xs = sorted({x for _, points in series for x,y in points})
    high = ceiling or max(y for _,points in series for x,y in points)*1.06
    scale = math.log2 if log else float
    def X(x):
        return 64+500*(scale(x)-scale(xs[0]))/(scale(xs[-1])-scale(xs[0]))
    def Y(y):
        return 254-204*(y-floor)/(high-floor)
    out = ['<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 620 335">',
           '<rect width="100%" height="100%" fill="white"/><g font-family="sans-serif" font-size="12">']
    def label(x,y,text,anchor="middle"):
        out.append(f'<text x="{x}" y="{y}" text-anchor="{anchor}">{text}</text>')
    label(10,18,ylabel,"start")
    for i in range(5):
        val = floor+(high-floor)*i/4
        out.append(f'<path d="M56 {Y(val)}h525" stroke="#ddd"/>')
        label(51,Y(val)+4,f"{val:.1f}","end")
    for x in xs:
        label(X(x),273,x)
    label(316,295,xlabel)
    for i,(title,points) in enumerate(series):
        color = colors[i]
        label(90+i*170,322,title)
        out.append(f'<circle cx="{29+i*170}" cy="318" r="4" fill="{color}"/>')
        coords = " ".join(f"{X(x)},{Y(y)}" for x,y in points)
        if not bars:
            dash = 'stroke-dasharray="5 5"' if title=="Ideal" else ""
            out.append(f'<polyline points="{coords}" fill="none" stroke="{color}" stroke-width="2" {dash}/>')
        for x,y in points:
            if bars:
                out.append(f'<rect x="{X(x)-8}" y="{Y(y)}" width="16" height="{254-Y(y)}" fill="{color}"/>')
            else:
                out.append(f'<circle cx="{X(x)}" cy="{Y(y)}" r="3" fill="{color}"/>')
    (root/(name+".svg")).write_text("\n".join(out+["</g></svg>"]))


p = max(int(r["threads"]) for r in rows)//2
for q in ("1","2","6","11"):
    sample = [r for r in rows if r["query"]==q and r["chunk"]=="1"]
    base = float(next(r for r in sample if r["mode"]=="seq")["median_ms"])
    lines = []
    for mode in ("static","dynamic"):
        pts = [(int(r["threads"]),base/float(r["median_ms"])) for r in sample if r["mode"]==mode]
        lines.append((mode,pts))
    plot("speed-"+q,"Threads","Speedup",lines+[("Ideal",[(x,x) for x,y in pts])],log=True)
heavy = [r for r in rows if r["query"]=="1" and int(r["threads"])==p]
sizes = [r for r in heavy if r["mode"]=="dynamic"]
plot("chunk","First flights per task (log scale)","Median time (ms)",
     [("Dynamic",[(int(r["chunk"]),float(r["median_ms"])) for r in sizes])],log=True)
static = next(r for r in heavy if r["mode"]=="static")
fast = min(sizes,key=lambda r:float(r["median_ms"]))
work = [[int(v)/1e6 for v in r["routes_per_worker"].split(",")] for r in (static,fast)]
for r,counts in zip((static,fast),work):
    plot("work-"+r["mode"],"Worker","Routes counted (millions)",
         [(r["mode"]+" chunk "+r["chunk"],list(enumerate(counts,1)))],bars=True,ceiling=max(map(max,work))*1.05)
for col,title,name,low in [(3,"p99 (ms)","p99",275),(7,"Keys answered (%)","answered",80)]:
    series = []
    for variant in ("blocking128","blocking256","virtual"):
        pts = []
        for f in root.glob(variant+"-*.txt"):
            fields = next(line.split() for line in f.read_text().splitlines() if line.strip().endswith(("HOLDS","fails")))
            pts.append((int(fields[0]),float(fields[col])))
        series.append((variant,sorted(pts)))
    plot(name,"Searches per second",title,series,log=True,floor=low,ceiling=305 if col==3 else 100)
