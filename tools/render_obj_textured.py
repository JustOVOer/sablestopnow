import sys, math
from pathlib import Path
import numpy as np
from PIL import Image

def load_obj(path):
    vs=[]; vts=[]; fs=[]
    for line in Path(path).read_text(errors='replace').splitlines():
        if line.startswith('v '):
            vs.append([float(x) for x in line.split()[1:4]])
        elif line.startswith('vt '):
            vts.append([float(x) for x in line.split()[1:3]])
        elif line.startswith('f '):
            vi=[]; ti=[]
            for tok in line.split()[1:]:
                p=tok.split('/')
                vi.append(int(p[0])-1)
                ti.append(int(p[1])-1 if len(p)>1 and p[1] else -1)
            if len(vi)>=3:
                fs.append((vi[:3],ti[:3]))
    return np.array(vs,dtype=np.float64), np.array(vts,dtype=np.float64) if vts else None, fs

def checker(size, cell=24):
    a=np.indices((size,size)).sum(axis=0)//cell
    c=np.where(a%2==0,38,52).astype(np.uint8)
    return np.dstack([c,c,c])

def render(obj, tex, out, size=1000, view=(0.75,0.9,0.6), cull=False,
           exposure=1.8, ambient=0.65):
    V,VT,F=load_obj(obj)
    tex_img=Image.open(tex).convert('RGBA')
    T=np.asarray(tex_img)  # y,x,4
    th,tw=T.shape[:2]
    c=(V.min(0)+V.max(0))/2
    V=V-c
    radius=np.linalg.norm(V,axis=1).max()
    if radius<=0: radius=1
    V=V/radius
    f=np.array(view,float); f/=np.linalg.norm(f)
    up=np.array([0,1,0.0])
    if abs(f.dot(up))>0.98: up=np.array([0,0,1.0])
    right=np.cross(f,up); right/=np.linalg.norm(right)
    up2=np.cross(right,f)
    # camera looks along -f; project X right, Y up2, depth f
    X=V@right; Y=V@up2; Z=V@f
    scale=size*0.44/max(np.abs(X).max(),np.abs(Y).max(),1e-9)
    SX=(X*scale+size/2); SY=(-Y*scale+size/2)
    light=np.array([0.35,0.75,0.55]); light/=np.linalg.norm(light)
    img=np.zeros((size,size,3),dtype=np.float32)+np.array([18,20,24],dtype=np.float32)
    zbuf=np.full((size,size),-1e30,dtype=np.float32)
    # precompute per-face 3D normal
    for vi,ti in F:
        if len(vi)<3: continue
        a,b,c3=vi[0],vi[1],vi[2]
        p0=V[a]; p1=V[b]; p2=V[c3]
        n=np.cross(p1-p0,p2-p0)
        if np.linalg.norm(n)<1e-12: continue
        # screen coords
        xs=np.array([SX[a],SX[b],SX[c3]]); ys=np.array([SY[a],SY[b],SY[c3]])
        xmin=max(0,int(math.floor(xs.min()))); xmax=min(size-1,int(math.ceil(xs.max())))
        ymin=max(0,int(math.floor(ys.min()))); ymax=min(size-1,int(math.ceil(ys.max())))
        if xmax<xmin or ymax<ymin: continue
        den=(ys[1]-ys[2])*(xs[0]-xs[2])+(xs[2]-xs[1])*(ys[0]-ys[2])
        if abs(den)<1e-9: continue
        if cull and den>=0: continue  # screen winding (may be flipped)
        # pixel grid
        px=np.arange(xmin,xmax+1)+0.5; py=np.arange(ymin,ymax+1)+0.5
        PX,PY=np.meshgrid(px,py)
        w0=((ys[1]-ys[2])*(PX-xs[2])+(xs[2]-xs[1])*(PY-ys[2]))/den
        w1=((ys[2]-ys[0])*(PX-xs[2])+(xs[0]-xs[2])*(PY-ys[2]))/den
        w2=1.0-w0-w1
        mask=(w0>=-1e-9)&(w1>=-1e-9)&(w2>=-1e-9)
        if not mask.any(): continue
        depth=w0*Z[a]+w1*Z[b]+w2*Z[c3]
        # uv
        u=v=0.0
        if VT is not None and ti[0]>=0 and ti[1]>=0 and ti[2]>=0:
            u=w0*VT[ti[0],0]+w1*VT[ti[1],0]+w2*VT[ti[2],0]
            v=w0*VT[ti[0],1]+w1*VT[ti[1],1]+w2*VT[ti[2],1]
        uu=np.mod(u,1.0); vv=np.mod(v,1.0)
        tx=np.clip((uu*(tw-1)).astype(np.int32),0,tw-1)
        ty=np.clip(((1.0-vv)*(th-1)).astype(np.int32),0,th-1)
        sample=T[ty,tx].astype(np.float32)/255.0
        nn=n/np.linalg.norm(n)
        # two-sided shading
        if nn@f>0: nn=-nn
        shade=ambient+(1.0-ambient)*max(0.0,float(nn@light))
        rgb=sample[:,:,:3]*(shade*exposure*255.0)
        # z update
        zsub=zbuf[ymin:ymax+1,xmin:xmax+1]
        upd=mask & (depth>zsub)
        if upd.any():
            zsub[upd]=depth[upd]
            rgb_sub=img[ymin:ymax+1,xmin:xmax+1]
            rgb_sub[upd]=rgb[upd]
    img=np.clip(img,0,255).astype(np.uint8)
    # 轻微提亮暗部，方便在截图里标注破面/漏面位置。
    img=np.clip((img.astype(np.float32)/255.0)**0.85*255.0,0,255).astype(np.uint8)
    Image.fromarray(img).save(out)
    print('wrote',out,'verts',len(V),'faces',len(F),'tex',tex_img.size)

if __name__=='__main__':
    render(sys.argv[1],sys.argv[2],sys.argv[3],
           int(sys.argv[4]) if len(sys.argv)>4 else 1000,
           tuple(float(x) for x in sys.argv[5].split(',')) if len(sys.argv)>5 else (0.75,0.9,0.6),
           bool(int(sys.argv[6])) if len(sys.argv)>6 else False,
           float(sys.argv[7]) if len(sys.argv)>7 else 1.8,
           float(sys.argv[8]) if len(sys.argv)>8 else 0.65)
