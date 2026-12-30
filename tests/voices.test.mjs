import {test} from 'node:test';
import assert from 'node:assert/strict';
import {VOICES,NANO_VOICES,resolvedVoice,detectLanguage,voiceLang,voiceLabel} from '../assets/voices.mjs';
test('all 37 Nano voices have unique IDs and matching language',()=>{
 assert.equal(Object.values(NANO_VOICES).flat().length,37);
 assert.equal(VOICES.length,39);
 assert.equal(new Set(VOICES).size,39);
 assert.equal(voiceLang('nano:de:paul'),'de');
 assert.match(voiceLabel('nano:de:paul'),/Paul.*German/);
});
test('automatic voice routes tagged article language; original English retained',()=>{
 assert.equal(resolvedVoice({lang:'de-DE'}),'nano:de:anna');
 assert.equal(resolvedVoice({lang:'en-US'}),'mesmer');
 assert.equal(resolvedVoice({lang:'fr'}),'nano:fr:juliette');
});
test('explicit picker overrides automatic detection',()=>{
 assert.equal(resolvedVoice({lang:'de',voice:'nano:de:paul'}),'nano:de:paul');
 assert.equal(resolvedVoice({lang:'en',voice:'nano:en:eleanor'}),'nano:en:eleanor');
});
test('local best-effort language heuristics for pasted text',()=>{
 assert.equal(detectLanguage('Das ist ein Test und ich lese den ganzen Text.'),'de');
 assert.equal(detectLanguage('Это проверка русского языка.'),'ru');
 assert.equal(detectLanguage('नमस्ते यह हिंदी आवाज है।'),'hi');
 assert.equal(detectLanguage('This is the original article and it is in English.'),'en');
});
