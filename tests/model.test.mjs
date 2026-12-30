import { test } from 'node:test';
import assert from 'node:assert/strict';
import {segmentText, lengths, progress, seekTo} from '../assets/model.mjs';

test('segmentation preserves sentence order and paragraph boundaries', () => {
  assert.deepEqual(segmentText('Hello there. A second sentence.\n\nAnother paragraph.'), [
    {text:'Hello there.',paragraph:true},
    {text:'A second sentence.',paragraph:false},
    {text:'Another paragraph.',paragraph:true}
  ]);
});
test('only nonempty text is segmented', () => assert.deepEqual(segmentText('  \r\n\n  '), []));
test('long sentences are split into at most fifty words without loss', () => {
  const text = Array.from({length:121},(_,i)=>'word'+i).join(' ');
  const segments = segmentText(text);
  assert.equal(segments.map(s=>s.text).join(' '),text);
  assert.deepEqual(segments.map(s=>s.text.split(' ').length),[50,50,21]);
});
const segments = [{text:'1234'},{text:'123456'}];
test('offset calculations and weighted progress', () => {
  assert.deepEqual(lengths(segments),{offsets:[0,4,10],total:10});
  assert.equal(progress({index:1,fraction:0.5},segments),0.7);
});
test('complete and empty cases', () => {
  assert.equal(progress({complete:true},segments),1);
  assert.equal(progress({},[]),0);
  assert.deepEqual(seekTo([],0.5),{index:0,fraction:0});
});
test('out-of-range progress is clamped', () => {
  assert.equal(progress({index:0,fraction:-1},segments),0);
  assert.equal(progress({index:99,fraction:1},segments),1);
  assert.equal(progress({index:1,fraction:99},segments),1);
});
test('seek and progress roundtrip across every percent', () => {
  for(let i=0;i<100;i++){
    const expected=i/100;
    const pos=seekTo(segments,expected);
    assert.ok(Math.abs(progress(pos,segments)-expected)<1e-8,JSON.stringify(pos));
  }
  assert.equal(seekTo(segments,0.4).index,1);
  assert.equal(seekTo(segments,-0.5).index,0);
  assert.equal(seekTo(segments,1.5).index,1);
});
test('ebook-sized input remains bounded and preserves sequential text segments', () => {
  const text='Hallo, dies ist ein Beispielsatz eines langen Buches. '.repeat(35000);
  const chunks=segmentText(text,'de');
  assert.equal(chunks.length,35000);
  assert.ok(chunks.every(s=>s.text.length<=500));
  assert.equal(seekTo(chunks,0.99).index,34650);
});
test('unbroken text does not create an oversized synthesis job', () => {
  const text='ü'.repeat(2100)+'𐍈'.repeat(800);
  const chunks=segmentText(text);
  assert.ok(chunks.every(s=>s.text.length<=500));
  assert.equal(chunks.map(s=>s.text).join(''),text);
});

test('listening time estimates count words with distinct German and English rates', async () => {
  const {estimateListeningSeconds} = await import('../assets/model.mjs');
  assert.equal(estimateListeningSeconds('Hello '.repeat(150), 'en-US'), 60);
  assert.equal(estimateListeningSeconds('Grüße '.repeat(135), 'de-DE'), 60);
  assert.equal(estimateListeningSeconds("English-speaking people don’t count punctuation!", 'en'), 2);
  assert.equal(estimateListeningSeconds('…!?', 'de'), 0);
  assert.equal(estimateListeningSeconds('Wort '.repeat(135 * 65), 'de'), 3900);
});
test('listening clock formats seconds and hours without wrapping', async () => {
  const {formatListeningTime} = await import('../assets/model.mjs');
  assert.equal(formatListeningTime(0), '0:00');
  assert.equal(formatListeningTime(215), '3:35');
  assert.equal(formatListeningTime(3901), '1:05:01');
});
