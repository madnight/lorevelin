// MIT application code. Names correspond to Kitten TTS 2 Nano model config.
export const LANGUAGES={en:'English',de:'German',es:'Spanish',it:'Italian',pt:'Portuguese (Brazil)',ru:'Russian',hi:'Hindi',fr:'French'};
export const NANO_VOICES={
 en:['Eleanor','Martha','Serena','Iris','Grace','Edith','Otis','Vincent','Max','Danny'],
 de:['Anna','Mia','Lukas','Paul'],es:['Sofia','Elena','Pablo','Mateo'],
 it:['Francesca','Alessandro','Giorgio','Davide'],pt:['Juliana','Larissa','Gustavo','Caio'],
 ru:['Olga','Tatiana','Sergei','Alexei'],hi:['Priya','Ananya','Arjun','Vikram'],fr:['Juliette','Gabriel','Nicolas']
};
export const VOICES=['auto','mesmer',...Object.entries(NANO_VOICES).flatMap(([lang,names])=>names.map(name=>'nano:'+lang+':'+name.toLowerCase()))];
export function voiceLang(id){return id?.startsWith('nano:')?id.split(':')[1]:id==='mesmer'?'en':null;}
export function normalizeLang(lang){return String(lang||'').toLowerCase().split(/[-_]/)[0];}
// Local best-effort heuristic for pasted text without an HTML language tag.
// Avoid silently claiming reliable language identification; the picker always overrides it.
const SIGNALS={
 en:'the and is are of to that with this from were for not have will by as in'.split(' '),
 de:'der die das den dem des ein eine einer und ist sind nicht mit für auf von im zu auch sich werden dass'.split(' '),
 es:'el la los las un una y de del es son que con para por en como no se'.split(' '),
 it:'il lo gli le un una e di del della sono che con per nel come non si'.split(' '),
 pt:'o a os as um uma e do da dos das são que com para por em não se'.split(' '),
 fr:'le la les un une et de du des est sont que avec pour dans pas sur ce'.split(' ')
};
export function detectLanguage(text){
 const s=String(text||'').slice(0,8000).toLowerCase();
 if((s.match(/\p{Script=Cyrillic}/gu)||[]).length>4)return 'ru';
 if((s.match(/\p{Script=Devanagari}/gu)||[]).length>4)return 'hi';
 const words=s.match(/\p{L}+/gu)||[];
 const set=Object.entries(SIGNALS).map(([lang,signals])=>[lang,words.reduce((n,w)=>n+(signals.includes(w)?1:0),0)]);
 set.sort((a,b)=>b[1]-a[1]);
 return set[0][1]>=2&&set[0][1]>set[1][1]?set[0][0]:'en';
}
export function documentLang(doc){return normalizeLang(doc?.lang)||detectLanguage(doc?.text);}
export function resolvedVoice(doc){
 const voice=doc?.voice||'auto';
 if(voice!=='auto'&&VOICES.includes(voice))return voice;
 const lang=documentLang(doc);
 if(lang==='en'||!NANO_VOICES[lang])return 'mesmer'; // keep tiny, fast original English voice as default
 return 'nano:'+lang+':'+NANO_VOICES[lang][0].toLowerCase();
}
export function voiceLabel(id){
 if(id==='mesmer')return 'Mesmer Heart v3 (English)';
 if(id==='auto')return 'Automatic (article language)';
 const [,lang,voice]=String(id).split(':');
 const name=NANO_VOICES[lang]?.find(n=>n.toLowerCase()===voice);
 return name?`${name} (Nano · ${LANGUAGES[lang]})`:'Unknown voice';
}
