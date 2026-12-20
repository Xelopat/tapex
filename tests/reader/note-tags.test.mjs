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
