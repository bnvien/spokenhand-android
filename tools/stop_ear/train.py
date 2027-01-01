"""Trains the part that knows a spoken stop. The limit is chosen on speakers and recordings of its own. See README.md."""
import sys,os,numpy as np,torch,torch.nn as nn
sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); from common import *
torch.manual_seed(3); torch.set_num_threads(int(os.environ.get("WORKERS","5")))
K_=7
class Head(nn.Module):
    def __init__(s,h=48): super().__init__(); s.n=nn.BatchNorm1d(320); s.a=nn.Conv1d(320,h,K_); s.d=nn.Dropout(.25); s.b=nn.Conv1d(h,3,1)
    def forward(s,E): x=s.n(E.transpose(1,2)); x=nn.functional.pad(x,(K_-1,0)); return s.b(s.d(torch.relu(s.a(x)))).transpose(1,2)
def load(k): z=np.load(f"{H}/emb2_{k}.npz"); return np.load(f"{H}/emb2_{k}.npy",mmap_mode="r"),torch.tensor(z["y"]),torch.tensor(z["t"]).float(),z["k"]  # the sounds stay on the disk
get=lambda E,j: torch.from_numpy(np.asarray(E[j],"float32"))
def masks(t,y,U): u=torch.arange(U)*0.04; return (u[None]>=t[:,:1])&(u[None]<=t[:,1:]+0.45)&(y[:,None]>0)
def loss(o,y,ins,miss):
    lp=torch.log_softmax(o,-1); none=-(lp[...,0]*(~ins))
    best=lp.gather(2,y[:,None,None].expand(-1,o.shape[1],1))[...,0].masked_fill(~ins,-1e9).max(1).values
    return none.sum(1).mean()/20+none.topk(8,1).values.mean()+miss*(-best[y>0]).mean()  # the loudest wrong moments count
def score(o): return torch.softmax(o,-1)[...,1:].max(-1).values.max(1).values
def table(m,Ev,yv,kv,limits):
    m.eval()
    with torch.no_grad(): s=torch.cat([score(m(get(Ev,slice(i,i+512)))) for i in range(0,len(Ev),512)]).numpy()
    for th in limits: print("  limit",th,{str(k):round(float((s[kv==k]>th).mean()),3) for k in sorted(set(kv))},flush=True)
if __name__=="__main__":
    miss=float(sys.argv[1]) if len(sys.argv)>1 else 1.; h=int(sys.argv[2]) if len(sys.argv)>2 else 48; out=sys.argv[3] if len(sys.argv)>3 else H+"/head2.pt"
    E,y,t,_=load("train"); Ev,yv,tv,kv=load("val"); m=Head(h); op=torch.optim.AdamW(m.parameters(),2e-3,weight_decay=.03); n=len(E); ep=int(os.environ.get("EPOCHS","8"))
    sch=torch.optim.lr_scheduler.OneCycleLR(op,4e-3,total_steps=ep*(n//256)+1)
    for e in range(ep):
        m.train(); P=torch.randperm(n)
        for i in range(0,n-255,256): j=P[i:i+256].sort().values; l=loss(m(get(E,j.numpy())),y[j],masks(t[j],y[j],96),miss); op.zero_grad(); l.backward(); op.step(); sch.step()
        print(e,round(l.item(),3),flush=True)
    torch.save(m.state_dict(),out); table(m,Ev,yv,kv,(.5,.7,.8,.9,.95))
