export function segmentText(text){
 const result=[];
 const split=typeof Intl.Segmenter==='function'?new Intl.Segmenter('en',{granularity:'sentence'}):null;
 for(const p of text.replace(/\r/g,'').split(/\n+/).map(s=>s.trim()).filter(Boolean)){
  const sentences=split?[...split.segment(p)].map(s=>s.segment):p.split(/(?<=[.!?])\s+/);
  let paragraph=true;
  for(const sentence of sentences){
   // A conservative word cap avoids very long synthesis requests.
   const parts=sentence.trim().match(/\S+(?:\s+\S+){0,49}/g)||[];
   for(const part of parts){result.push({text:part,paragraph});paragraph=false;}
  }
 }
 return result;
}
export function lengths(segments){
 let total=0;const offsets=[0];for(const s of segments){total+=Math.max(1,s.text.length);offsets.push(total)}return {offsets,total};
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
