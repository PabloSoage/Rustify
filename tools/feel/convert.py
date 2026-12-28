# Turns musicnn (Jordi Pons, ISC, https://github.com/jordipons/musicnn) into the one small network the core carries
# (core_engine/models/musicnn.onnx): the MSD tags, the MTT tags and the layer before the MSD ones, weights in int8.
# Run it in a folder with musicnn's MSD_musicnn/ and MTT_musicnn/ checkpoints (named ck.*) and its models.py as the
# package `musicnn`; wants tensorflow, onnx and onnxruntime. It ends by comparing both networks with the original.
import os,sys;os.environ['TF_CPP_MIN_LOG_LEVEL']='3';sys.path.insert(0,'.')
import numpy as np,tensorflow as tf,onnx
from onnx import helper as H,numpy_helper as N,TensorProto as P
nodes=[];inits=[]
def w(name,a,q=False,axis=0):
    a=np.asarray(a,np.float32)
    if not q: inits.append(N.from_array(a,name));return name
    ax=tuple(i for i in range(a.ndim) if i!=axis);s=np.maximum(np.abs(a).max(ax),1e-8)/127
    sh=[1]*a.ndim;sh[axis]=-1;v=np.clip(np.round(a/s.reshape(sh)),-127,127).astype(np.int8)
    inits.append(N.from_array(v,name+'_q'));inits.append(N.from_array(s.astype(np.float32).reshape(sh),name+'_s'))
    n(['Cast'],[name+'_q'],name+'_f',to=P.FLOAT);n(['Mul'],[name+'_f',name+'_s'],name);return name
def n(op,i,o,**k): nodes.append(H.make_node(op[0],i,[o],**k));return o
def net(m,q):
    r=tf.train.load_checkpoint(m+'/ck');v={k:r.get_tensor(k) for k in r.get_variable_to_shape_map()}
    pre='model/';g=lambda k:v[pre+k] if pre+k in v else v[k]
    suf=lambda b,i:b if i==0 else f'{b}_{i}'
    def bn(x,i):
        s=suf('batch_normalization',i);p=[w(f'{m}bn{i}{a}',g(f'{s}/{b}')) for a,b in(('g','gamma'),('b','beta'),('m','moving_mean'),('v','moving_variance'))]
        return n(['BatchNormalization'],[x]+p,f'{m}bn{i}',epsilon=1e-3)
    def conv(x,i,pads):
        s=suf('conv2d',i);k=g(s+'/kernel').transpose(3,2,0,1)
        c=n(['Conv'],[x,w(f'{m}c{i}k',k,q),w(f'{m}c{i}b',g(s+'/bias'))],f'{m}c{i}',pads=pads,strides=[1,1],dilations=[1,1],group=1);return n(['Relu'],[c],f'{m}r{i}')
    x=bn('mel',0);fe=[]
    for i,p in enumerate([[3,0,3,0],[3,0,3,0],[63,0,64,0],[31,0,32,0],[15,0,16,0]]):
        y=bn(conv(x,i,p),i+1);y=n(['ReduceMax'],[y,ax3],f'{m}p{i}',keepdims=1);fe.append(n(['Transpose'],[y],f'{m}t{i}',perm=[0,3,2,1]))
    f=n(['Concat'],fe,f'{m}fe',axis=3);prev=f;res=[];last=None
    for j in range(3):
        y=n(['Transpose'],[bn(conv(prev,5+j,[3,0,3,0]),6+j)],f'{m}mt{j}',perm=[0,3,2,1])
        if last: y=n(['Add'],[y,last],f'{m}ma{j}')
        res.append(y);last=prev=y
    a=n(['Concat'],[f]+res,f'{m}all',axis=3)
    mx=n(['ReduceMax'],[a,ax2],f'{m}mx',keepdims=0);mn=n(['ReduceMean'],[a,ax2],f'{m}mn',keepdims=0)   # [B,1,C]
    st=n(['Concat'],[mx,mn],f'{m}st',axis=1);st=n(['Transpose'],[st],f'{m}stt',perm=[0,2,1]);fl=n(['Flatten'],[st],f'{m}fl')
    b=bn(fl,9);d=n(['Add'],[n(['MatMul'],[b,w(m+'d0k',g('dense/kernel'),q,1)],m+'d0'),w(m+'d0b',g('dense/bias'))],m+'d0a')
    e=bn(n(['Relu'],[d],m+'d0r'),10);t=n(['Add'],[n(['MatMul'],[e,w(m+'d1k',g('dense_1/kernel'),q,1)],m+'d1'),w(m+'d1b',g('dense_1/bias'))],m+'d1a')
    return e,n(['Sigmoid'],[t],m+'tags')
def build(path,q):
    global ax2,ax3;nodes.clear();inits.clear();inits.append(N.from_array(np.array([2]),'ax2'));inits.append(N.from_array(np.array([3]),'ax3'));ax2,ax3='ax2','ax3'
    e,t=net('MSD_musicnn',q);e2,t2=net('MTT_musicnn',q)
    F=P.FLOAT;g=H.make_graph(nodes,'musicnn',[H.make_tensor_value_info('mel',F,['n',1,'t',96])],[H.make_tensor_value_info(t,F,['n',50]),H.make_tensor_value_info(t2,F,['n',50]),H.make_tensor_value_info(e,F,['n',200])],inits)
    m=H.make_model(g,opset_imports=[H.make_opsetid('',18)],ir_version=9);onnx.checker.check_model(m);onnx.save(m,path);print(path,os.path.getsize(path))
build('musicnn.f32.onnx',False);build('musicnn.int8.onnx',True)
import onnxruntime as ort
x=(np.random.rand(4,187,96)**3*4).astype('f')
tf.compat.v1.disable_eager_execution();from musicnn import models
o={}
for m in('MSD_musicnn','MTT_musicnn'):
    tf.compat.v1.reset_default_graph()
    with tf.name_scope('model'):
        p=tf.compat.v1.placeholder(tf.float32,[None,187,96]);tr=tf.compat.v1.placeholder(tf.bool);y=models.define_model(p,tr,m,50)
    s=tf.compat.v1.Session();tf.compat.v1.train.Saver().restore(s,m+'/ck');o[m]=s.run([tf.sigmoid(y[0]),y[-1]],{p:x,tr:False})
for f in('f32','int8'):
    a,b,e=ort.InferenceSession(f'musicnn.{f}.onnx').run(None,{'mel':x[:,None]});print(f,abs(a-o['MSD_musicnn'][0]).max(),abs(b-o['MTT_musicnn'][0]).max(),abs(e-o['MSD_musicnn'][1]).max(),abs(e).max())
