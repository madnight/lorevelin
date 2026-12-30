import {loadParadee} from './mesmer-heart-v3/paradee.mjs';
let engine,nano;
let chain=Promise.resolve();
self.onmessage=({data})=>{
 if(data.kind==='ort-response'){nano?.receiveOrtResponse(data);return}
 chain=chain.then(async()=>{
  try{
   const voice=data.voice||'mesmer';
   if(voice.startsWith('nano:')){
    nano??=await import('./nano/nano-runtime.mjs');
    const {pcm,sampleRate}=await nano.synthNano(data.text,voice,!!data.nativeOrt);
    postMessage({id:data.id,index:data.index,pcm,sampleRate},[pcm.buffer]);
   }else{
    engine??=await loadParadee({model:'v3'});
    const pcm=await engine.synth(data.text);
    postMessage({id:data.id,index:data.index,pcm,sampleRate:engine.sampleRate},[pcm.buffer]);
   }
  }catch(error){engine=undefined;postMessage({id:data.id,index:data.index,error:String(error.message||error)});}
 });
};
