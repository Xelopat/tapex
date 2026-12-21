import test from 'node:test'
import assert from 'node:assert/strict'
import {tagsOf,tagged,collectTags,tagText,parseTags} from '../../app/src/main/assets/note-tags.js'
import {readLibraryNotes,exportReadingBackup,importReadingBackup,mergeBookmarks,validateReadingBackup} from '../../app/src/main/assets/reading-backup.js'

class Storage extends Map {
    get length(){return this.size}
    key(i){return [...this.keys()][i]}
    getItem(k){return this.get(k)??null}
    setItem(k,v){this.set(k,''+v)}
    removeItem(k){this.delete(k)}
}
const key='bookmarks:position:12345678-4321-1234-1234-123456789abc'
const position={index:1,offset:.12}
const quote={position,noteId:'unique',quote:'Text #stays',highlightCfi:'range',color:'pink'}

test('one multi-word label, Cyrillic variants, no accidental empty labels',()=>{
    assert.deepEqual(parseTags(' #Ёж, ЕЖ, мир   книги ; #Life#life ,  '),['Ёж','мир книги','Life'])
    assert.deepEqual(tagsOf([null,42,'','#','🍁']),['🍁'])
    assert.equal(tagText(['Мир книги','Имена']),'#Мир книги  #Имена')
})
test('tag lookup matches whole tags only, counts notes not duplicates',()=>{
    const a={tags:['Мир','мир','Детство']},b={tags:['МИР','Мир книги']}
    assert.equal(tagged(b,'мир'),true)
    assert.equal(tagged({tags:['Мир книги']},'мир'),false)
    assert.equal(tagged({},''),true)
    assert.deepEqual(collectTags([a,b,{}])[0],{key:'мир',label:'Мир',count:2})
})
test('backup preserves quote text, tags and tagged positions but hides empty bookmarks from notes',()=>{
    const from=new Storage(),to=new Storage()
    const rows=[{...quote,tags:['Сюжет','🌊']},{position,note:'Комментарий'},{position,tags:['Цитата']},{position}]
    from.setItem(key,JSON.stringify(rows))
    importReadingBackup(to,exportReadingBackup(from),'v2')
    assert.deepEqual(readLibraryNotes(to)[key],rows.slice(0,3))
    assert.deepEqual(readLibraryNotes(to,{includeBookmarks:true})[key],rows)
    assert.deepEqual(JSON.parse(to.getItem(key)),rows)
    assert.throws(()=>validateReadingBackup({[key]:[{...quote,tags:[{}]}]}))
})
test('merge does not duplicate quotes or erase tags when restoring old backups',()=>{
    const a={...quote,tags:['A','B']},b={...quote,tags:['b','C']}
    assert.deepEqual(mergeBookmarks([quote],[a],false),[a])
    assert.deepEqual(mergeBookmarks([a],[b],false),[{...a,tags:['A','B','C']}])
    assert.deepEqual(mergeBookmarks([a],[{...quote,tags:[]}],true),[{...quote,tags:[]}])
})

test('swiping a library note removes matching paths only and respects later edits',async()=>{
    const {removeLibraryNote}=await import('../../app/src/main/assets/cloud-sync.js')
    const db=new Storage(),alias=key.replace('12345678','11111111'),other=key+':volume2'
    const second={...quote,noteId:'second'}
    for(const k of [key,alias,other]){
        db.setItem(k,JSON.stringify([quote,second]))
        db.setItem('reading-content:'+k.slice(10),'a'.repeat(64))
    }
    assert.equal(removeLibraryNote(db,key,{...quote,quote:'changed'}),false)
    assert.equal(removeLibraryNote(db,key,quote),true)
    assert.deepEqual(JSON.parse(db.getItem(key)),[second])
    assert.deepEqual(JSON.parse(db.getItem(alias)),[second])
    assert.deepEqual(JSON.parse(db.getItem(other)),[quote,second])
    assert.equal(removeLibraryNote(db,key,quote),false)
})

test('batch delete keeps unselected notes and records all removals in a single sync document',async()=>{
    const {removeLibraryNotes}=await import('../../app/src/main/assets/cloud-sync.js')
    const db=new Storage(),alias=key.replace('12345678','11111111'),other=key.replace('12345678','22222222')
    const second={...quote,noteId:'second'},keep={...quote,noteId:'keep'}
    const a='a'.repeat(64),b='b'.repeat(64),id='c'.repeat(32)
    for(const k of [key,alias,other]){
        db.setItem(k,JSON.stringify([quote,second,keep]))
        db.setItem('reading-content:'+k.slice(10),k===other?b:a)
    }
    const records=Object.fromEntries([quote,second,keep].map(value=>['n:'+value.noteId,{clock:{[id]:1},value}]))
    db.setItem('tapex-cloud-v1',JSON.stringify({id,books:{[a]:records,[b]:records}}))
    const selection=[[key,quote],[key,second],[other,second]]
    const before=[...db]
    assert.equal(removeLibraryNotes(db,selection.concat([[other,{...quote,tags:['new']}]])),false)
    assert.deepEqual([...db],before)
    assert.equal(removeLibraryNotes(db,selection),true)
    for(const k of [key,alias])assert.deepEqual(JSON.parse(db.getItem(k)),[keep])
    assert.deepEqual(JSON.parse(db.getItem(other)),[quote,keep])
    const {books}=JSON.parse(db.getItem('tapex-cloud-v1'))
    assert.equal(books[a]['n:unique'].value,null)
    assert.equal(books[a]['n:second'].clock[id],2)
    assert.equal(books[b]['n:second'].value,null)
    assert.deepEqual(books[b]['n:unique'].value,quote)
    assert.deepEqual(books[a]['n:keep'].value,keep)
})

test('batch delete rolls back earlier books on write failure',async()=>{
    const {removeLibraryNotes}=await import('../../app/src/main/assets/cloud-sync.js')
    const db=new Storage(),other=key+':volume2',data=JSON.stringify([quote])
    db.set(key,data).set(other,data)
    db.setItem=(k,v)=>{if(k===other)throw Error('quota');db.set(k,v)}
    assert.throws(()=>removeLibraryNotes(db,[[key,quote],[other,quote]]),/quota/)
    for(const k of [key,other])assert.equal(db.getItem(k),data)
})

test('batch labels preserve tags across alias paths, skipping unrelated archive members',async()=>{
    const {editLibraryNotes}=await import('../../app/src/main/assets/cloud-sync.js')
    const db=new Storage(),alias=key.replace('12345678','11111111'),other=key+':volume2'
    const a={...quote,tags:['День']},b={...quote,noteId:'second'},keep={...quote,noteId:'keep'}
    for(const k of [key,alias,other]){
        db.setItem(k,JSON.stringify([a,b,keep]))
        db.setItem('reading-content:'+k.slice(10),'b'.repeat(64))
    }
    const selected=[[key,a],[key,b]]
    assert.equal(editLibraryNotes(db,selected,' #  '),false)
    assert.equal(editLibraryNotes(db,selected,'#день, Ёж, еж'),true)
    for(const k of [key,alias])assert.deepEqual(JSON.parse(db.getItem(k)),[
        {...a,tags:['День','Ёж']},{...b,tags:['день','Ёж']},keep])
    assert.deepEqual(JSON.parse(db.getItem(other)),[a,b,keep])
    assert.equal(editLibraryNotes(db,selected,'stale'),false)
})

test('undo restores each copy in its order without replacing subsequent changes',async()=>{
    const {editLibraryNotes,restoreLibraryNotes}=await import('../../app/src/main/assets/cloud-sync.js')
    const db=new Storage(),alias=key.replace('12345678','11111111')
    const b={...quote,noteId:'second'},c={...quote,noteId:'third'}
    for(const k of [key,alias])db.setItem('reading-content:'+k.slice(10),'c'.repeat(64))
    db.setItem(key,JSON.stringify([quote,b,c]))
    db.setItem(alias,JSON.stringify([c,b,quote]))
    const receipt=editLibraryNotes(db,[[key,quote],[key,c]])
    const updated={...b,note:'changed'}
    db.setItem(alias,JSON.stringify([updated,{...quote,note:'newer'}]))
    assert.equal(restoreLibraryNotes(db,receipt),false)
    assert.deepEqual(JSON.parse(db.getItem(key)),[b])
    db.setItem(alias,JSON.stringify([updated]))
    assert.equal(restoreLibraryNotes(db,receipt),true)
    assert.deepEqual(JSON.parse(db.getItem(key)),[quote,b,c])
    assert.deepEqual(JSON.parse(db.getItem(alias)),[c,updated,quote])
    assert.equal(restoreLibraryNotes(db,receipt),false)
})
