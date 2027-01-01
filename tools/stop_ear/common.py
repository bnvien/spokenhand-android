"""The small recogniser as the phone runs it: sound bands, streaming encoder, greedy reading. See README.md."""
import os,glob,numpy as np,onnxruntime as ort,kaldi_native_fbank as knf
H=os.environ.get("STOP_EAR", os.path.abspath(".local/stop-ear"))
K=glob.glob(H+"/models/kws/sherpa*")[0]
def fbank(x):
    o=knf.FbankOptions(); o.frame_opts.dither=0; o.frame_opts.snip_edges=False; o.frame_opts.samp_freq=16000; o.mel_opts.num_bins=80; o.mel_opts.high_freq=-400
    f=knf.OnlineFbank(o); f.accept_waveform(16000,x.tolist()); f.input_finished()
    return np.stack([f.get_frame(i) for i in range(f.num_frames_ready)]).astype("float32")
class Enc:
    def __init__(s,threads=1):
        so=ort.SessionOptions(); so.intra_op_num_threads=threads; so.inter_op_num_threads=1
        n=lambda k: glob.glob(f"{K}/{k}*int8.onnx")[0]
        s.e=ort.InferenceSession(n("encoder"),so); s.d=ort.InferenceSession(n("decoder"),so); s.j=ort.InferenceSession(n("joiner"),so)
        s.ins=[(i.name,i.shape,i.type) for i in s.e.get_inputs()]; s.outs=[o.name for o in s.e.get_outputs()]
        s.tok=[l.split()[0] for l in open(K+"/tokens.txt",encoding="utf8")]
    def init(s,n):
        return {k:np.zeros([n if a=="N" else a for a in sh],"int64" if "int64" in t else "float32") for k,sh,t in s.ins[1:]}
    def run(s,F):  # F: N,T,80 -> N,U,320
        st=s.init(len(F)); out=[]
        for a in range(0,F.shape[1]-45+1,32):
            r=s.e.run(None,{"x":F[:,a:a+45],**st}); out.append(r[0]); st={k[0]:v for k,v in zip(s.ins[1:],r[1:])}
        return np.concatenate(out,1)
    def greedy(s,E):  # one clip: U,320 -> [(piece,frame)]
        ctx=[0,0]; res=[]; d=s.d.run(None,{"y":np.array([ctx])})[0]
        for t in range(len(E)):
            l=s.j.run(None,{"encoder_out":E[t:t+1],"decoder_out":d})[0][0]; k=int(l.argmax())
            if k not in(0,2) and s.tok[k]!="<unk>": res.append((s.tok[k],t)); ctx=[ctx[1],k]; d=s.d.run(None,{"y":np.array([ctx])})[0]
        return res
