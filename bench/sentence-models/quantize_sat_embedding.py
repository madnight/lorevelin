#!/usr/bin/env python3
"""Experimental weight-only symmetric row-wise INT8 XLM-R embedding compression.
The transformer layers are unchanged FP16. Gather quantized rows and corresponding scales;
dequantize only looked-up rows, not the entire table. This is NOT a full INT8 transformer.
"""
import argparse
import onnx
import numpy as np
from onnx import helper,numpy_helper,TensorProto
p=argparse.ArgumentParser();p.add_argument('source');p.add_argument('dest');a=p.parse_args()
m=onnx.load(a.source)
name='roberta.embeddings.word_embeddings.weight'; weight=next(x for x in m.graph.initializer if x.name==name); arr=numpy_helper.to_array(weight); assert arr.dtype==np.float16
q=np.empty(arr.shape,np.int8);scales=np.empty((arr.shape[0],1),np.float16)
for i in range(0,len(arr),2048):
 block=arr[i:i+2048].astype(np.float32);scale=np.maximum(np.max(np.abs(block),axis=1,keepdims=True)/127.0,np.finfo(np.float16).tiny).astype(np.float16);scales[i:i+2048]=scale;q[i:i+2048]=np.rint(block/scale.astype(np.float32)).clip(-127,127).astype(np.int8)
# Preserve original Gather output name to preserve downstream graph shape semantics.
node=next(n for n in m.graph.node if n.op_type=='Gather' and n.input[0]==name); idx=list(m.graph.node).index(node);ids=node.input[1];oldout=node.output[0]
nodes=[helper.make_node('Gather',[name+'_int8',ids],[name+'_qrows'],name='GatherInt8WordRows'),helper.make_node('Gather',[name+'_scales',ids],[name+'_row_scales'],name='GatherWordScales'),helper.make_node('Cast',[name+'_qrows'],[name+'_float_rows'],name='CastRowsFP16',to=TensorProto.FLOAT16),helper.make_node('Mul',[name+'_float_rows',name+'_row_scales'],[oldout],name='DequantizeGatheredRows')]
m.graph.node.pop(idx)
for j,n in enumerate(nodes):m.graph.node.insert(idx+j,n)
m.graph.initializer.remove(weight);m.graph.initializer.extend([numpy_helper.from_array(q,name+'_int8'),numpy_helper.from_array(scales,name+'_scales')]);onnx.save(m,a.dest)
