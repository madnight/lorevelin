#!/usr/bin/env python3
"""SaT-3L-SM CPU benchmark using wtpsplit-lite's exact ONNX inference path."""
import argparse,hashlib,json,resource,statistics,sys,time
from pathlib import Path
import numpy as np
import onnxruntime as ort
from wtpsplit_lite import SaT
from bench_decision import candidates,clean_offsets,u16

def main():
 p=argparse.ArgumentParser();p.add_argument('--bench',type=Path,required=True);p.add_argument('--models',type=Path,required=True);p.add_argument('--out',type=Path,required=True);p.add_argument('--model-dir',default='sat');p.add_argument('--label',default='sat-3l-sm');p.add_argument('--threads',type=int,default=1);p.add_argument('--rounds',type=int,default=3);a=p.parse_args()
 sys.path.insert(0,str(a.bench));from run import read_rows,score
 rows=read_rows();num_candidates=sum(len(candidates(r['text'])) for r in rows)
 assert all(r['gold'] <= {u16(r['text'][:m.end()]) for m in candidates(r['text'])} for r in rows)
 opts=ort.SessionOptions();opts.intra_op_num_threads=a.threads;opts.inter_op_num_threads=1
 start=time.perf_counter();model=SaT(a.models/a.model_dir,tokenizer_name_or_path=a.models/'xlmr',ort_providers=['CPUExecutionProvider'],ort_kwargs={'sess_options':opts});load_s=time.perf_counter()-start
 input_info=[(x.name,x.shape,x.type) for x in model.model.get_inputs()];output_info=[(x.name,x.shape,x.type) for x in model.model.get_outputs()]
 names=[a.label,a.label+'-candidates',a.label+'-candidate-max'];times=[]; first=None;results=[]
 model.predict_proba('Das ist ein Test. Hallo!')
 for i in range(a.rounds):
  lat=[];values={};start=time.perf_counter()
  for r in rows:
   t=r['text'];x=time.perf_counter();probs=model.predict_proba(t);found=clean_offsets(t,np.where(probs>0.25)[0]+1);cand=candidates(t);candidate_offsets={u16(t[:m.end()]) for m in cand};cand_max={u16(t[:m.end()]) for m in cand if max(probs[m.start():m.end()])>0.25};lat.append((time.perf_counter()-x)*1000)
   values[r['id'],names[0]]=found; values[r['id'],names[1]]=found&candidate_offsets;values[r['id'],names[2]]=cand_max
  times.append((time.perf_counter()-start)*1000);print('Round',i+1, times[-1],file=sys.stderr,flush=True)
  if first is None: first=values;latency=lat
  else: assert first==values
 values=first
 groups={'all':rows}
 for lang in ['de','en']:
  groups[lang+'-all']=[r for r in rows if r['language']==lang]
  for group in ['wikipedia','synthetic']:groups[lang+'-'+group]=[r for r in rows if r['language']==lang and r['group']==group]
 groups['de-date']=[r for r in rows if r['language']=='de' and r['category']=='date']
 result={k:{m:score(v,values,m) for m in names} for k,v in groups.items()}
 # The lightweight wrapper needs only the fast tokenizer JSON and model config+ONNX file.
 files=[a.models/a.model_dir/'model_optimized.onnx',a.models/a.model_dir/'config.json',a.models/'xlmr'/'tokenizer.json']
 peak=resource.getrusage(resource.RUSAGE_SELF).ru_maxrss
 def digest(f):
  with f.open('rb') as fd:return hashlib.file_digest(fd,'sha256').hexdigest()
 result['runtime']={'engine':a.label,'load_ms':load_s*1000,'corpus_ms_runs':times,'corpus_ms_median':statistics.median(times),'latency_unit':'passage','latency_ms_median':statistics.median(latency),'latency_ms_p95':float(np.percentile(latency,95)),'candidates':num_candidates,'passages':len(rows),'text_chars':sum(len(r['text']) for r in rows),'peak_rss_kib':peak,'model_bytes':sum(f.stat().st_size for f in files),'model_files':{str(f.relative_to(a.models)):{'bytes':f.stat().st_size,'sha256':digest(f)} for f in files},'threads':a.threads,'ort':ort.__version__,'onnx_inputs':input_info,'onnx_outputs':output_info,'threshold':0.25,'native_stride_tokens':256,'native_block_tokens':512}
 a.out.mkdir(parents=True,exist_ok=True)
 (a.out/(a.label+'-metrics.json')).write_text(json.dumps(result,indent=2)+'\n')
 (a.out/(a.label+'-predictions.json')).write_text(json.dumps([{'id':i,'method':m,'offsets':sorted(o)} for (i,m),o in values.items()],indent=2)+'\n')
 print(json.dumps(result,indent=2))

if __name__=='__main__':main()
