import sys, math
from pathlib import Path
import numpy as np
from PIL import Image, ImageDraw

def load_obj(path):
    vs=[]; fs=[]; vt=[]
    for line in Path(path).read_text(errors='replace').splitlines():
        if line.startswith('v '):
            vs.append([float(x) for x in line.split()[1:4]])
        elif line.startswith('vt '):
            vt.append([float(x) for x in line.split()[1:3]])
        elif line.startswith('f '):
            idx=[]
            for tok in line.split()[1:]:
                a=tok.split('/')[0]
                if a: idx.append(int(a)-1)
            if len(idx)>=3:
                fs.append(idx[:3])
    return np.array(vs,dtype=np.float64), np.array(fs,dtype=np.int32), np.array(vt) if vt else None

def render(path,out,size=900,view=(1.0,0.85,0.55),sliver_color=False):
    V,F,VT=load_obj(path)
    if len(V)==0 or len(F)==0:
        print('empty',path); return
    c=(V.min(0)+V.max(0))/2.0
    V=V-c
    r=np.linalg.norm(V,axis=1).max()
    V=V/r
    # view basis
    f=np.array(view,dtype=float); f/=np.linalg.norm(f)
    up=np.array([0,1,0.0])
    if abs(f.dot(up))>0.98: up=np.array([0,0,1.0])
    right=np.cross(f,up); right/=np.linalg.norm(right)
    up2=np.cross(right,f)
    # camera looks along -f? project x=dot(right), y=dot(up2), depth=dot(f)
    px=V@right; py=V@up2; pz=V@f
    scale=size*0.42/max(np.abs(px).max(),np.abs(py).max(),1e-9)
    X=(px*scale+size/2).astype(np.float64); Y=(-py*scale+size/2).astype(np.float64)
    # per-tri
    A=V[F[:,0]]; B=V[F[:,1]]; C=V[F[:,2]]
    N=np.cross(B-A,C-A)
    area=np.linalg.norm(N,axis=1)*0.5
    Nn=N/np.maximum(np.linalg.norm(N,axis=1)[:,None],1e-12)
    depth=(pz[F[:,0]]+pz[F[:,1]]+pz[F[:,2]])/3.0
    # painter sort far to near: f direction is depth; larger = closer? use ascending
    order=np.argsort(depth)
    img=Image.new('RGB',(size,size),(20,22,26)); d=ImageDraw.Draw(img)
    light=np.array([0.4,0.8,0.45]); light/=np.linalg.norm(light)
    for oi in order:
        i=int(oi)
        a,b,c=F[i]
        # normal orientation: flip toward camera
        n=Nn[i]
        if n.dot(f)>0: n=-n
        shade=0.25+0.75*max(0.0,float(n.dot(light)))
        if sliver_color:
            la=np.linalg.norm(A[i]-B[i]); lb=np.linalg.norm(B[i]-C[i]); lc=np.linalg.norm(C[i]-A[i])
            longest=max(la,lb,lc); shortest=max(min(la,lb,lc),1e-12)
            if area[i]<1e-6 or (area[i]<0.02 and longest/shortest>12):
                shade=0.0
        col=(int(70*shade+20),int(150*shade+20),int(95*shade+20))
        if shade==0.0: col=(230,40,40)
        d.polygon([(X[a],Y[a]),(X[b],Y[b]),(X[c],Y[c])],fill=col)
    img.save(out)
    print('wrote',out,'verts',len(V),'tris',len(F),'area',float(area.sum()))

if __name__=='__main__':
    render(sys.argv[1],sys.argv[2],int(sys.argv[3]) if len(sys.argv)>3 else 900,
           tuple(float(x) for x in sys.argv[4].split(',')) if len(sys.argv)>4 else (1.0,0.85,0.55))
