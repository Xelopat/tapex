import test from 'node:test'
import assert from 'node:assert/strict'
import {linkReadingContent,readingBackupRevision} from '../../app/src/main/assets/reading-backup.js'
import {sync,firstOpen,saveNoteRemoval} from '../../app/src/main/assets/cloud-sync.js'

class Storage extends Map {
    get length(){return this.size}
    key(i){return [...this.keys()][i]}
    getItem(k){return this.get(k)??null}
    setItem(k,v){this.set(k,String(v))}
    removeItem(k){this.delete(k)}
}
const digest='a'.repeat(64), a='1'.repeat(32),b='2'.repeat(32),c='3'.repeat(32)
const path='position:12345678-1234-1234-1234-123456789012'
const other=path.replace('12345678-','12345679-')
const place=n=>({index:n,offset:.12,progress:n,bookTitle:'Demo'})
const note=n=>({noteId:String(n),position:place(n),quote:'test',tags:['blue']})
const store=(key=path)=>{
    const s=new Storage()
    linkReadingContent(s,key,digest)
    return s
}
const read=(s,k=path)=>JSON.parse(s.getItem(k))
const write=(s,v,k=path)=>s.setItem(k,JSON.stringify(v))
const marks='bookmarks:'+path

test('same bytes across paths, no local identifiers, no repeated upload or reload',()=>{
    const s=store(),t=store(other)
    write(s,place(25));write(s,[note(1)],marks)
    s.setItem('settings','private')
    const A=sync(s,a,[],'1').upload
    assert.ok(!JSON.stringify(A).includes('12345678'))
    assert.ok(!JSON.stringify(A).includes('private'))
    const result=sync(t,b,[A],'2')
    assert.deepEqual(read(t,other),place(25))
    assert.deepEqual(read(t,'bookmarks:'+other),[note(1)])
    assert.equal(result.progress[other.slice(9)],25)
    assert.equal(sync(t,b,[A,result.upload],'3').upload,null)
    assert.equal(t.getItem(readingBackupRevision),'2')
    assert.equal(sync(s,a,[A,result.upload],'4').changed,false)
})
test('concurrent notes and a backwards position survive, tombstones do not resurrect',()=>{
    const s=store(),t=store()
    write(s,place(70));write(s,[note(1)],marks)
    const A=sync(s,a,[],'1').upload,B=sync(t,b,[A],'2').upload
    write(s,place(10));write(t,[note(2),note(1)],marks)
    const A2=sync(s,a,[A,B],'3').upload,B2=sync(t,b,[A,B],'4').upload
    const both=sync(s,a,[A2,B2],'5').upload
    assert.equal(read(s,marks).length,2)
    assert.equal(read(s).index,10)
    saveNoteRemoval(s,marks,[note(2)],note(1))
    const A3=sync(s,a,[both,B2],'6').upload
    const B3=sync(t,b,[A3,B2],'7').upload
    assert.deepEqual(read(t,marks),[note(2)])
    assert.equal(read(t).index,10)
    assert.equal(sync(t,b,[B3,A3,A],'8').changed,false)
})
test('edit against deletion and simultaneous progress remain untouched until individually decided',()=>{
    const s=store(),t=store()
    write(s,place(10));write(s,[note(1)],marks)
    const A=sync(s,a,[],'1').upload,B=sync(t,b,[A],'2').upload
    write(s,place(22));saveNoteRemoval(s,marks,[],note(1))
    write(t,place(33));write(t,[{...note(1),tags:['new']}],marks)
    const A2=sync(s,a,[A,B],'3').upload
    const saved=[...t]
    const {conflicts}=sync(t,b,[A2,B],'4')
    assert.equal(conflicts.length,2)
    assert.deepEqual([...t],saved)
    const choices=Object.fromEntries(conflicts.map(x=>[x.token,x.position?1:x.local]))
    const B2=sync(t,b,[A2,B],'5',JSON.stringify(choices)).upload
    assert.equal(read(t).index,22)
    sync(s,a,[A2,B2],'6')
    assert.deepEqual(read(s,marks)[0].tags,['new'])
})
test('book not opened yet only attaches on exact hash, disconnect keeps materialized notes',()=>{
    const s=store(),t=new Storage()
    write(s,place(21));write(s,[note(5)],marks)
    const doc=sync(s,a,[],'1').upload
    sync(t,b,[doc],'2')
    firstOpen(t,path,'b'.repeat(64))
    assert.equal(read(t),null)
    linkReadingContent(t,path,digest)
    firstOpen(t,path,digest)
    assert.equal(read(t).index,21)
    sync(t,'',[],'3')
    assert.equal(t.getItem('tapex-cloud-v1'),null)
    assert.equal(read(t,marks).length,1)
})
test('invalid input and local quota failure do not partially import',()=>{
    const s=store(),t=store()
    write(s,place(25));write(s,[note(2)],marks)
    const A=sync(s,a,[],'1').upload
    const invalid=structuredClone(A)
    invalid.books[digest].pos.value.index=-1
    const snapshot=[...t]
    assert.throws(()=>sync(t,c,[invalid],'2'))
    assert.deepEqual([...t],snapshot)
    t.setItem=(k,v)=>{if(k==='tapex-cloud-v1')throw Error('quota');t.set(k,v)}
    assert.throws(()=>sync(t,b,[A],'3'))
    assert.deepEqual([...t],snapshot)
})
test('reopening at the same text on a different screen does not rewind the cloud',()=>{
    const s=store(),t=store()
    write(s,{...place(24),cfi:'anchor',scrollHeight:4096})
    const A=sync(s,a,[],'1').upload,B=sync(t,b,[A],'2').upload
    write(s,place(31))
    write(t,{...place(24),cfi:'anchor',scrollHeight:5000,layout:'pages',progress:22})
    const next=sync(s,a,[A,B],'3').upload
    assert.ok(!sync(t,b,[next,B],'4').conflicts)
    assert.equal(read(t).index,31)
})
test('failed upload retries unchanged data even with an empty server',()=>{
    const s=store()
    write(s,place(11))
    const A=sync(s,a,[],'1').upload
    assert.deepEqual(sync(s,a,[],'2').upload,A)
})

const optional=(s,id,kind,local,docs=[],base=null,linked={},answers='')=>
    sync(s,id,[],'optional',answers,{[kind]:{local,docs,base,linked}})

test('daily and per-book counters survive two devices, a retry and days of offline reading',()=>{
    const s=store(),t=store(other), day='reading-day:2026-12-01'
    const x='a'.repeat(24),y='b'.repeat(24)
    write(s,{[x]:[200,130,1]},day); write(t,{[y]:[300,170,1]},day)
    write(s,200,'elapsed:'+path);write(t,300,'elapsed:'+other)
    const A=optional(s,a,'stats',{[digest]:'2026-12-01/'}).sections.stats.doc
    const B=optional(t,b,'stats',{[digest]:'?/2026-12-02'},[A]).sections.stats.doc
    assert.deepEqual(read(t,day),{[x]:[200,130,1],[y]:[300,170,1]})
    assert.equal(B.dates[digest],'2026-12-01/2026-12-02')
    assert.equal(read(t,'elapsed:'+other),500)
    write(s,301,'elapsed:'+path)
    const A2=optional(s,a,'stats',{},[A,B],A).sections.stats.doc
    assert.equal(read(s,'elapsed:'+path),601)
    assert.equal(optional(s,a,'stats',{},[A2,B],A2).sections.stats.upload,false)
    const B2=optional(t,b,'stats',{},[B,A2],B).sections.stats.doc
    assert.equal(read(t,'elapsed:'+other),601)
    assert.equal(optional(t,b,'stats',{},[B2,A2],B2).sections.stats.upload,false)
    assert.deepEqual(sync(t,b,[],'3').sections,{})
    const bad=structuredClone(A)
    bad.days[day][x][0]=-42
    assert.throws(()=>optional(t,b,'stats',{},[bad]))
    assert.equal(read(t,'elapsed:'+other),601)
})

test('synced history waits for the first local open',()=>{
    const s=store(),t=new Storage()
    write(s,place(25))
    write(s,500,'elapsed:'+path)
    const result=optional(s,a,'stats',{})
    sync(t,b,[result.upload],'x','',{stats:{docs:[result.sections.stats.doc],local:{}}})
    linkReadingContent(t,other,digest)
    firstOpen(t,other,digest)
    assert.equal(read(t,'elapsed:'+other),500)
    assert.equal(read(t,other).progress,25)
})

test('a remote-only book is not a shelf removal, intentionally removing a downloaded member propagates',()=>{
    const s=store(),t=store(other),key=digest+':group:Мои книги'
    const local={[key]:{rank:3},[digest+':favorites']:{rank:1}}
    const A=optional(s,a,'shelves',local).sections.shelves.doc
    const B=optional(t,b,'shelves',{},[A]).sections.shelves.doc
    assert.deepEqual(B.items[key].value,{rank:3})
    assert.equal(optional(t,b,'shelves',{},[A,B],B).sections.shelves.upload,false)
    const B2=optional(t,b,'shelves',{[digest+':favorites']:{rank:1}},[A,B],B,{[digest]:true}).sections.shelves.doc
    const A2=optional(s,a,'shelves',local,[B2],A,{[digest]:true}).sections.shelves.doc
    assert.equal(A2.items[key].value,null)
    assert.equal(A2.items[digest+':favorites'].value.rank,1)
})

test('independent dictionary cards merge, conflicts require a choice and removal survives stale devices',()=>{
    const s=store(),t=store(other),key='ru|еж'
    const local={[key]:{word:'Еж',meaning:'A'}}
    const A=optional(s,a,'words',local).sections.words.doc
    const B=optional(t,b,'words',{'en|fox':{word:'fox'}},[A]).sections.words.doc
    assert.equal(Object.keys(B.items).length,2)
    const edit={[key]:{word:'Еж',meaning:'B'}}
    const A2=optional(s,a,'words',edit,[A,B],A).sections.words.doc
    const result=optional(t,b,'words',{'en|fox':{word:'fox'}},[A2,B],B)
    const conflict=result.conflicts[0]
    assert.equal(conflict.kind,'words')
    const accepted=JSON.stringify({[conflict.token]:conflict.local})
    const B2=optional(t,b,'words',{'en|fox':{word:'fox'}},[A2,B],B,{},accepted).sections.words.doc
    assert.equal(B2.items[key].value,null)
    assert.equal(optional(s,a,'words',edit,[A,B2],A2).sections.words.doc.items[key].value,null)
})

test('reconnecting the same journal does not count the cached book time twice',()=>{
    const s=store(),source='3'.repeat(24)
    s.setItem('reading-journal-source',source)
    write(s,{[source]:[9000,0,0]},'reading-day:2026-12-01')
    write(s,9000,'elapsed:'+path)
    const A=optional(s,a,'stats',{}).sections.stats.doc
    sync(s,'',[],'off')
    write(s,12000,'elapsed:'+path)
    const C=optional(s,c,'stats',{},[A]).sections.stats.doc
    assert.deepEqual(C.elapsed[digest],{[a]:9000,[c]:3000})
    assert.equal(read(s,'elapsed:'+path),12000)
})
