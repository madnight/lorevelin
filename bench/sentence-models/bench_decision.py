#!/usr/bin/env python3
"""CPU experiment for Lorevelin SBD; reuse exact gold rows and boundary scorer.
Run with Python, numpy, onnxruntime, and optionally decima-ai installed:
  python bench_decision.py --bench /path/to/bench/sentence-segmentation --models /path/to/modeldir --engine nnsplit
Model files are described in results README. NNSplit preprocessing adapted from the MIT
project's nnsplit/src/lib.rs (default window lengths/stride/padding/threshold).
"""
import argparse, csv, hashlib, json, os, re, resource, statistics, sys, time
from pathlib import Path
import numpy as np
import onnxruntime as ort

PUNCT = re.compile(r'''[.!?…]+(?:[ ]?["“”«»‘’'›‹)\]}])*''')
CONTEXT=128

def candidates(t):
    return [m for m in PUNCT.finditer(t) if m.end() < len(t)]

def u16(t): return len(t.encode('utf-16-le'))//2

def clean_offsets(text, offsets):
    return {u16(text[:i].rstrip()) for i in offsets if 0 < i < len(text) and text[:i].rstrip()}

class NNSplit:
    def __init__(self, path):
        opts=ort.SessionOptions();opts.intra_op_num_threads=1;opts.inter_op_num_threads=1
        self.session=ort.InferenceSession(str(path),sess_options=opts,providers=['CPUExecutionProvider'])
        meta=json.loads(self.session.get_modelmeta().custom_metadata_map['split_sequence'])
        assert meta['instructions'][0] == ['Sentence',{'PredictionIndex':0}]
    def predict(self,text):
        data=text.encode('utf-8'); n=len(data); length=((n+11)//2)*2; inp=np.zeros(length,np.uint8); inp[5:5+n]=np.frombuffer(data,dtype=np.uint8)
        starts=[]; end=start=0
        while end!=length:
            end=min(start+500,length);start=max(0,end-500);starts.append((start,end));start+=250
        windows=np.stack([inp[s:e] for s,e in starts]); output=self.session.run(None,{'input':windows})[0][:,:,0]
        pred=np.zeros(length,np.float32); count=np.zeros(length,np.float32)
        for (start,end),p in zip(starts,output): pred[start:end]+=p;count[start:end]+=1
        p=(pred/count)[5:n+5]; offsets=[]; prev=0
        for end in np.where(p>0.8)[0]+1:
            end=int(end)
            if end<=prev: continue
            while end<n and data[end]&0xc0 == 0x80: end+=1
            offsets.append(len(data[:end].decode('utf-8')));prev=end
        return clean_offsets(text,offsets)

def context(t,m):
    a,b=m.span(); start=max(0,a-CONTEXT); stop=min(len(t),b+CONTEXT)
    return t[start:a]+'['+t[a:b]+']'+t[b:stop]

def main():
    ap=argparse.ArgumentParser();ap.add_argument('--bench',type=Path,required=True);ap.add_argument('--models',type=Path,required=True);ap.add_argument('--engine',choices=['nnsplit','decima','decima-english'],required=True);ap.add_argument('--out',type=Path,required=True);a=ap.parse_args()
    sys.path.insert(0,str(a.bench));from run import read_rows,score
    rows=read_rows();num_candidates=sum(len(candidates(r['text'])) for r in rows)
    assert all(r['gold'] <= {u16(r['text'][:m.end()]) for m in candidates(r['text'])} for r in rows)
    methods={}; t0=time.perf_counter()
    if a.engine=='nnsplit':
        files=[a.models/'nnsplit'/f'{l}.onnx' for l in ['de','en']]; sessions={l:NNSplit(f) for l,f in zip(['de','en'],files)}
        load_s=time.perf_counter()-t0
        def run():
            v={};lat=[];s=time.perf_counter()
            for r in rows:
                x=time.perf_counter(); found=sessions[r['language']].predict(r['text']); candidate_offsets={u16(r['text'][:m.end()]) for m in candidates(r['text'])};lat.append((time.perf_counter()-x)*1000)
                v[r['id'],'nnsplit']=found; v[r['id'],'nnsplit-candidates']=found&candidate_offsets
            return v,(time.perf_counter()-s)*1000,lat
        for lang,s in sessions.items():s.predict('Das ist ein Test. Hallo!')
        runs=[run() for _ in range(3)]; values=runs[0][0]; assert all(v==values for v,_,_ in runs)
        times=[t for _,t,_ in runs]; latency=runs[0][2]; names=['nnsplit','nnsplit-candidates']; raw=[]
    else:
        from decima import Decima,Question
        folder=a.models/'decima'; files=list(folder.rglob('*'));files=[f for f in files if f.is_file()]; model=Decima.from_pretrained(folder,threads=1);load_s=time.perf_counter()-t0
        en=Question('Does the marked punctuation end a sentence or occur within the same sentence?',['ends a sentence','inside a sentence'],lang='en');de=Question('Beendet das markierte Satzzeichen einen Satz, oder steht es innerhalb desselben Satzes?',['Satzende','innerhalb eines Satzes'],lang='de')
        qs={'en':en,'de':de if a.engine=='decima' else en}; values={};latency=[];raw=[];names=[a.engine]
        for q in qs.values(): model.decide('This is a test[.] This is another sentence.',q)
        start=time.perf_counter()
        for j,r in enumerate(rows):
            found=set()
            for m in candidates(r['text']):
                x=time.perf_counter(); prediction=model.decide(context(r['text'],m),qs[r['language']]); latency.append((time.perf_counter()-x)*1000)
                offset=u16(r['text'][:m.end()]);p=prediction.probs[0];positive=p>prediction.probs[1]
                if positive:found.add(offset)
                raw.append(dict(id=r['id'],offset=offset,positive=positive,p=p,gold=offset in r['gold']))
                assert not prediction.meta.get('truncated')
            values[r['id'],a.engine]=found
            if (j+1)%50==0:print(f'progress {j+1}/{len(rows)}',file=sys.stderr,flush=True)
        times=[(time.perf_counter()-start)*1000]
    groups={'all':rows}
    for lang in ['de','en']:
        groups[lang+'-all']=[r for r in rows if r['language']==lang]
        for group in ['wikipedia','synthetic']:
            groups[lang+'-'+group]=[r for r in rows if r['language']==lang and r['group']==group]
    groups['de-date']=[r for r in rows if r['language']=='de' and r['category']=='date']
    result={k:{m:score(v,values,m) for m in names} for k,v in groups.items()}
    result['runtime']={'engine':a.engine,'load_ms':load_s*1000,'corpus_ms_runs':times,'corpus_ms_median':statistics.median(times),'latency_unit':'passage' if a.engine=='nnsplit' else 'candidate','latency_ms_median':statistics.median(latency),'latency_ms_p95':float(np.percentile(latency,95)),'candidates':num_candidates,'passages':len(rows),'text_chars':sum(len(r['text']) for r in rows),'peak_rss_kib':resource.getrusage(resource.RUSAGE_SELF).ru_maxrss,'model_bytes':sum(f.stat().st_size for f in files),'model_files':{str(f.relative_to(a.models)):{'bytes':f.stat().st_size,'sha256':hashlib.sha256(f.read_bytes()).hexdigest()} for f in files},'threads':1,'ort':ort.__version__}
    a.out.mkdir(parents=True,exist_ok=True)
    (a.out/(a.engine+'-metrics.json')).write_text(json.dumps(result,indent=2)+'\n')
    (a.out/(a.engine+'-predictions.json')).write_text(json.dumps([{'id':i,'method':m,'offsets':sorted(o)} for (i,m),o in values.items()],indent=2)+'\n')
    if raw:(a.out/(a.engine+'-probabilities.json')).write_text(json.dumps(raw,indent=2)+'\n')
    print(json.dumps(result,indent=2))

if __name__=='__main__':main()
