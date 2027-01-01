"""The sounds of the lab test (StopBench.kt): warnings, stops and other sounds. See README.md."""
import subprocess,sys,os,re,random,json,glob,concurrent.futures as cf,numpy as np,soundfile as sf
from scipy.signal import resample_poly
H=os.environ.get("STOP_EAR", os.path.abspath(".local/stop-ear")); sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); O=H+"/lab"+(sys.argv[1] if len(sys.argv)>1 else ""); T=H+"/labsay"; os.makedirs(O,exist_ok=True); os.makedirs(T,exist_ok=True)
SEED=int(sys.argv[1]) if len(sys.argv)>1 else 1; g=random.Random(SEED); r=np.random.default_rng(SEED); R=24000
V={"Samantha":"Samantha (English (US))"}
def say(v,rate,t):
    f=T+"/"+re.sub("[^A-Za-z0-9]","_",f"{v}_{rate}_{t}")+".wav"
    if not(os.path.exists(f) and os.path.getsize(f)>5000): subprocess.run(["say","-v",V.get(v,v),"-r",str(rate),"-o",f,"--file-format=WAVE","--data-format=LEI16@24000",t],check=True)
    return f
def piper(sid,sp,t):
    f=T+f"/vctk_{sid}_{sp}_"+re.sub("[^A-Za-z]","_",t)+".wav"
    if not os.path.exists(f):
        import piper as pp
        if not hasattr(piper,"v"): piper.v=pp.PiperVoice.load(glob.glob(H+"/tts/vits-piper-en_GB-vctk-medium-int8/*.onnx")[0])
        sf.write(f,np.concatenate([c.audio_float_array for c in piper.v.synthesize(t,pp.SynthesisConfig(speaker_id=sid,length_scale=1/sp))]),piper.v.config.sample_rate)
    return f
def loud(x):  # the loudest part of a long recording
    e=np.convolve(x*x,np.ones(2400)/2400,"same"); a=max(0,int(e.argmax())-int(.5*R)); return x[a:a+int(2.2*R)]
def trim(x):
    e=np.sqrt(np.convolve(x*x,np.ones(480)/480,"same")); i=np.where(e>max(e.max()*.05,1e-4))[0]; return x[max(0,i[0]-120):i[-1]+240]
def rd(f):
    x,s=sf.read(f,dtype="float64"); x=x if x.ndim==1 else x.mean(1); return x if s==R else resample_poly(x,R//np.gcd(R,s),s//np.gcd(R,s))
rms=lambda x: float(np.sqrt((x*x).mean())+1e-9)
warn=["Calling Dana.","Calling Sam Porter.","Calling Oak Pharmacy.","Sending a message to Ben Carter.","Sending a message to Emma Baker.","Calling Uncle Bob."]
echoes=["Calling Scott.","Calling Chantal.","Sending a message to Stefan.","Calling the Coffee Shop.","Sending a message to Kendall. See you at the top.","Calling Mr. Stopford.","Calling Candice.","Sending a message to Tom. I'll stop by at six.","Sending a message to Pop. Still on for lunch?","Calling Steph."]
cases=[]; J=lambda f: json.load(open(f))
# Never what an earlier round played, and nothing that training or the choice of the limit has seen: other recordings, other speakers, other voices.
used={x for f in glob.glob(H+"/lab*/cases.json") if not f.startswith(O+"/") for c in J(f) if c.get("src") for x in c["src"]}
def files(pattern,n,skip=()):
    F=[p for p in sorted(glob.glob(H+pattern)) if os.path.basename(p) not in used|set(skip)]; g.shuffle(F); return F[:n]
speakers=g.sample(range(109),60)
words=["Stop.","Stop!","Stop.","Stop!","Cancel.","Cancel!","Stop, stop.","No, stop.","Wait, stop.","Velrin, stop.","Stop, Velrin.","Please stop.","Cancel that.","Oh no, cancel.","Velrin, cancel."]
for i in range(45): cases.append(dict(kind="stop",said=words[i%15],src=("piper",speakers[i],round(g.uniform(.8,1.3),2),words[i%15])))
for p in files("/speechcommands/stop/*.wav",50): cases.append(dict(kind="stop_real",said="Stop",src=("file",p)))
for p in files("/mswcx/test/stop__*.opus",25)+files("/mswcx/test/cancel__*.opus",5): cases.append(dict(kind="stop_cut",said=os.path.basename(p).split("__")[0],src=("file",p)))
for v,t in [("Alice","Stop!"),("Luciana","Stop!"),("Joana","Stop!"),("Xander","Stop!"),("Alva","Stop!"),("Zosia","Stop!"),("Ellen","Stop!"),("Ioana","Stop!"),("Tünde","Stop!")]: cases.append(dict(kind="stop_foreign",said=t,src=("say",v,180,t)))
E=[i for i in J(H+"/fsd/index.json") if i["set"]=="eval"]; g.shuffle(E)
for group,n in [(("Cough",),30),(("Respiratory_sounds",),8),(("Sneeze",),6),(("Laughter","Chuckle_and_chortle","Giggle"),9),(("Bark","Dog"),7),(("Door","Slam","Sliding_door"),6),(("Knock","Tap"),6),(("Clapping","Keys_jangling","Dishes_and_pots_and_pans","Thump_and_thud","Drawer_open_or_close","Crack","Glass"),8)]:
    for i in [i for i in E if i["cls"] in group][:n]: cases.append(dict(kind="throat" if group[0] in("Cough","Respiratory_sounds","Sneeze","Laughter") else "noise",said=i["cls"],src=("loud",f"{H}/fsd/eval/{i['id']}.wav")))
tv=sorted(glob.glob(H+"/libritest/**/*.flac",recursive=True)); g.shuffle(tv)
for p in tv[:15]: cases.append(dict(kind="tv",said="speech",src=("tv",p)))
for p in files("/mswcx/test/near__*.opus",18)+files("/mswcx/test/far__*.opus",8): cases.append(dict(kind="other_real",said=os.path.basename(p).split("__")[1].split("_")[0],src=("file",p)))
for i,t in enumerate(["Don't stop.","Don't cancel it.","No, don't stop.","Yes, do it.","Go on.","Stock.","Stuff.","Top.","Council."]): cases.append(dict(kind="other_words",said=t,src=("piper",speakers[45+i],1.0,t)))
echoes=["Calling Stacy Hopper.","Calling Stan.","Sending a message to Pepe. Got the stuff.","Calling Doctor Counsell.","Calling the Corner Shop.","Sending a message to Astrid.","Calling Christopher.","Sending a message to Scotty. See you.","Calling Mr. Stoppard.","Calling Kansas Pizza."]
for i in range(12): cases.append(dict(kind="own_voice",said="",src=None,echo=echoes[i%10],loud=i%2==0))
for i in range(3): cases.append(dict(kind="silence",said="",src=None))
jobs=[c["src"][1:] for c in cases if c["src"] and c["src"][0]=="say"]+[("Samantha",190,t) for t in warn+echoes]
with cf.ThreadPoolExecutor(4) as e: list(e.map(lambda j: say(*j),jobs))
for i,c in enumerate(cases):
    text=c.get("echo") or warn[i%6]; w=trim(rd(say("Samantha",190,text))); w=w/rms(w)*.08
    lead=int(.3*R); lead_text=re.match(r"[^.]*(?:Mr\. )?[^.]*\.",text).group(0)
    P=lead+len(trim(rd(say("Samantha",190,lead_text)))) if lead_text!=text else lead+len(w)
    clip=np.concatenate([np.zeros(lead),w,np.zeros(int(.2*R))])
    n=P+int(5.0*R); m=r.normal(0,1,n)*10**(g.uniform(-66,-50)/20)
    # the loudspeaker in the microphone: after the phone's echo canceller, or loud
    lv=10**(-(6 if c.get("loud") else g.choice([12,18,26]))/20); d=int(.09*R); L=min(len(clip),n-d); c["echo_db"]=round(20*np.log10(lv)); m[d:d+L]+=clip[:L]*lv
    if c["src"]:
        if c["src"][0]=="tv": x=rd(c["src"][1])[:int(4.5*R)]; at=lead
        else:
            k=c["src"]; x=rd(say(*k[1:]) if k[0]=="say" else piper(*k[1:]) if k[0]=="piper" else k[1]); x=trim(loud(x) if k[0]=="loud" else x)[:int(2.2*R)]; at=P+int(g.uniform(-.7,1.35)*R)
        db=g.uniform(-40,-16); x=x/rms(x)*10**(db/20); L=min(len(x),n-at); m[at:at+L]+=x[:L]; c.update(on=round((at/R)*1000),end=round((at+L)/R*1000),after_phrase=round((at-P)/R*1000),db=round(db))
    c.update(id=i,warning=text,phrase=round(P/R*1000),src=None if not c["src"] else [str(q).split("/")[-1] for q in c["src"]])
    for nme,a in(("clip",clip),("mic",m)): (np.clip(a,-1,1)*32767).astype("<i2").tofile(f"{O}/{nme}{i:03d}.pcm")
json.dump(cases,open(O+"/cases.json","w"),indent=0); from collections import Counter; print(len(cases),Counter(c["kind"] for c in cases))
