"""What the second listener alone does with the sounds of a lab round, for several limits, without a phone: python replay.py LAB_FOLDER HEAD.pt [HEAD.pt ...] [-v LIMIT]"""
import sys,os,json,re,numpy as np,torch
sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); from common import *; import train
from collections import defaultdict
NEG=set("not never dont cannot cant wont wouldnt shouldnt didnt doesnt without".split()); BET=set("you ever going to want need have".split()); STOPS=("stop","cancel")
W=lambda s:[w for w in re.split(r"[^a-z0-9]+",s.lower().replace("'","")) if w]
def common(a,b):
    d=np.zeros((len(a)+1,len(b)+1),int)
    for i in range(len(a)):
        for j in range(len(b)): d[i+1,j+1]=d[i,j]+1 if a[i]==b[j] else max(d[i,j+1],d[i+1,j])
    return d[-1,-1]
def heard(said,own):  # SpokenStop.heard with begun
    if len(said)==1: return said[0] in STOPS
    if [w for w in said if w!="velrin"] in(["stop"],["cancel"]): return True
    for k,w in enumerate(said):
        if w not in STOPS: continue
        i=k-1
        while i>=0 and said[i] in BET: i-=1
        if i>=0 and said[i] in NEG: continue
        echo=False
        for p in range(len(own)):
            if not own[p].startswith(w): continue
            b,a,ob,oa=said[max(0,k-6):k],said[k+1:k+7],own[max(0,p-6):p],own[p+1:p+7]
            if k>0 and k==p and b==ob: echo=True
            if ((b and ob and b[-1]==ob[-1]) or (a and oa and a[0]==oa[0])) and common(b,ob)+common(a,oa)>=2: echo=True
        if not echo: return True
    return False
def words(pieces):
    out=[]
    for p,f in pieces:
        if p.startswith("\u2581") or not out: out.append([p.replace("\u2581",""),f])
        else: out[-1][0]+=p
    return [w for w in out if w[0]]
def ear(shift,odds,written,own,limit):  # StopEar.judge
    wait=any(w.startswith(STOPS) for w in own); stops=[]
    line=lambda s:[q for a,_ in s for q in W(a)]
    for look in range(len(odds)//8):
        first=look*8; end=first+8; due=first if wait else end; seen=[w for w in written if w[1]<end]
        stops+=[(STOPS[int(odds[f,1:].argmax())],f) for f in range(first,end) if odds[f,1:].max()>limit]
        last=0
        if not wait:
            for i in range(len(seen)-1,0,-1):
                if seen[i][1]-seen[i-1][1]>20: last=i; break
        S=seen[last:]; fresh=S and S[-1][1]>=due and any(w.startswith(STOPS) for w in W(S[-1][0]))
        t=((look*32+45)*10)-shift/16
        if heard(line(S[:-1] if fresh else S),own): return t
        for w,at in [s for s in stops if s[1]<due]:
            before=[x for x in S if x[1]<at-9]; same=wait or not before or at-9-before[-1][1]<=20
            if heard(line(before if same else [])+[w]+line([x for x in S if x[1]>at]),own): return t
        stops=[s for s in stops if s[1]>=due]
def rows(D,heads):
    cases=json.load(open(D+"/cases.json")); enc=Enc(3); M=[]
    for h in heads:
        sd=torch.load(h); m=train.Head(sd["a.weight"].shape[0]); m.load_state_dict(sd); m.eval(); M.append(m)
    for c in cases:
        x=np.fromfile(f"{D}/mic{c['id']:03d}.pcm","<i2").astype("float32")/32768; y=np.interp(np.arange(int(len(x)*2/3))*1.5,np.arange(len(x)),x).astype("float32"); S=[]
        for sh in(0,2560):
            E=enc.run(fbank(np.concatenate([np.zeros(sh,"float32"),y]))[None])
            with torch.no_grad(): S.append((sh,[torch.softmax(m(torch.tensor(E).float()),-1)[0].numpy() for m in M],words(enc.greedy(E[0]))))
        yield c,S
if __name__=="__main__":
    A=[a for a in sys.argv[2:] if a.endswith(".pt")]; show=float(sys.argv[sys.argv.index("-v")+1]) if "-v" in sys.argv else None; R=list(rows(sys.argv[1],A))
    for k,h in enumerate(A):
        for limit in sorted({.5,.7,.8,.88,.9,.95,.98}|({show} if show else set())):
            n=defaultdict(lambda:[0,0])
            for c,S in R:
                T=[t for t in(ear(sh,o[k],w,W(c["warning"]),limit) for sh,o,w in S) if t is not None]; t=min(T) if T else None; stop=c["kind"].startswith("stop")
                hit=t is not None and t<=c["phrase"]+2350 and (t>c["on"] if stop else True); n[c["kind"]][0]+=hit; n[c["kind"]][1]+=1
                if show==limit and hit!=stop: print("  ",c["id"],c["kind"],c["said"] or c["warning"],c.get("db"),c.get("after_phrase"),t," ".join(a for a,_ in S[0][2])[-70:])
            s=[sum(v[i] for q,v in n.items() if q.startswith("stop")) for i in(0,1)]; o=[sum(v[i] for q,v in n.items() if not q.startswith("stop")) for i in(0,1)]
            print(os.path.basename(h),limit,"stops",s,"others",o,{q:tuple(v) for q,v in n.items()},flush=True)
