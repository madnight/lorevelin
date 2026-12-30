import test from 'node:test';
import assert from 'node:assert/strict';
import {pcm16Chunks} from '../assets/audio-export.mjs';

test('PCM16 little endian conversion clips floats and sanitizes non-finite values',()=>{
 const data=Float32Array.from([-2,-1,-.5,0,.5,1,2,NaN,Infinity,-Infinity]);
 const decoded=Buffer.concat([...pcm16Chunks(data)].map(x=>Buffer.from(x,'base64')));
 const samples=Array.from({length:10},(_,i)=>decoded.readInt16LE(i*2));
 assert.deepEqual(samples,[-32768,-32768,-16384,0,16384,32767,32767,0,0,0]);
});
test('PCM transfer remains bounded to 128 KiB per native call',()=>{
 const chunks=[...pcm16Chunks(new Float32Array(65536*2+9))].map(x=>Buffer.from(x,'base64'));
 assert.deepEqual(chunks.map(x=>x.length),[128*1024,128*1024,18]);
});
