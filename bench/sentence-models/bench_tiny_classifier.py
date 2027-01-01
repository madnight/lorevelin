#!/usr/bin/env python3
"""A task-specific binary decision model: hashed contextual features + logistic regression.
Train only on pinned UD train corpora; Lorevelin gold passages are evaluation only.
Android inference needs just CRC32, regex, sparse weight sum and a 128 KiB weight vector.
"""
import argparse,hashlib,json,re,resource,statistics,sys,time,zlib
from pathlib import Path
import numpy as np
PUNCT = re.compile(r"""[.!?…]+(?:[ ]?["“”«»‘’'›‹)\]}])*""")
def candidates(t): return [m for m in PUNCT.finditer(t) if m.end()<len(t)]
def u16(t): return len(t.encode('utf-16-le'))//2
DIM=32768;TOKEN=re.compile(r"[\w]+(?:[’'-][\w]+)*|[^\w\s]",re.UNICODE)


def shape(s):
 return ''.join('D' if c.isdigit() else 'U' if c.isupper() else 'L' if c.islower() else c for c in s)

def features(t,m,lang):
 a,b=m.span();left=t[max(0,a-96):a];right=t[b:b+96]; mark=t[a:b]
 # Context features apply uniformly; no handcrafted language-specific abbreviations or date whitelist.
 lw=TOKEN.findall(left);rw=TOKEN.findall(right);lt=lw[-1] if lw else '<BOS>';rt=rw[0] if rw else '<EOS>'
 l2=lw[-2] if len(lw)>1 else '<BOS>';r2=rw[1] if len(rw)>1 else '<EOS>'
 ls,rs=shape(lt),shape(rt);ln,rn=lt.casefold(),rt.casefold()
 fs=['punct='+mark,'lword='+ln,'rword='+rn,'l2word='+l2.casefold(),'r2word='+r2.casefold(), 'lshape='+ls,'rshape='+rs,'lshape/rshape='+ls+'/'+rs,'ls/rs/mark='+ls+'/'+rs+'/'+mark,
 'prev-next='+ln+'/'+rn,'prev-mark='+ln+'/'+mark,'next-mark='+rn+'/'+mark,'prevshape-next='+ls+'/'+rn,'prev-nextshape='+ln+'/'+rs,'llength='+str(min(len(lt),12)),'rlength='+str(min(len(rt),12)),
 'prev-isnumber='+str(lt.isdigit()),'next-isnumber='+str(rt.isdigit()),'prevlast='+lt[-1:],'nextfirst='+rt[:1], 'prev-upper='+str(lt[:1].isupper()),'next-upper='+str(rt[:1].isupper()),'prev-space='+str(bool(left[-1:].isspace())),'next-space='+str(bool(right[:1].isspace())), 'mark-nextspace='+mark+'/'+str(bool(right[:1].isspace())), 'lshape-rshape-space='+ls+'/'+rs+'/'+str(bool(right[:1].isspace()))]
 # Character context around punctuation, with actual and shape-only variants.
 for n in range(1,5):
  l=left[-n:];r=right[:n];fs.extend([f'left{n}='+l.casefold(),f'right{n}='+r.casefold(),f'shapel{n}='+shape(l),f'shaper{n}='+shape(r),f'context{n}='+shape(l)+'|'+mark+'|'+shape(r)])
  fs.extend([f'lsuf{n}='+ln[-n:],f'rpre{n}='+rn[:n]])
 fs+=['lang='+lang]+[lang+'|'+f for f in fs];return sorted({zlib.crc32(f.encode('utf8'))%DIM for f in fs})

def norm(s):return ' '.join(s.casefold().split())

def train(bench,models,out):
 from scipy.sparse import csr_matrix
 from sklearn.linear_model import LogisticRegression
 import sklearn
 sys.path.insert(0,str(bench));from run import read_rows
 test_sents={norm(s) for r in read_rows() for s in r['sentences']}; rows=[];inds=[];ptr=[0];labels=[];stats={}
 for lang in ['de','en']:
  source=models/'intent_data'/f'{lang}.conllu'; docs=[]; doc=[]; n=0;overlap=0
  for part in source.read_text().split('\n\n'):
   if any(l.startswith('# newdoc') for l in part.splitlines()) and doc: docs.append(doc);doc=[]
   texts=[l[len('# text = '):].strip() for l in part.splitlines() if l.startswith('# text = ')]
   if not texts:continue
   text=texts[0]
   if norm(text) in test_sents: overlap+=1; continue
   if text:doc.append(text);n+=1
  if doc:docs.append(doc)
  pos=neg=0
  for doc in docs:
   for i,s in enumerate(doc):
    prev=doc[i-1]+' ' if i else ''; nxt=' '+doc[i+1] if i+1<len(doc) else '';text=prev+s+nxt
    for m in PUNCT.finditer(text):
     # Only candidates within this source sentence. Include terminal positive only when a following sentence exists.
     if not (len(prev)<=m.start()<len(prev)+len(s)):continue
     y=m.end()==len(prev)+len(s)
     if y and not nxt:continue
     if m.end()>len(prev)+len(s):continue
     inds.extend(features(text,m,lang));ptr.append(len(inds));labels.append(int(y));pos+=int(y);neg+=int(not y)
  stats[lang]={'training_sentences':n,'excluded_exact_test_sentence_overlaps':overlap,'docs':len(docs),'positive_candidates':pos,'negative_candidates':neg,'sha256':hashlib.sha256(source.read_bytes()).hexdigest()}
 x=csr_matrix((np.ones(len(inds),np.float32),np.array(inds,np.int32),np.array(ptr,np.int64)),shape=(len(labels),DIM))
 start=time.perf_counter();model=LogisticRegression(C=1.0,solver='liblinear',max_iter=1000,random_state=0).fit(x,np.array(labels)); elapsed=time.perf_counter()-start
 out.mkdir(parents=True,exist_ok=True);weights=np.concatenate([model.coef_[0].astype('<f4'),model.intercept_.astype('<f4')]);weights.tofile(out/'tiny-decision.f32'); (out/'tiny-decision-training.json').write_text(json.dumps({'training':stats,'features':DIM,'solver':'liblinear','C':1.,'sklearn':sklearn.__version__,'train_time_s':elapsed,'threshold':0.5},indent=2)+'\n');print(stats,elapsed)

def evaluate(bench,out):
 sys.path.insert(0,str(bench));from run import read_rows,score
 rows=read_rows();file=out/'tiny-decision.f32'; start=time.perf_counter();model=np.fromfile(file,dtype='<f4'); assert len(model)==DIM+1;load_ms=(time.perf_counter()-start)*1000
 weights=model[:-1];bias=model[-1];name='tiny-decision-ud';times=[]; first=None
 for i in range(3):
  lat=[];v={};start=time.perf_counter()
  for r in rows:
   found=set()
   for m in candidates(r['text']):
    t=time.perf_counter();decision=weights[features(r['text'],m,r['language'])].sum()+bias>0;lat.append((time.perf_counter()-t)*1000)
    if decision:found.add(u16(r['text'][:m.end()]))
   v[r['id'],name]=found
  times.append((time.perf_counter()-start)*1000)
  if first is None:first=v;latency=lat
  else:assert first==v
 groups={'all':rows}
 for lang in ['de','en']:
  groups[lang+'-all']=[r for r in rows if r['language']==lang]
  for group in ['wikipedia','synthetic']:groups[lang+'-'+group]=[r for r in rows if r['language']==lang and r['group']==group]
 groups['de-date']=[r for r in rows if r['language']=='de' and r['category']=='date']
 result={k:{name:score(v,first,name)} for k,v in groups.items()}
 result['runtime']={'engine':name,'load_ms':load_ms,'corpus_ms_runs':times,'corpus_ms_median':statistics.median(times),'latency_unit':'candidate','latency_ms_median':statistics.median(latency),'latency_ms_p95':float(np.percentile(latency,95)),'candidates':sum(len(candidates(r['text'])) for r in rows),'passages':len(rows),'text_chars':sum(len(r['text']) for r in rows),'peak_rss_kib':resource.getrusage(resource.RUSAGE_SELF).ru_maxrss,'model_bytes':file.stat().st_size,'sha256':hashlib.sha256(file.read_bytes()).hexdigest(),'threshold':0.5}
 (out/(name+'-metrics.json')).write_text(json.dumps(result,indent=2)+'\n');(out/(name+'-predictions.json')).write_text(json.dumps([{'id':i,'method':m,'offsets':sorted(o)} for (i,m),o in first.items()],indent=2)+'\n');print(json.dumps(result,indent=2))

if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--bench',type=Path,required=True);p.add_argument('--models',type=Path,required=True);p.add_argument('--out',type=Path,required=True);p.add_argument('--train',action='store_true');a=p.parse_args()
 if a.train:train(a.bench,a.models,a.out)
 else:evaluate(a.bench,a.out)
