"""Coughs, laughter, barks, doors and other sounds from FSD50K, only clips whose licence is CC0 or CC BY. See README.md."""
import json,csv,urllib.request,os,sys,random,collections,concurrent.futures as cf
H=os.environ.get("STOP_EAR", os.path.abspath(".local/stop-ear")); O=H+"/fsd"; os.makedirs(O,exist_ok=True); U="https://huggingface.co/datasets/Fhrozen/FSD50k/resolve/main/"
def get(u,p):
    if not os.path.exists(p) or os.path.getsize(p)==0:
        for k in range(3):
            try: urllib.request.urlretrieve(U+u,p+".part"); os.replace(p+".part",p); return True
            except Exception as e: err=e
        return False
    return True
C="Cough Sneeze Respiratory_sounds Laughter Chuckle_and_chortle Giggle Bark Dog Door Slam Knock Tap Clapping Crack Thump_and_thud Gasp Sigh Breathing Burping_and_eructation Screaming Shout Cat Keys_jangling Dishes_and_pots_and_pans Cutlery_and_silverware Drawer_open_or_close Cupboard_open_or_close Hammer Wood Glass Mechanical_fan Television Radio Finger_snapping Chewing_and_mastication Sliding_door Zipper_(clothing) Typing Male_speech_and_man_speaking Female_speech_and_woman_speaking Child_speech_and_kid_speaking".split()
random.seed(4); jobs=[]; idx=[]
for s in("dev","eval"):
    get(f"labels/{s}.csv",f"{O}/{s}.csv"); get(f"metadata/{s}_clips_info_FSD50K.json",f"{O}/{s}.json"); info=json.load(open(f"{O}/{s}.json")); os.makedirs(f"{O}/{s}",exist_ok=True)
    rows=[r for r in csv.DictReader(open(f"{O}/{s}.csv"))]; random.shuffle(rows); n=collections.Counter()
    for r in rows:
        L=r["labels"].split(","); lic=info[r["fname"]]["license"]
        if "by-nc" in lic or "sampling" in lic or not("/by/" in lic or "zero" in lic or "publicdomain" in lic): continue
        k=next((c for c in C if c in L),None); cap=(260 if k in C[:9] else 70) if s=="dev" else (60 if k in C[:9] else 12)
        if k and n[k]<cap: n[k]+=1; idx.append(dict(id=r["fname"],set=s,cls=k,labels=L,license=lic,by=info[r["fname"]]["uploader"])); jobs.append((f"clips/{s}/{r['fname']}.wav",f"{O}/{s}/{r['fname']}.wav"))
    print(s,dict(n))
with cf.ThreadPoolExecutor(24) as e: ok=list(e.map(lambda j:get(*j),jobs))
json.dump([i for i,o in zip(idx,ok) if o],open(O+"/index.json","w")); print("got",sum(ok),"of",len(ok))
