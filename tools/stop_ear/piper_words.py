"""Training words in 900 computer voices (Piper). See README.md."""
import sys,os,random,numpy as np,soundfile as sf,glob,concurrent.futures as cf,re
import onnxruntime as ort
H=os.environ.get("STOP_EAR", os.path.abspath(".local/stop-ear")); sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); from get_words import kind
def tts(n):
    from piper import PiperVoice
    v=PiperVoice.load(glob.glob(f"{H}/tts/{n}/*.onnx")[0]); so=ort.SessionOptions(); so.intra_op_num_threads=1; v.session=ort.InferenceSession(glob.glob(f"{H}/tts/{n}/*.onnx")[0],so); return v
def say(v,text,sid,sp):
    from piper import SynthesisConfig
    return np.concatenate([c.audio_float_array for c in v.synthesize(text,SynthesisConfig(speaker_id=sid,length_scale=1/sp))]),v.config.sample_rate
def job(a):
    if not hasattr(job,"t"): job.t=tts("vits-piper-en_US-libritts_r-medium-int8")
    k,sid,sp,text,i=a; f=f"{H}/say2/{k}__{sid}__{i}.wav"
    if os.path.exists(f): return 1
    x,sr=say(job.t,text,sid,sp)
    if len(x)<2000: return 0
    sf.write(f,x,sr); return 1
if __name__=="__main__":
    os.makedirs(H+"/say2",exist_ok=True); g=random.Random(9); J=[]; i=0
    vocab=sorted({w.lower() for t in glob.glob(H+"/libri/**/*.trans.txt",recursive=True) for l in open(t) for w in l.split()[1:] if w.isalpha()}); near=[w for w in vocab if kind(w)=="near"]; print(len(near),near[:50])
    for sid in range(900):
        for k,ts in(("stop",["Stop.","Stop!","Stop it.","Stop!"]),("cancel",["Cancel.","Cancel!","Cancel it."])):
            if k=="stop" or sid%2: J.append((k,sid,g.uniform(.8,1.35),g.choice(ts),i)); i+=1
        for _ in range(3): J.append(("near",sid,g.uniform(.8,1.35),g.choice(near).capitalize()+".",i)); i+=1
    with cf.ProcessPoolExecutor(8) as e: r=list(e.map(job,J,chunksize=20))
    print(sum(r),"of",len(J))
