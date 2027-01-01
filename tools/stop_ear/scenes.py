"""Training scenes (a word in a room, with noise or a television behind it) put through the recogniser. See README.md."""
import sys,glob,random,os,re,json,hashlib,numpy as np,soundfile as sf
sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); from common import *
from scipy.signal import resample_poly
from concurrent.futures import ProcessPoolExecutor
SR=16000; L=int(SR*4.2)
test=set(open(H+"/sctrain/testing_list.txt").read().split()); val=set(open(H+"/sctrain/validation_list.txt").read().split())
def rd(p):
    x,s=sf.read(p,dtype="float32"); x=x if x.ndim==1 else x.mean(1)
    return x if s==SR else resample_poly(x,SR//np.gcd(SR,s),s//np.gcd(SR,s)).astype("float32")
def trim(x):
    f=np.sqrt(np.convolve(x*x,np.ones(320)/320,"same")); th=max(f.max()*0.06,1e-4); i=np.where(f>th)[0]
    return x[max(0,i[0]-160):i[-1]+320] if len(i) else x
def rms(x): return float(np.sqrt((x*x).mean())+1e-9)
libri=sorted(glob.glob(H+"/libri/**/*.flac",recursive=True))
bad=set()
for t in glob.glob(H+"/libri/**/*.trans.txt",recursive=True):
    for l in open(t):
        if re.search(r"\b(STOP\w*|CANCEL\w*)\b",l): bad.add(l.split()[0])
libri=[p for p in libri if os.path.basename(p)[:-5] not in bad]
spk=sorted({p.split("/")[-3] for p in libri}); vs=set(spk[::5])
bg=[rd(p) for p in glob.glob(H+"/sctrain/_background_noise_/*.wav")]
words=[w for w in os.listdir(H+"/sctrain") if os.path.isdir(H+"/sctrain/"+w) and w not in("_background_noise_","stop")]
fsd=[i for i in json.load(open(H+"/fsd/index.json")) if i["set"]=="dev"]
fifth=lambda s: int(hashlib.md5(s.encode()).hexdigest(),16)%5==0  # a fifth of the speakers and recordings is kept to choose the limit on
def pool(split):
    ok=lambda p:(lambda k:(k in val) if split=="val" else (k not in val and k not in test))("/".join(p.split("/")[-2:]))
    here=lambda key: fifth(key)==(split=="val")
    P={"stop":[p for p in glob.glob(H+"/sctrain/stop/*.wav") if ok(p)],"other":[p for w in words for p in glob.glob(f"{H}/sctrain/{w}/*.wav") if ok(p)],
       "libri":[p for p in libri if (p.split("/")[-3] in vs)==(split=="val")]}
    T=[p for p in glob.glob(H+"/say2/*.wav") if here(p.split("__")[1])]
    P["tstop"]=[p for p in T if "/stop__" in p]; P["tcancel"]=[p for p in T if "/cancel__" in p]; P["tneg"]=[p for p in T if "/neg__" in p or "/near__" in p]
    # Words cut from sentences read by many people. The same recording holds one word only, so its number stands for the speaker.
    M=[p for p in glob.glob(H+"/mswcx/dev/*.opus") if here(p.split("_")[-1])]
    for a,b in(("mstop","/stop__"),("mcancel","/cancel__"),("mnear","/near__"),("mfar","/far__")): P[a]=[p for p in M if b in p]
    N=[i for i in fsd if here(i["by"])]; V={"Cough","Sneeze","Respiratory_sounds","Laughter","Chuckle_and_chortle","Giggle","Gasp","Sigh","Breathing","Burping_and_eructation","Shout","Screaming"}
    P["throat"]=[f"{H}/fsd/dev/{i['id']}.wav" for i in N if i["cls"] in V]; P["noise"]=[f"{H}/fsd/dev/{i['id']}.wav" for i in N if i["cls"] not in V]
    return P
LABEL={"stop":1,"tstop":1,"mstop":1,"tcancel":2,"mcancel":2}
MIX=[("stop",22),("tstop",12),("mstop",4),("tcancel",13),("mcancel",3),("other",9),("tneg",9),("mnear",10),("mfar",4),("libri",7),("throat",14),("noise",9),("none",2)]
def one(P,kind,g):
    x=rd(g.choice(P[kind]))
    if kind in("throat","noise") and len(x)>SR*2.2:  # the loudest part of a long recording, or any
        e=np.convolve(x*x,np.ones(1600)/1600,"same"); c=int(e.argmax()) if g.random()<.7 else g.randrange(len(x)); a=max(0,c-int(SR*g.uniform(.2,1.))); x=x[a:a+int(SR*2.2)]
    return trim(x)
def scene(a):
    seed,split=a; g=random.Random(seed); r=np.random.default_rng(seed); P=scene.P
    x=np.zeros(L,"float32"); names,w=zip(*[m for m in MIX if m[0]=="none" or P[m[0]]]); kind=g.choices(names,w)[0]
    label=LABEL.get(kind,0); on=end=-1
    level=10**(g.uniform(-40,-12)/20)
    if kind not in("libri","none"):
        w=one(P,kind,g); w=w/rms(w)*level
        if g.random()<.5:
            n=int(len(w)/g.uniform(.85,1.18)); w=np.interp(np.linspace(0,len(w)-1,n),np.arange(len(w)),w).astype("float32")
        w=w[:int(SR*(2.2 if kind in("throat","noise") else 1.6))]; at=int(SR*g.uniform(.5,2.0)); w=w[:L-at]; x[at:at+len(w)]+=w; on,end=at/SR,(at+len(w))/SR
        if g.random()<.4:  # words or a sound just before
            k0=g.choices(["libri","other","throat"],[5,3,2])[0]; c=one(P,k0,g) if k0=="throat" else trim(rd(g.choice(P[k0]))); c=c/rms(c)*level; gap=int(SR*g.uniform(.03,.4)); k=min(len(c),max(0,at-gap))
            if k: x[at-gap-k:at-gap]+=c[-k:] if g.random()<.5 else c[:k]
    if kind=="libri": c=rd(g.choice(P["libri"]))[:L]; x[:len(c)]+=c/rms(c)*level
    if g.random()<.35:  # television or the assistant's own voice behind it
        c=rd(g.choice(P["libri"])); s=g.randrange(max(1,len(c)-L)); c=c[s:s+L]; x[:len(c)]+=c/rms(c)*level*10**(-g.uniform(5,25)/20)
    if g.random()<.4:  # a room
        n=int(SR*g.uniform(.05,.35)); h=r.normal(0,1,n)*np.exp(-np.arange(n)/(n/6.)); h[0]=0; h=h/np.sqrt((h*h).sum())*g.uniform(.2,.8); h[0]=1
        x=np.convolve(x,h)[:L].astype("float32")
    b=g.choice(bg); s=g.randrange(len(b)-L); b=b[s:s+L] if g.random()<.7 else r.normal(0,1,L)
    x=x+(b/rms(b)*level*10**(-g.uniform(3,35)/20)).astype("float32")
    if g.random()<.3: x=np.convolve(x,[g.uniform(-.5,.5),1.])[:L]
    return np.clip(x,-1,1).astype("float32"),label,on,end,names.index(kind) if kind in names else -1,kind
def batch(a):
    split,seeds=a
    if not hasattr(scene,"P") or scene.S!=split: scene.P=pool(split); scene.S=split
    if not hasattr(batch,"E"): batch.E=Enc()
    S=[scene((s,split)) for s in seeds]; F=np.stack([fbank(s[0]) for s in S])
    return batch.E.run(F).astype("float16"),np.array([s[1] for s in S]),np.array([[s[2],s[3]] for s in S]),np.array([s[5] for s in S])
if __name__=="__main__":
    split,n,base=sys.argv[1],int(sys.argv[2]),int(sys.argv[3]); J=[(split,list(range(base+i,base+i+16))) for i in range(0,n,16)]
    with ProcessPoolExecutor(int(os.environ.get("WORKERS","5"))) as e: R=list(e.map(batch,J,chunksize=4))
    np.save(f"{H}/emb2_{split}.npy",np.concatenate([r[0] for r in R])); np.savez(f"{H}/emb2_{split}.npz",y=np.concatenate([r[1] for r in R]),t=np.concatenate([r[2] for r in R]),k=np.concatenate([r[3] for r in R])); print(split,sum(len(r[1]) for r in R),R[0][0].shape,{k:len(v) for k,v in pool(split).items()})
