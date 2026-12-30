const MAX_SEGMENT_WORDS=50, MAX_SEGMENT_CHARS=500;
export function segmentText(text,lang='en'){
 const result=[];
 let split=null;try{if(typeof Intl.Segmenter==='function')split=new Intl.Segmenter(lang,{granularity:'sentence'});}catch{}
 for(const p of text.replace(/\r/g,'').split(/\n+/).map(s=>s.trim()).filter(Boolean)){
  const sentences=split?split.segment(p):p.split(/(?<=[.!?])\s+/);
  let paragraph=true;
  const emit=part=>{if(part){result.push({text:part,paragraph});paragraph=false;}};
  for(const entry of sentences){
   const sentence=typeof entry==='string'?entry:entry.segment;
   // Bound the text passed to either inference engine and handle a pathological
   // unbroken word without allocating a proportional PCM buffer.
   let chunk='',count=0;
   for(const word of sentence.trim().match(/\S+/gu)||[]){
    if(word.length>MAX_SEGMENT_CHARS){
     emit(chunk);chunk='';count=0;
     let part='';
     for(const c of word){if(part.length+c.length>MAX_SEGMENT_CHARS){emit(part);part='';}part+=c}
     chunk=part;count=part?1:0;continue;
    }
    if(count>=MAX_SEGMENT_WORDS||chunk.length+(chunk?1:0)+word.length>MAX_SEGMENT_CHARS){emit(chunk);chunk='';count=0}
    chunk+=(chunk?' ':'')+word;count++;
   }
   emit(chunk);
  }
 }
 return result;
}
const offsetCache=new WeakMap();
export function lengths(segments){
 let cached=offsetCache.get(segments);if(cached)return cached;
 let total=0;const offsets=[0];for(const s of segments){total+=Math.max(1,s.text.length);offsets.push(total)}cached={offsets,total};offsetCache.set(segments,cached);return cached;
}
export function progress(doc,segments){
 if(doc.complete)return 1;
 const {offsets,total}=lengths(segments);
 if(!total)return 0;
 const index=Math.max(0,Math.min(segments.length,doc.index||0));
 return Math.min(1,(offsets[index]+(index<segments.length?segments[index].text.length*Math.max(0,Math.min(1,doc.fraction||0)):0))/total);
}
export function seekTo(segments,percent){
 const {offsets,total}=lengths(segments);if(!total)return {index:0,fraction:0};
 const position=Math.max(0,Math.min(total-0.01,total*percent));
 let lo=0,hi=segments.length;while(lo+1<hi){const mid=(lo+hi)>>1;if(offsets[mid]<=position)lo=mid;else hi=mid}
 return {index:lo,fraction:(position-offsets[lo])/(offsets[lo+1]-offsets[lo])};
}

// Compatibility with pre-0.0.2 saved segment indexes. Convert old positions to
// a text-weighted fraction before switching to the new bounded segmentation.
export function legacySegmentText(text){
 const result=[],split=typeof Intl.Segmenter==='function'?new Intl.Segmenter('en',{granularity:'sentence'}):null;
 for(const p of text.replace(/\r/g,'').split(/\n+/).map(s=>s.trim()).filter(Boolean)){
  const sentences=split?split.segment(p):p.split(/(?<=[.!?])\s+/);
  let paragraph=true;
  for(const entry of sentences){
   const sentence=typeof entry==='string'?entry:entry.segment;
   for(const part of sentence.trim().match(/\S+(?:\s+\S+){0,49}/g)||[]){result.push({text:part,paragraph});paragraph=false;}
  }
 }
 return result;
}

// Rough defaults for narration, not measured durations or silent reading rates.
const WORDS_PER_MINUTE={en:150,de:135};
export function estimateListeningSeconds(text,lang='en'){
 const words=/[\p{L}\p{N}][\p{L}\p{M}\p{N}]*(?:[’'\u2010-\u2011-][\p{L}\p{N}][\p{L}\p{M}\p{N}]*)*/gu;
 let count=0;while(words.exec(text)!==null)count++;
 const rate=WORDS_PER_MINUTE[String(lang).toLowerCase().split(/[-_]/)[0]]||WORDS_PER_MINUTE.en;
 return count?Math.max(1,Math.round(count*60/rate)):0;
}
export function formatListeningTime(seconds){
 const t=Math.max(0,Math.round(seconds)),hours=Math.floor(t/3600),minutes=Math.floor(t/60)%60;
 const pad=n=>String(n).padStart(2,'0');
 return (hours?hours+':'+pad(minutes):minutes)+':'+pad(t%60);
}
