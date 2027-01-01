"""Writes the files for phone/src/main/assets/stop. See README.md."""
import sys,os,torch,shutil,numpy as np
sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); from common import *; import train as hd
sd=torch.load(sys.argv[2] if len(sys.argv)>2 else H+"/head2.pt"); m=hd.Head(sd["a.weight"].shape[0]); m.load_state_dict(sd); m.eval()
class X(torch.nn.Module):
    def __init__(s): super().__init__(); s.m=m
    def forward(s,x): return torch.softmax(s.m.b(torch.relu(s.m.a(s.m.n(x.transpose(1,2))))).transpose(1,2),-1)
O=sys.argv[1]; os.makedirs(O,exist_ok=True)
torch.onnx.export(X(),torch.zeros(1,14,320),O+"/head.onnx",input_names=["x"],output_names=["odds"],dynamic_axes={"x":{1:"t"},"odds":{1:"u"}},opset_version=17,dynamo=False)
for n in("encoder","decoder","joiner"): shutil.copy(glob.glob(f"{K}/{n}*int8.onnx")[0],f"{O}/{n}.onnx")
shutil.copy(K+"/tokens.txt",O+"/tokens.txt")
s=ort.InferenceSession(O+"/head.onnx"); x=np.random.randn(1,14,320).astype("float32"); a=s.run(None,{"x":x})[0]
m.eval()
with torch.no_grad(): b=X()(torch.tensor(x)).numpy()
print(a.shape,abs(a-b).max())
# reference values for the unit test: a tone with a click
t=np.arange(4000)/16000; w=(0.3*np.sin(2*np.pi*440*t)+0.1*np.sin(2*np.pi*3000*t)*(t>.1)).astype("float32"); f=fbank(w); print([ [round(float(f[i,j]),3) for j in(0,10,17,40,66,79)] for i in(0,1,5,12,20)])
