"""Counts a lab round of StopBench.kt: python3 score.py LAB_FOLDER [-v]. The folder holds cases.json, present.jsonl and both.jsonl."""
import json,sys,re,statistics as st
from collections import defaultdict
D=sys.argv[1]; cases={c["id"]:c for c in json.load(open(D+"/cases.json"))}
GROUPS=[("stops",("stop","stop_real","stop_cut","stop_foreign")),("other sounds",("throat","noise","tv","other_words","other_real","own_voice","silence"))]
def read(arm):
    out={}
    for l in open(f"{D}/{arm}.jsonl"):
        r=json.loads(l); L=[(int(x.split(" ",1)[0]),x.split(" ",1)[1]) for x in r["lines"]]
        get=lambda k:next(((t,x) for t,x in L if k in x),None)
        bad=get("warning_refused"); hit=get("stop_recognized")
        r.update(valid=not(bad and "reason=stopped" not in bad[1]),stopped=hit is not None and r["sent"]<0,at=hit and hit[0],source=hit and hit[1].split("source=")[1],back=get("stop_replay"),grace=get("window_end")); out[r["id"]]=r
    return out
def why(c,r):
    if r["texts"] and re.search(r"stop|cancel",(" ".join(r["texts"])).lower()): return "written but not taken as a stop"
    mine=[t for t in r["texts"] if t.lower().split()[-1:]!=c["warning"].lower().rstrip(".").split()[-1:] and not c["warning"].lower().startswith(t.lower())]
    place="in the replayed part" if r["back"] and c.get("on",0)<r["back"][0] else "live"
    return (("as other words: "+mine[-1]) if mine else "nothing written")+", "+place
arms={a:read(a) for a in("present","both")}
ids=[i for i in cases if all(i in arms[a] and arms[a][i]["valid"] for a in arms)]; print("cases that count in both rounds:",len(ids),"of",len(cases))
for name,kinds in GROUPS:
    for k in kinds+("all",):
        I=[i for i in ids if cases[i]["kind"] in(kinds if k=="all" else (k,))]
        print(f"{name:13} {k:13} {len(I):4}  "+"  ".join(f"{a} stopped {sum(arms[a][i]['stopped'] for i in I)}" for a in arms))
S=[i for i in ids if cases[i]["kind"].startswith("stop")]
for a in arms:
    T=sorted(arms[a][i]["at"]-cases[i]["on"] for i in S if arms[a][i]["stopped"]); G=[arms[a][i]["sent"]-cases[i]["phrase"] for i in ids if arms[a][i]["sent"]>=0 and not cases[i]["kind"].startswith("stop")]
    src=defaultdict(int); [src.__setitem__(arms[a][i]["source"],src[arms[a][i]["source"]]+1) for i in S if arms[a][i]["stopped"]]
    print(a,"start of the word to stop ms: median",st.median(T),"p90",T[int(len(T)*.9)],"| heard first by",dict(src),"| end of the name to the action, other sounds: median",st.median(G),"p90",sorted(G)[int(len(G)*.9)])
W=defaultdict(int)
for i in S:
    if not arms["present"][i]["stopped"]: W[re.sub(r": .*,",",",why(cases[i],arms["present"][i]))]+=1
print("misses of the present way:",dict(W))
if "-v" in sys.argv:
    for a in arms:
        for i in ids:
            c,r=cases[i],arms[a][i]
            if c["kind"].startswith("stop")!=r["stopped"]: print(a,i,c["kind"],c["said"] or c["warning"],"after name",c.get("after_phrase"),"dB",c.get("db"),"at",r["at"],"sent",r["sent"],r["source"],why(c,r),r["texts"][-2:])
