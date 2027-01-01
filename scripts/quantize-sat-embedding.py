#!/usr/bin/env python3
"""Experimental packed signed 4-bit (symmetric [-7,7]) row-wise XLM-R embedding compression.
The transformer layers remain unchanged FP16. Only looked-up token rows are unpacked.
"""
import argparse
import onnx
import numpy as np
from onnx import helper,numpy_helper,TensorProto
p=argparse.ArgumentParser();p.add_argument('source');p.add_argument('dest');a=p.parse_args()
m=onnx.load(a.source)
name='roberta.embeddings.word_embeddings.weight'; weight=next(x for x in m.graph.initializer if x.name==name); arr=numpy_helper.to_array(weight); assert arr.dtype==np.float16 and arr.shape[1]%2==0
q=np.empty((arr.shape[0],arr.shape[1]//2),np.uint8);scales=np.empty((arr.shape[0],1),np.float16)
for i in range(0,len(arr),2048):
 block=arr[i:i+2048].astype(np.float32);scale=np.maximum(np.max(np.abs(block),axis=1,keepdims=True)/7.0,np.finfo(np.float16).tiny).astype(np.float16);scales[i:i+2048]=scale;n=(np.rint(block/scale.astype(np.float32)).clip(-7,7)+8).astype(np.uint8);q[i:i+2048]=n[:,::2] | (n[:,1::2]<<4)
node=next(n for n in m.graph.node if n.op_type=='Gather' and n.input[0]==name); idx=list(m.graph.node).index(node);ids=node.input[1];oldout=node.output[0]
nodes=[]
def add(op,ins,out,**kw):
 nodes.append(helper.make_node(op,ins,[out],name='QEmbedding4_'+out,**kw))
 return out
qrows=add('Gather',[name+'_packed',ids],'Q4PackedRows'); scales_out=add('Gather',[name+'_scales',ids],'Q4RowScales'); ints=add('Cast',[qrows],'Q4Ints',to=TensorProto.INT32)
lo=add('Mod',[ints,'Q4Sixteen'],'Q4Lo'); hi=add('Div',[ints,'Q4Sixteen'],'Q4Hi')
lo=add('Unsqueeze',[lo,'Q4Axis'],'Q4LoColumn');hi=add('Unsqueeze',[hi,'Q4Axis'],'Q4HiColumn');both=add('Concat',[lo,hi],'Q4Pair',axis=-1)
flat=add('Reshape',[both,'Q4Shape'],'Q4Unpack'); signed=add('Sub',[flat,'Q4Zero'],'Q4Signed');cast=add('Cast',[signed],'Q4FloatRows',to=TensorProto.FLOAT16);add('Mul',[cast,scales_out],oldout)
m.graph.node.pop(idx)
for j,n in enumerate(nodes):m.graph.node.insert(idx+j,n)
m.graph.initializer.remove(weight);m.graph.initializer.extend([numpy_helper.from_array(q,name+'_packed'),numpy_helper.from_array(scales,name+'_scales'),numpy_helper.from_array(np.array(16,dtype=np.int32),'Q4Sixteen'),numpy_helper.from_array(np.array(8,dtype=np.int32),'Q4Zero'),numpy_helper.from_array(np.array([-1],dtype=np.int64),'Q4Axis'),numpy_helper.from_array(np.array([0,0,arr.shape[1]],dtype=np.int64),'Q4Shape')]);onnx.save(m,a.dest)
