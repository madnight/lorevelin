/*
 * Local-only host for Kitten TTS 2 Nano, used in a Web Worker.
 * Original adapter MIT; upstream Kitten SDK Apache-2.0; separate eSpeak GPL module.
 * No repository/CDN/network access at runtime.
 */
import { KittenTTS2Tiny } from './sdk/src/tiny/KittenTTS2Tiny';
import pako from 'pako';

const dir = new URL('./',import.meta.url);
let model: any;
let activeLang: string | null = null;
let useNative=false;
type Assets = Record<string,{path:string,gzip:boolean}>;
let assetsPromise: Promise<Assets> | undefined;
const assets = () => assetsPromise ??= fetch(new URL('asset-index.json',dir)).then(r=>{
  if(!r.ok)throw Error('Missing local Nano assets');return r.json();
});
async function file(key:string): Promise<Uint8Array> {
  const x = (await assets())[key];
  if (!x) throw Error('Nano asset not bundled: '+key);
  const target = new URL(x.path,dir);
  if (!target.href.startsWith(dir.href)) throw Error('Invalid local asset path');
  const r = await fetch(target);
  if (!r.ok) throw Error('Cannot read bundled Nano asset '+key);
  const b = new Uint8Array(await r.arrayBuffer());
  return x.gzip ? pako.ungzip(b) : b;
}
const store = {
  async ensure(files:any[]) {
    const index=await assets();
    for(const f of files)if(!index[f.key])throw Error('Nano asset not bundled: '+f.key);
  },
  bytes:file,
  async text(key:string){return new TextDecoder().decode(await file(key))},
  async filePath(key:string){const x=(await assets())[key];return useNative&&x?.path.endsWith(".onnx")?"nano/"+x.path:undefined},
  async clear(){},
  local(){throw Error('Unexpected non-bundled asset directory')},
  async writeFile(){throw Error('The playback worker does not write files')}
};
const pending=new Map<string,(result:any)=>void>();
export function receiveOrtResponse(message:any){
 const callback=pending.get(message.request);
 if(callback){pending.delete(message.request);callback(message.result);}
}
function rpc(payload:any):Promise<any>{
 const request=crypto.randomUUID?.()||String(Date.now())+Math.random();
 return new Promise((resolve,reject)=>{
  const timer=setTimeout(()=>{pending.delete(request);reject(Error("Native ONNX request timed out"))},180000);
  pending.set(request,(result)=>{clearTimeout(timer);if(result?.error)reject(Error(result.error));else resolve(result);});
  postMessage({kind:"ort-request",request,payload});
 });
}
function base64(data:ArrayBufferView){
 const b=new Uint8Array(data.buffer,data.byteOffset,data.byteLength);
 let binary="";for(let i=0;i<b.length;i+=4096)binary+=String.fromCharCode(...b.subarray(i,i+4096));
 return btoa(binary);
}
class NativeTensor{
 constructor(public type:string,public data:ArrayBufferView,public dims:number[]){}
}
const nativeOrt={
 Tensor:NativeTensor,
 InferenceSession:{
  async create(path:string){
   const {session,outputNames}=await rpc({op:"create",path});
   return {
    outputNames,
    async run(feeds:Record<string,NativeTensor>){
     const tensors:Record<string,any>={};for(const [k,v] of Object.entries(feeds))tensors[k]={type:v.type,dims:v.dims,data:base64(v.data)};
     const {outputs}=await rpc({op:"run",session,feeds:tensors});
     const results:Record<string,any>={};
     try{
      for(const [name,value] of Object.entries(outputs) as [string,any][]){
       const url=new URL("../nano-result/"+encodeURIComponent(value.file),dir);
       const response=await fetch(url);if(!response.ok)throw Error("Native tensor output failed");
       const buffer=await response.arrayBuffer();
       const data=value.type==="float32"?new Float32Array(buffer):value.type==="int64"?new BigInt64Array(buffer):new Int32Array(buffer);
       if(data.length!==value.length)throw Error("Bad native tensor shape");
       results[name]={data};
      }
     } finally{for(const value of Object.values(outputs) as any[])await rpc({op:"drop",file:value.file}).catch(()=>{});}
     return results;
    },
    async release(){await rpc({op:"release",session});}
   };
  }
 }
};
export async function synthNano(text:string, voiceId:string, native=false){
  const [language,voice] = voiceId.slice(5).split(':');
  if(!language || !voice)throw Error('Invalid Nano voice');
  if(language!=='en')await import('./espeak-runtime.mjs');
  if(!model || activeLang!==language || useNative!==native){
    if(model)await model.dispose();
    model = null; activeLang=null;useNative=native;
    let ort:any=nativeOrt;
    if(!useNative){
      ort=await import('./ort/ort.wasm.min.mjs');
      ort.env.wasm.numThreads=1;ort.env.wasm.proxy=false;
      ort.env.wasm.wasmPaths={mjs:new URL('ort/ort-wasm-simd-threaded.mjs',dir).href,wasm:new URL('ort/ort-wasm-simd-threaded.wasm',dir).href};
    }
    model=await KittenTTS2Tiny.create({model:'kitten-tts-2-nano',weights:'int4',languages:[language],ortNumThreads:1,platform:{ort,store}});
    activeLang=language;
  }
  const parts:Float32Array[]=[];
  let samples=0;
  // Kitten streams chunks for long input. A Lorevelin segment is intentionally
  // bounded to at most 50 words; return it to the player immediately once ready.
  for await(const part of model.generateStreaming(text,{voice,language})){
    if(part.samples.length){parts.push(part.samples);samples+=part.samples.length;}
  }
  if(!samples)throw Error('Nano returned empty audio');
  const gap = Math.floor(model.sampleRate*.15);
  const pcm = new Float32Array(samples+gap*Math.max(0,parts.length-1));
  let offset=0;
  for(const p of parts){pcm.set(p,offset);offset+=p.length+gap}
  return {pcm,sampleRate:model.sampleRate};
}
