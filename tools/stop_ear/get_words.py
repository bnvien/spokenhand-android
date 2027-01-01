""""stop", "cancel" and words close to them from Multilingual Spoken Words. See README.md."""
import sys,os,tarfile,random,collections,glob,io,json,concurrent.futures as cf
H=os.environ.get("STOP_EAR", os.path.abspath(".local/stop-ear"))
def lev(a,b):
    p=list(range(len(b)+1))
    for i,x in enumerate(a,1):
        q=[i]
        for j,y in enumerate(b,1): q.append(min(p[j]+1,q[-1]+1,p[j-1]+(x!=y)))
        p=q
    return p[-1]
def kind(w):
    if w in("stop","cancel"): return w
    if w.startswith("stop") or w.startswith("cancel"): return None   # its own forms are neither
    if 3<=len(w)<=6 and lev(w,"stop")<=2 or 5<=len(w)<=8 and lev(w,"cancel")<=3: return "near"
    return "far"
def shard(a):
    s,f=a; g=random.Random(f); n=collections.Counter(); os.makedirs(f"{H}/mswcx/{s}",exist_ok=True)
    with tarfile.open(f,"r|gz") as t:
        for m in t:
            if not m.isfile(): continue
            b=os.path.basename(m.name); w=b.split("_common_voice")[0]; k=kind(w)
            if k is None or not w.isascii() or not w.isalpha(): continue
            if k=="far" and g.random()>.004: continue
            if k=="near" and n[w]>=(40 if s=="dev" else 6): continue
            n[w]+=1; open(f"{H}/mswcx/{s}/{k}__{b}","wb").write(t.extractfile(m).read())
    return n
if __name__=="__main__":
    J=[(s,f) for s in("dev","test") for f in sorted(glob.glob(f"{H}/mswc/{s}/*.tar.gz"))]
    with cf.ProcessPoolExecutor(8) as e: list(e.map(shard,J))
    for s in("dev","test"):
        F=os.listdir(f"{H}/mswcx/{s}"); print(s,collections.Counter(x.split("__")[0] for x in F)); 
        W=collections.Counter(x.split("__")[1].split("_common")[0] for x in F if x.startswith("near")); print(len(W),"near words, e.g.",[w for w,_ in W.most_common(60)])
