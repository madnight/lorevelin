import {loadParadee} from './mesmer-heart-v3/paradee.mjs';
let engine;
let chain=Promise.resolve();
self.onmessage=({data})=>{
 chain=chain.then(async()=>{
  try{
   engine??=await loadParadee({model:'v3'});
   const pcm=await engine.synth(data.text);
   postMessage({id:data.id,index:data.index,pcm,sampleRate:engine.sampleRate},[pcm.buffer]);
  }catch(error){engine=undefined;postMessage({id:data.id,index:data.index,error:String(error.message||error)});}
 });
};
