import test from 'node:test'
import assert from 'node:assert/strict'
import {linkReadingContent,readingBackupRevision} from '../../app/src/main/assets/reading-backup.js'
import {sync,firstOpen,saveNoteRemoval,removeLibraryNotes} from '../../app/src/main/assets/cloud-sync.js'
import {ReadingJournal,privateSource} from '../../app/src/main/assets/reading-journal.js'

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

const optional=(s,id,kind,local,docs=[],base=null,linked={},answers='')=>
    sync(s,id,[],'optional',answers,{[kind]:{local,docs,base,linked}})

import {exportReadingBackup,importReadingBackup} from '../../app/src/main/assets/reading-backup.js'
const time='elapsed:'+path, d0='reading-day:2026-12-01', src='a'.repeat(24)
const stats=(s,id,docs=[],base=null,dates={})=>optional(s,id,'stats',dates,docs,base).sections.stats
const shelf=(s,id,local,docs=[],base=null)=>optional(s,id,'shelves',local,docs,base).sections.shelves.doc
const exchange=(s,id,docs)=>sync(s,id,structuredClone(docs),'r')
const minute=60000
function setup(){
 const s=store(),t=store()
 write(s,place(10))
 const A=exchange(s,a,[]).upload, B=exchange(t,b,[A]).upload
 return {s,t,A,B}
}

test('batch deletion survives an offline third copy with a different filename',()=>{
 const first=store(), second=store(), third=store(other)
 const thirdMarks='bookmarks:'+other
 const docs=new Map()
 function round(s,id){
  const result=exchange(s,id,[...docs.values()])
  assert.deepEqual(result.conflicts??[],[])
  if(result.upload)docs.set(id,result.upload)
  return result.upload
 }
 write(first,place(37))
 write(first,[note(1),note(2),note(3)],marks)
 round(first,a)
 round(second,b)
 round(third,c)
 assert.equal(read(third,thirdMarks).length,3)
 assert.equal(removeLibraryNotes(second,[[marks,note(1)],[marks,note(2)]]),true)
 round(second,b)
 round(first,a)
 // The third copy still has the old list and creates a fourth note offline.
 write(third,[...read(third,thirdMarks),note(4)],thirdMarks)
 round(third,c)
 const copies=[[first,a,marks],[second,b,marks],[third,c,thirdMarks]]
 for(const [s,id] of copies)round(s,id)
 for(const [s,id,key] of copies){
  assert.equal(round(s,id),null)
  assert.deepEqual(read(s,key).map(n=>n.noteId).sort(),['3','4'])
  assert.equal(read(s,key.slice('bookmarks:'.length)).progress,37)
 }
})

test('01 | A→B→A position + note, repeated 20 times without edits',()=>{
 const {s,t,A,B}=setup()
 write(t,place(50));write(s,[note(2)],marks)
 const B2=exchange(t,b,[A,B]).upload, A2=exchange(s,a,[A,B2]).upload
 const B3=exchange(t,b,[A2,B2]).upload
 for(let i=0;i<20;i++)for(const [st,id] of [[s,a],[t,b]]){
  const res=exchange(st,id,i%2?[A2,B3]:[B3,A2])
  assert.equal(res.upload,null);assert.equal(res.changed,false);assert.equal(read(st).progress,50)
  assert.equal(read(st,marks).length,1)
 }
})
test('02 | A→B→A with two copies of the same book, merely opening an old path must not rewind B',()=>{
 const {s,t,A,B}=setup()
 linkReadingContent(s,other,digest)
 write(t,place(70))
 const B2=exchange(t,b,[A,B]).upload, A2=exchange(s,a,[A,B2]).upload
 assert.equal(read(s,other).progress,70)
 linkReadingContent(s,path,digest)
 const again=exchange(s,a,[A2,B2])
 assert.ok(!again.conflicts)
 exchange(t,b,[again.upload||A2,B2])
 assert.equal(read(t).progress,70)
})
test('03 | position must not overwrite the other device’s local page/scroll mode',()=>{
 const {s,t,A,B}=setup()
 write(s,{...place(25),layout:'pages'})
 const next=exchange(s,a,[A,B]).upload
 exchange(t,b,[next,B])
 assert.equal(read(t).progress,25);assert.equal(read(t).layout,undefined)
})
test('04 | same comic page, first half → second half',()=>{
 const s=store(),t=store()
 write(s,{...place(22),offset:0,part:0})
 const A=exchange(s,a,[]).upload,B=exchange(t,b,[A]).upload
 write(s,{...place(22),offset:0,part:1})
 const next=exchange(s,a,[A,B]).upload
 exchange(t,b,[next||A,B])
 assert.equal(read(t).part,1)
})
test('05 | one position conflict should not stop an unrelated new book',()=>{
 const {s,t,A,B}=setup()
 write(s,place(20));write(t,place(30))
 const A2=exchange(s,a,[A,B]).upload
 const second='b'.repeat(64)
 linkReadingContent(t,other,second);write(t,place(80),other)
 const result=exchange(t,b,[A2,B])
 assert.equal(result.conflicts.length,1)
 assert.equal(result.upload?.books[second]?.pos.value.progress,80)
})
test('06 | A and B independently add different books to the reading queue',()=>{
 const one=digest+':queue', two='b'.repeat(64)+':queue'
 const s=store(),t=store(),x={[one]:{rank:0}},y={[two]:{rank:0}}
 const A=shelf(s,a,x),B=shelf(t,b,y)
 const A2=shelf(s,a,x,[B,A],A)
 assert.deepEqual(Object.values(A2.items).map(r=>r.value.rank).sort(),[0,1])
})
test('07 | two replicas read peer-first snapshots concurrently, unchanged counters must stay quiet',()=>{
 const s=store(),t=store()
 write(s,10*minute,time);write(t,5*minute,time)
 const A=stats(s,a).doc,B=stats(t,b).doc
 let aa=stats(s,a,[A,B],A).doc,bb=stats(t,b,[B,A],B).doc
 let uploads=0
 for(let i=0;i<20;i++){
  const r=stats(s,a,[bb,aa],aa),q=stats(t,b,[aa,bb],bb)
  if(r.upload)uploads++
  if(q.upload)uploads++
  aa=r.doc;bb=q.doc
  assert.equal(read(s,time)/minute,15);assert.equal(read(t,time)/minute,15)
 }
 assert.equal(uploads,0)
})
test('08 | on network failure after saving the merged stats baseline, no extra minutes are counted',()=>{
 const s=store(),t=store()
 write(s,10*minute,time);const A=stats(s,a).doc
 write(t,5*minute,time);const B=stats(t,b,[A]).doc
 assert.equal(read(t,time)/minute,15)
 stats(t,b,[A],B)
 assert.equal(read(t,time)/minute,15)
})
test('09 | crash between WebView commit and Android base-stats commit, then retry',()=>{
 const s=store(),t=store()
 write(s,10*minute,time);const A=stats(s,a).doc
 write(t,5*minute,time);const B=stats(t,b,[A]).doc
 assert.equal(read(t,time)/minute,15)
 write(s,14*minute,time);const A2=stats(s,a,[A,B],A).doc
 stats(t,b,[A2,B],B)
 assert.equal(read(t,time)/minute,19)
 stats(t,b,[A2,B],B)
 assert.equal(read(t,time)/minute,19)
})
test('10 | ZIP import on a clean phone before pairing with the same cloud',()=>{
 const s=store(),t=store()
 s.setItem('reading-journal-source',src)
 write(s,10*minute,time);write(s,{[src]:[10*minute,0,0]},d0)
 const A=stats(s,a).doc
 const records=exportReadingBackup(s)
 importReadingBackup(t,{[time]:records[time],[path]:place(10)},'zip')
 const B=stats(t,b,[A]).doc
 assert.equal(B.days[d0][src][0]/minute,10)
 assert.equal(read(t,time)/minute,10)
})
test('11 | disconnect → both read offline → reconnect while peer added more time',()=>{
 const s=store(),t=store()
 s.setItem('reading-journal-source',src)
 write(s,10*minute,time);write(s,{[src]:[10*minute,0,0]},d0)
 const A=stats(s,a).doc,B=stats(t,b,[A]).doc
 sync(s,'',[],'off')
 write(s,13*minute,time);write(s,{[src]:[13*minute,0,0]},d0)
 write(t,17*minute,time);write(t,{['b'.repeat(24)]:[7*minute,0,0],[src]:[10*minute,0,0]},d0)
 const B2=stats(t,b,[A,B],B).doc
 stats(s,c,[A,B2])
 assert.equal(read(s,time)/minute,20)
})

test('12 | B independently saved the very same point, A goes forward, no need to ask A again',()=>{
 const s=store(),t=store()
 write(s,place(10));write(t,place(10))
 const A=exchange(s,a,[]).upload, B=exchange(t,b,[A]).upload
 write(s,place(70))
 const res=exchange(s,a,[A,B])
 assert.equal(res.conflicts?.length??0,0)
})
test('13 | A deletes a note, B retains the old note, then disconnects and pairs again',()=>{
 const s=store(),t=store()
 write(s,[note(3)],marks)
 const A=exchange(s,a,[]).upload,B=exchange(t,b,[A]).upload
 saveNoteRemoval(s,marks,[],read(s,marks)[0])
 const A2=exchange(s,a,[A,B]).upload
 sync(t,'',[],'off')
 const r=exchange(t,b,[A2,B])
 assert.equal(r.conflicts,undefined)
 assert.deepEqual(read(t,marks),[])
})
test('14 | A deletes a note, stays paired, B comes back stale without edits, no resurrection',()=>{
 const s=store(),t=store()
 write(s,[note(3)],marks)
 const A=exchange(s,a,[]).upload,B=exchange(t,b,[A]).upload
 saveNoteRemoval(s,marks,[],read(s,marks)[0])
 const A2=exchange(s,a,[A,B]).upload
 const r=exchange(t,b,[A2,B])
 assert.equal(r.conflicts,undefined);assert.deepEqual(read(t,marks),[])
 const A3=exchange(s,a,[A2,r.upload])
 assert.equal(A3.upload,null);assert.deepEqual(read(s,marks),[])
})
test('15 | new account needs explicit approval before sharing local data',()=>{
 const s=store(),t=store()
 write(s,[note(3)],marks)
 const A=exchange(s,a,[]).upload
 exchange(t,b,[A]);sync(t,'',[],'off')
 const fresh=exchange(t,c,[])
 assert.equal(fresh.accountChange,true)
 assert.equal(fresh.upload,undefined)
 const approved=sync(t,c,[],'r','',{allowTransfer:true})
 assert.equal(approved.upload.books[digest]['n:3'].value.quote,'test')
})
test('16 | A and B make genuinely conflicting changes, B chooses its own value, C returns stale',()=>{
 const {s,t,A,B}=setup(),u=store()
 const C=exchange(u,c,[A,B]).upload
 write(s,place(70));write(t,place(30))
 const A2=exchange(s,a,[A,B,C]).upload, conflict=exchange(t,b,[A2,B,C]).conflicts[0]
 const B2=sync(t,b,[A2,B,C],'r',JSON.stringify({[conflict.token]:conflict.local})).upload
 const C2=exchange(u,c,[A2,B2,C]).upload
 const A3=exchange(s,a,[A2,B2,C2]).upload
 assert.equal(read(s).progress,30);assert.equal(read(u).progress,30)
 assert.equal(exchange(t,b,[A3,B2,C2]).upload,null)
})
test('17 | both users add reading time, 50 sync cycles in stable file order',()=>{
 const s=store(),t=store();let A,B,expected=0
 for(let i=1;i<=50;i++){
  write(s,(read(s,time)||0)+2*minute,time);write(t,(read(t,time)||0)+minute,time);expected+=3
  A=stats(s,a,[A,B].filter(Boolean),A).doc
  B=stats(t,b,[A,B].filter(Boolean),B).doc
  A=stats(s,a,[A,B],A).doc
  assert.equal(read(s,time)/minute,expected)
  assert.equal(read(t,time)/minute,expected)
 }
})
test('18 | conflict on one word must not block propagation of the latest reading position',()=>{
 const {s,t,A,B}=setup()
 const w=meaning=>({'en|book':{word:'book',meaning}})
 const A1=optional(s,a,'words',w('A')).sections.words.doc
 const B1=optional(t,b,'words',{},[A1]).sections.words.doc
 const A2=optional(s,a,'words',w('A2'),[A1,B1],A1).sections.words.doc
 write(t,place(50))
 const r=sync(t,b,[A,B],'r','',{words:{local:w('B2'),docs:[A2,B1],base:B1}})
 assert.equal(r.conflicts[0].kind,'words')
 assert.equal(r.upload?.books[digest].pos.value.progress,50)
})

test('19 | stats after 2 sequential exchanges in the same list order, 20 quiet rounds',()=>{
 const s=store(),t=store()
 write(s,10*minute,time);write(t,5*minute,time)
 let A=stats(s,a).doc,B=stats(t,b,[A]).doc
 A=stats(s,a,[A,B],A).doc
 for(let i=0;i<20;i++){
   assert.equal(stats(s,a,[A,B],A).upload,false)
   assert.equal(stats(t,b,[A,B],B).upload,false)
 }
})
test('20 | importing an old ZIP into an already paired phone after note deletion',()=>{
 const s=store(),t=store()
 write(s,[note(5)],marks)
 const A=exchange(s,a,[]).upload,B=exchange(t,b,[A]).upload
 const snapshot=exportReadingBackup(t)
 saveNoteRemoval(s,marks,[],read(s,marks)[0])
 const A2=exchange(s,a,[A,B]).upload, B2=exchange(t,b,[A2,B]).upload
 assert.deepEqual(read(t,marks),[])
 importReadingBackup(t,snapshot,'zip',true,{[path]:digest})
 const B3=exchange(t,b,[A2,B2])
 assert.deepEqual(read(t,marks),[])
 exchange(s,a,[A2,B3.upload||B2])
 assert.deepEqual(read(s,marks),[])
})
test('21 | cached B only read A’s time without own journal entries, reconnect to same account',()=>{
 const s=store(),t=store()
 write(s,10*minute,time);write(s,{[src]:[10*minute,0,0]},d0)
 const A=stats(s,a).doc,B=stats(t,b,[A]).doc
 assert.equal(read(t,time)/minute,10)
 sync(t,'',[],'off')
 stats(t,c,[A,B])
 assert.equal(read(t,time)/minute,10)
})
test('22 | disconnect that happens while a local note removal is still pending',()=>{
 const s=store(),t=store()
 write(s,[note(3)],marks)
 const A=exchange(s,a,[]).upload,B=exchange(t,b,[A]).upload
 saveNoteRemoval(t,marks,[],note(3))
 sync(t,'',[],'off')
 const r=exchange(t,c,[A,B])
 assert.ok(r.conflicts||read(t,marks).length===0,'deleted note came back after re-pairing')
})
test('23 | unchanged cloud time retry after peer contributed more, baseline properly saved',()=>{
 const s=store(),t=store()
 write(s,10*minute,time);const A=stats(s,a).doc
 write(t,5*minute,time);const B=stats(t,b,[A]).doc
 write(s,14*minute,time);const A2=stats(s,a,[A,B],A).doc
 const B2=stats(t,b,[A2,B],B).doc
 stats(t,b,[A2,B],B2)
 assert.equal(read(t,time)/minute,19)
})

test('24 | B has a local position but no content binding when cloud notes arrive, first open should never delete notes from A',()=>{
 const s=store(),t=new Storage()
 write(s,place(10));write(s,[note(2)],marks)
 const A=exchange(s,a,[]).upload
 const B=exchange(t,b,[A]).upload
 importReadingBackup(t,{[path]:place(10)},'zip')
 linkReadingContent(t,path,digest)
 if(!t.getItem(path))firstOpen(t,path,digest)
 const B2=exchange(t,b,[A,B])
 assert.equal(B2.conflicts,undefined)
 exchange(s,a,[A,B2.upload||B])
 assert.equal(read(s,marks).length,1)
})
test('25 | B local position imported before the first sync with no notes, first sync properly brings the notes',()=>{
 const s=store(),t=store()
 write(s,place(10));write(s,[note(2)],marks)
 write(t,place(10))
 const A=exchange(s,a,[]).upload
 exchange(t,b,[A])
 assert.equal(read(t,marks).length,1)
})
test('26 | B receives notes before download, imports a different ZIP note and an explicit binding, no delete intended',()=>{
 const s=store(),t=new Storage()
 write(s,place(10));write(s,[note(3)],marks)
 const A=exchange(s,a,[]).upload
 const B=exchange(t,b,[A]).upload
 importReadingBackup(t,{[path]:place(10),[marks]:[note(7)]},'zip',true,{[path]:digest})
 linkReadingContent(t,path,digest)
 const r=exchange(t,b,[A,B])
 assert.equal(r.conflicts,undefined)
 exchange(s,a,[A,r.upload||B])
 assert.deepEqual(read(s,marks).map(n=>n.noteId).sort(),['3','7'])
})
test('27 | stats with two offline starts already converged, every device uses identical list order, no endless upload',()=>{
 const s=store(),t=store()
 write(s,10*minute,time);write(t,5*minute,time)
 const A=stats(s,a).doc,B=stats(t,b).doc
 let aa=stats(s,a,[A,B],A).doc,bb=stats(t,b,[A,B],B).doc
 for(let i=0;i<20;i++){
  const r=stats(s,a,[aa,bb],aa),q=stats(t,b,[aa,bb],bb)
  assert.equal(r.upload||q.upload,false)
  aa=r.doc;bb=q.doc
 }
})

test('28 | kill after each WebView write and retry with stale Android counters',()=>{
 const s=store(),t=store()
 write(s,10*minute,time)
 const A=stats(s,a).doc
 write(t,5*minute,time)
 const B=stats(t,b,[A]).doc
 write(s,14*minute,time)
 const A2=stats(s,a,[A,B],A).doc
 const snapshots=[]
 t.setItem=(k,v)=>{t.set(k,String(v));snapshots.push(new Storage(t))}
 stats(t,b,[A2,B],B)
 assert.ok(snapshots.length>=2)
 for(const copy of snapshots){
  const result=stats(copy,b,[A2,B],B)
  assert.equal(read(copy,time),19*minute)
  assert.deepEqual(result.doc.elapsed[digest],{[a]:14*minute,[b]:5*minute})
 }
})

test('29 | partial vocabulary commit, then an outdated decision must be rejected',()=>{
 const s=store(),t=store()
 const key='en|book',other='en|paper'
 const words=meaning=>({[key]:{word:'book',meaning}})
 const A=optional(s,a,'words',words('first')).sections.words.doc
 const B=optional(t,b,'words',{},[A]).sections.words.doc
 const A2=optional(s,a,'words',words('peer'),[A,B],A).sections.words.doc
 const local={...words('here'),[other]:{word:'paper',meaning:'new'}}
 const result=optional(t,b,'words',local,[B,A2],B)
 const pending=result.sections.words
 assert.deepEqual(pending.skip,[key])
 assert.deepEqual(pending.doc.items[key],B.items[key])
 assert.deepEqual(pending.wire.items[key],B.items[key])
 assert.deepEqual(pending.wire.items[other].value,local[other])
 const pick=r=>JSON.stringify({[r.conflicts[0].token]:r.conflicts[0].local})
 const A3=optional(s,a,'words',words('newer'),[pending.wire,A2],A2).sections.words.doc
 const next=optional(t,b,'words',local,[A3,pending.wire],pending.doc,{},pick(result))
 assert.equal(next.conflicts.length,1)
 assert.equal(next.sections.words.upload,false)
 const done=optional(t,b,'words',local,[pending.wire,A3],next.sections.words.doc,{},pick(next))
 assert.equal(done.conflicts,undefined)
 const resolved=done.sections.words.doc
 assert.deepEqual(resolved.items[key].value,local[key])
 assert.deepEqual(resolved.items[other].value,local[other])
 assert.equal(optional(t,b,'words',local,[resolved,A3],resolved).sections.words.upload,false)
})

test('30 | while disconnected switch copies after a deletion, then reconnect',()=>{
 const {s,t,A,B}=setup()
 linkReadingContent(s,other,digest)
 write(s,place(60),other)
 write(s,[note(2)],'bookmarks:'+other)
 const A2=exchange(s,a,[A,B]).upload
 const B2=exchange(t,b,[A2,B]).upload
 sync(s,'',[],'off')
 saveNoteRemoval(s,'bookmarks:'+other,[],note(2))
 linkReadingContent(s,path,digest)
 const A3=exchange(s,a,[A2,B2]).upload
 assert.equal(read(s).progress,60)
 exchange(t,b,[A3,B2])
 assert.deepEqual(read(t,marks),[])
 assert.equal(read(t).progress,60)
})

test('31 | an incomplete list at a new path cannot delete notes from an earlier binding',()=>{
 const s=store()
 write(s,[note(1),note(2)],marks)
 const A=exchange(s,a,[]).upload
 s.removeItem(marks)
 write(s,[note(2)],'bookmarks:'+other)
 linkReadingContent(s,other,digest)
 const r=exchange(s,a,[A])
 assert.equal(r.upload,null)
 assert.deepEqual(read(s,'bookmarks:'+other).map(n=>n.noteId).sort(),['1','2'])
})

test('32 | a partial list at the same path also needs an explicit removal',()=>{
 const s=store()
 write(s,[note(1),note(2)],marks)
 const A=exchange(s,a,[]).upload
 write(s,[note(2)],marks)
 assert.equal(exchange(s,a,[A]).upload,null)
 assert.deepEqual(read(s,marks).map(n=>n.noteId).sort(),['1','2'])
})

test('33 | undo after a committed deletion restores the exact note on both peers',()=>{
 const s=store(),t=store()
 write(s,[note(1)],marks)
 const A=exchange(s,a,[]).upload,B=exchange(t,b,[A]).upload
 saveNoteRemoval(s,marks,[],note(1))
 const A2=exchange(s,a,[A,B]).upload,B2=exchange(t,b,[A2,B]).upload
 assert.deepEqual(read(t,marks),[])
 saveNoteRemoval(s,marks,[note(1)],note(1),true)
 const A3=exchange(s,a,[A2,B2]).upload,B3=exchange(t,b,[A3,B2]).upload
 assert.deepEqual(read(t,marks),[note(1)])
 assert.equal(exchange(s,a,[A3,B3]).upload,null)
})

test('34 | exclusion freezes an existing remote version without deleting local progress',()=>{
 const {s,t,A,B}=setup()
 write(s,place(88));write(s,[note(4)],marks)
 write(t,place(30))
 const B2=exchange(t,b,[A,B]).upload
 const result=sync(s,a,[A,B2],'private','',{excluded:[digest]})
 assert.equal(result.upload,null)
 assert.equal(result.conflicts,undefined)
 assert.equal(read(s).progress,88)
 assert.deepEqual(read(s,marks),[note(4)])
 assert.equal(exchange(s,a,[A,B2]).conflicts.length,1)
})

test('35 | private daily minutes and speed remain on the device when public statistics merge',()=>{
 const s=store(),t=store()
 s.setItem('reading-journal-source',src)
 const journal=new ReadingJournal(s)
 journal.localOnly=true
 journal.add('2026-12-01',6*minute,250)
 journal.flush()
 journal.localOnly=false
 journal.add('2026-12-01',minute,150)
 journal.flush()
 write(s,6*minute,time)
 const result=sync(s,a,[],'private','',{excluded:[digest],stats:{docs:[],local:{[digest]:'2026-12-01/'}}})
 assert.ok(!JSON.stringify(result.sections.stats).includes(digest))
 const A=result.sections.stats.doc
 assert.deepEqual(A.days[d0],{[src]:[minute,150,1]})
 const B=stats(t,b,[A]).doc
 assert.deepEqual(read(t,d0),A.days[d0])
 assert.equal(read(s,d0)[privateSource][0],6*minute)
 assert.equal(stats(s,a,[A,B],A).doc.days[d0][privateSource],undefined)
})

test('36 | new conflicts retain source labels and retry decisions ignore fresh detection timestamps',()=>{
 const {s,t,A,B}=setup()
 write(s,place(35));write(t,place(81))
 const A2=sync(s,a,[A,B],'r','',{deviceLabel:'Tablet'}).upload
 const q=sync(t,b,[A2,B],'r','',{deviceLabel:'Phone'}).conflicts[0]
 assert.deepEqual(q.origins.map(x=>x.label),['Phone','Tablet'])
 assert.ok(q.origins.every(x=>x.time>0))
 const choice=JSON.stringify({[q.token]:1})
 const done=sync(t,b,[B,A2],'r',choice,{deviceLabel:'Renamed'})
 assert.ok(!done.conflicts)
 assert.equal(read(t).progress,35)
})

test('37 | stable bookmark order with reversed arrival and equal locations',()=>{
 const s=store(),t=store()
 const early={...note(3),position:place(1)}
 write(s,[note(6),early],marks);write(t,[note(1)],marks)
 const A=exchange(s,a,[]).upload,B=exchange(t,b,[]).upload
 exchange(s,a,[B,A]);exchange(t,b,[A,B])
 assert.deepEqual(read(s,marks),read(t,marks))
 assert.deepEqual(read(t,marks).map(n=>n.noteId),['1','3','6'])
})

test('undo after another device has already applied a batch deletion restores tags and text',async()=>{
 const {editLibraryNotes,restoreLibraryNotes}=await import('../../app/src/main/assets/cloud-sync.js')
 const s=store(),t=store()
 write(s,[note(1),note(2)],marks)
 const first=exchange(s,a,[]).upload
 const peer=exchange(t,b,[first]).upload
 const receipt=editLibraryNotes(s,[[marks,note(1)],[marks,note(2)]])
 const removed=exchange(s,a,[first,peer]).upload
 const applied=exchange(t,b,[removed,peer]).upload
 assert.deepEqual(read(t,marks),[])
 assert.equal(restoreLibraryNotes(s,receipt),true)
 const restored=exchange(s,a,[removed,applied]).upload
 exchange(t,b,[restored,applied])
 assert.deepEqual(read(t,marks).sort((a,b)=>a.noteId-b.noteId),[note(1),note(2)])
})

test('batch tag additions propagate and leave unselected notes unchanged',async()=>{
 const {editLibraryNotes}=await import('../../app/src/main/assets/cloud-sync.js')
 const s=store(),t=store()
 write(s,[note(1),note(2),note(3)],marks)
 const first=exchange(s,a,[]).upload
 const peer=exchange(t,b,[first]).upload
 assert.equal(editLibraryNotes(s,[[marks,note(1)],[marks,note(3)]],'Blue, Фэнтези'),true)
 const updated=exchange(s,a,[first,peer]).upload
 exchange(t,b,[updated,peer])
 for(const n of read(t,marks))assert.deepEqual(n.tags,n.noteId==='2'?['blue']:['blue','Фэнтези'])
 assert.equal(read(t,marks).length,3)
})
