# Cuanto se parece la hoja de iOS 26 (Genie.sheet) al iPhone, y que valores la clavan.
# contorno_iphone.json: borde izquierdo y derecho de la tarjeta, fila a fila (y, izq, der; pantalla de 720 de
# ancho), de 9 fotogramas de un video enderezado: 2-6 abriendo, 18-21 cerrando (20 y 21, el icono).
# Uso: .venv/bin/python local-build/contorno_iphone.py  (~20 s). Si cambias Genie.sheet, cambia shape() igual.
import os
import json,numpy as np; from multiprocessing import Pool
D={}
for k,v in json.load(open(os.path.join(os.path.dirname(os.path.abspath(__file__)),'contorno_iphone.json'))).items(): D[int(k)]=np.array(v,float)/720
OP=(2,3,4,5,6); sm=lambda x:(lambda t:t*t*(3-2*t))(min(1.,max(0.,x))); lerp=lambda a,b,t:a+(b-a)*t
IC=.157; V=np.linspace(0,1,24)
# parametros comunes
N=['OPEN_K','TAU','CLOSE_K','LO','HI','SIDEL','FAR','NEAR','EXP','CURVE']
OLD=None
NEW=np.array([.305,.098,.31,.38,.76,.157,.39,.27,2.27,1.35])   # los de Genie.java
def shape(q,p,op,w):
    b=1-np.exp(-(1-p)/q[1]) if op else 1-sm((p-q[3])/(q[4]-q[3])); on=sm(p/.09); k=(q[0] if op else q[2])*b*on
    rnd=min(1,2*b)*on; R=lerp(lerp(.225,.19,sm(p/.3))*w,.11,sm((p-.6)/.4)); base=1.53*R; tf=max(0,(p-.6)/.4)**1.5
    far=lerp(base,lerp(q[6]*w,base,tf),rnd); near=lerp(base,lerp(q[7]*w,base,tf),rnd); return k,far,near,lerp(3.3,q[8],rnd),q[5],q[9]
def shape_old(p,op,w,st=1.):
    k=(.42*(1-p)**.5 if op else .28*(1-sm((p-.3)/.4)))*sm(p/.09)*st; R=lerp(lerp(.225,.19,sm(p/.3))*w,.11,sm((p-.6)/.4)); return k,1.53*R,1.53*R*(1+1.6*k),3.3,.293,1.7
def cont(Y,h,w,S):
    k,far,near,n,left,c=S; i=k*(1-(1-V)**c); sc=1-i; s=((sc[1:]+sc[:-1])/2)**2; y=np.r_[0,np.cumsum(s)]; y=y/y[-1]*h
    L=np.interp(Y,y,i*left*w); R=np.interp(Y,y,w-i*(1-left)*w)
    def cut(r,d):
        r=min(r,w/2); t=np.clip((r-d)/r,0,1); return r*(1-(1-t**n)**(1/n))
    e=cut(far,Y)+cut(near,h-Y); return L+e,R-e
def ferr(n,fn):                                  # mejor ancho y posicion; error medio por lado (en % del ancho), con tope
    a=D[n]; Y=a[:,0]-a[0,0]; h=Y[-1]; best=(9,)
    vis=np.percentile(a[:,2],98.5)-np.percentile(a[:,1],4)
    for w in vis*np.linspace(.99,1.11,13):
        p=min(1,(w-IC)/(1-IC)); L,R=cont(Y,h,w,fn(p,n in OP,w)); 
        dl=a[:,1]-L; dr=a[:,2]-R; ox0=(np.median(dl)+np.median(dr))/2
        for ox in ox0+np.linspace(-.012,.012,9):
            e=(np.minimum(abs(dl-ox),.03*w).mean()+np.minimum(abs(dr-ox),.03*w).mean())/2/w
            if e<best[0]: best=(e,w,ox,p)
    return best
def total(q): return np.mean([ferr(n,lambda p,o,w:shape(q,p,o,w))[0] for n in D])
def run(seed):
    g=np.random.default_rng(seed); q=NEW.copy(); e=total(q); st=np.array([.03,.02,.03,.05,.05,.03,.04,.03,.25,.2])
    lo=np.array([.15,.02,.15,.2,.55,.0,.2,.15,1.9,.8]);hi=np.array([.45,.25,.45,.5,.9,.4,.5,.45,3.5,2.5])
    for i in range(420):
        t=np.clip(q+g.normal(size=10)*st*(g.random(10)<.4)*(.5 if i>250 else 1),lo,hi); f=total(t)
        if f<e:q,e=t,f
    return e,q
if __name__=='__main__':
    show=lambda nm,fn:print(nm,'media %.2f%%'%(100*np.mean([ferr(n,fn)[0] for n in D])),{n:round(100*float(ferr(n,fn)[0]),2) for n in D})
    show('antes (intens 3.0)',lambda p,o,w:shape_old(p,o,w,1.364)); show('antes (2.2)      ',shape_old); show('ahora            ',lambda p,o,w:shape(NEW,p,o,w))
    with Pool(8) as P: r=sorted(P.map(run,range(8)),key=lambda t:t[0])
    for e,q in r[:3]: print('%.3f%%'%(e*100),dict(zip(N,np.round(q,3).tolist())))
    q=r[0][1]; show('afinado          ',lambda p,o,w:shape(q,p,o,w));
    print('p, w, h/w:',{n:(round(ferr(n,lambda p,o,w:shape(q,p,o,w))[3],3),round(ferr(n,lambda p,o,w:shape(q,p,o,w))[1],3),round(float((D[n][-1,0]-D[n][0,0])/ferr(n,lambda p,o,w:shape(q,p,o,w))[1]),3)) for n in D})
