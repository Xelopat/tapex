import {annualReading,ReadingJournal,isJournalKey,validDay,mergeDay,goalKey,validGoal} from './reading-journal.js'

import {tagsOf} from './note-tags.js'

// The reader keeps these records in the shared WebView origin.
export const readingBackupRevision='reading-backup-revision'
const positionKey=/^(position:|bookmarks:position:)[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}(?::[\s\S]+)?$/
const elapsedKey=/^elapsed:position:[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}(?::[\s\S]+)?$/
const archiveKey=/^archive-entry:[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/
const object=value=>value!==null&&typeof value==='object'&&!Array.isArray(value)
const position=value=>object(value)&&Number.isSafeInteger(value.index)&&value.index>=0&&
    Number.isFinite(value.offset)&&(!('cfi' in value)||typeof value.cfi==='string'||value.cfi===null)&&
    ['anchorInset','scrollHeight','scrollY'].every(key=>value[key]==null||Number.isFinite(value[key]))&&
    (value.scrollLayout==null||typeof value.scrollLayout==='string')&&
    (value.layout==null||value.layout==='pages'||value.layout==='scroll')
const bookmark=value=>object(value)&&position(value.position)&&
    (value.tags==null||Array.isArray(value.tags)&&value.tags.every(tag=>typeof tag==='string'))&&
    ['note','quote','highlightCfi','color','bookTitle','bookAuthor'].every(key=>value[key]==null||typeof value[key]==='string')&&
    (value.page==null||(Number.isSafeInteger(value.page)&&value.page>0))

function isReadingKey(key){return key===goalKey||positionKey.test(key)||archiveKey.test(key)||elapsedKey.test(key)||isJournalKey(key)}
function valid(key,value){
    if(key===goalKey)return validGoal(value)
    if(isJournalKey(key))return validDay(value)
    if(elapsedKey.test(key))return Number.isSafeInteger(value)&&value>=0
    if(archiveKey.test(key))return typeof value==='string'&&value.length>0
    if(!positionKey.test(key))return false
    return key.startsWith('bookmarks:')?Array.isArray(value)&&value.every(bookmark):position(value)
}

// Reading positions remain per URI. For identical content only one URI owns
// the notes, so a deleted note cannot reappear when opening the old path.
const memberOf=key=>key.slice('position:'.length+36)
// Both the elapsed counters and the daily journal first shipped in 2026.
// Only their difference predates the journal. Never add overlapping sessions
// twice or invent individual calendar dates for the original counters.
export function readingYears(storage,today=new Date()){
    const years=annualReading(new ReadingJournal(storage).snapshot(),today)
    const elapsed=new Map()
    for(let i=0;i<storage.length;i++){
        const key=storage.key(i)
        if(!elapsedKey.test(key))continue
        const value=Number(storage.getItem(key))
        if(!Number.isSafeInteger(value)||value<=0)continue
        const position=key.slice('elapsed:'.length)
        const digest=storage.getItem('reading-content:'+position)
        const book=digest?digest+memberOf(position):position
        elapsed.set(book,Math.max(value,elapsed.get(book)??0))
    }
    const lifetime=[...elapsed.values()].reduce((sum,ms)=>sum+ms,0)
    const dated=Object.values(years).reduce((sum,row)=>sum+row.ms,0)
    // Only migrate records from the launch year. Once the calendar spans
    // other years, keep the known offset instead of inferring dates anew.
    const key='reading-pre-journal-ms'
    let earlier=Number(storage.getItem(key))
    if(today.getFullYear()===2026&&Object.keys(years).every(y=>y==='2026')){
        earlier=Math.max(0,lifetime-dated)
        if(earlier!==Number(storage.getItem(key)))storage.setItem(key,String(earlier))
    }
    if(earlier>0&&Number.isSafeInteger(earlier)&&today.getFullYear()>=2026){
        const row=years[2026]??={ms:0,days:0}
        row.ms+=earlier
        row.incomplete=true
    }
    return years
}
function stageElapsed(storage,changes,from,to){
    const value=Number(storage.getItem('elapsed:'+from))
    const previous=Number(changes.has('elapsed:'+to)?changes.get('elapsed:'+to):storage.getItem('elapsed:'+to))
    if(value>0&&Number.isSafeInteger(value))changes.set('elapsed:'+to,String(Math.max(value,previous||0)))
}
function relocateNotes(storage,changes,source,key){
    const from='bookmarks:'+source,to='bookmarks:'+key
    const raw=storage.getItem(from)
    if(raw==null)return
    const incoming=JSON.parse(raw)
    const current=JSON.parse(changes.has(to)?changes.get(to):storage.getItem(to))??[]
    if(!valid(from,incoming)||!valid(to,current))throw new Error('Invalid bookmark data')
    changes.set(to,JSON.stringify(mergeBookmarks(incoming,current,true)))
    changes.set(from,null)
}

// Stage before the atomic rename. Only the exact verified replacement can
// consume the marker, including after a crash or several edits before opening.
export function prepareMetadataEdit(storage,id,entry,before,after){
    const key='position:'+id+(entry?':'+entry:'')
    if(!positionKey.test(key)||![before,after].every(h=>/^[a-f0-9]{64}$/.test(h)))return false
    const marker='metadata-change:'+key
    const bound=storage.getItem('reading-content:'+key)
    if(!bound||before===after)return true
    if(bound===before||storage.getItem(marker)===bound+':'+before)
        storage.setItem(marker,bound+':'+after)
    return true
}

export function linkReadingContent(storage,key,digest){
    if(!/^position:/.test(key)||!positionKey.test(key)||!/^[a-f0-9]{64}$/.test(digest))return
    const binding='reading-content:'+key
    const previousDigest=storage.getItem(binding)
    const changes=new Map()
    const marker='metadata-change:'+key
    const pending=storage.getItem(marker)
    const edited=pending&&pending===previousDigest+':'+digest
    if(pending)changes.set(marker,null)
    if(edited&&storage.getItem('reading-source:'+previousDigest)===key)
        changes.set('reading-source:'+previousDigest,null)
    const changed=previousDigest&&previousDigest!==digest&&!edited
    if(changed){
        const detached='position:'+previousDigest.replace(/^(.{8})(.{4})(.{4})(.{4})(.{12}).*$/,'$1-$2-$3-$4-$5')
        for(const prefix of ['', 'bookmarks:', 'elapsed:']){
            const value=storage.getItem(prefix+key)
            if(value!==null)changes.set(prefix+detached,value)
            changes.set(prefix+key,null)
        }
        changes.set('reading-source:'+previousDigest,detached)
    }
    const source=storage.getItem('reading-source:'+digest)
    if(source&&source!==key&&positionKey.test(source)&&source.startsWith('position:')&&memberOf(source)===memberOf(key)){
        const value=storage.getItem(source)
        // A duplicate path can still hold a position from before the last sync.
        // Switching copies is not an edit of the shared position.
        const paired=storage.getItem('tapex-cloud-v1')||storage.getItem('tapex-cloud-paused')
        if(value!==null&&(changed||storage.getItem(key)===null||paired))changes.set(key,value)
        relocateNotes(storage,changes,source,key)
        stageElapsed(storage,changes,source,key)
    }
    changes.set(binding,digest)
    changes.set('reading-source:'+digest,key)
    writeChanges(storage,changes)
}

export function readBinding(storage,id){
    const entry=storage.getItem('archive-entry:'+id)??''
    const key='position:'+id+(entry?':'+entry:'')
    return {entry,digest:storage.getItem('reading-content:'+key)??''}
}

export function relinkReading(storage,previous,replacement,entry,digest,exact,revision){
    const suffix=entry?':'+entry:''
    const from='position:'+previous+suffix
    const to='position:'+replacement+suffix
    if(!positionKey.test(from)||!positionKey.test(to)||digest&&!/^[a-f0-9]{64}$/.test(digest))
        throw new Error('Invalid reading binding')
    const bookmarks='bookmarks:'
    const binding='reading-content:'+to
    const targetDigest=storage.getItem(binding)
    const different=!!(digest&&targetDigest&&targetDigest!==digest)
    const read=key=>JSON.parse(storage.getItem(key))
    const previousPosition=read(from)
    const previousNotes=read(bookmarks+from)??[]
    const linked=digest?storage.getItem('reading-source:'+digest):null
    const alternate=linked&&linked!==to&&positionKey.test(linked)&&memberOf(linked)===suffix?linked:null
    const targetPosition=(different?null:read(to))??(alternate?read(alternate):null)
    const currentNotes=(different?null:read(bookmarks+to))??(alternate?read(bookmarks+alternate):null)??[]
    const changes=new Map([[readingBackupRevision,revision]])
    if(different){
        const detached='position:'+targetDigest.replace(/^(.{8})(.{4})(.{4})(.{4})(.{12}).*$/,'$1-$2-$3-$4-$5')
        for(const prefix of ['',bookmarks,'elapsed:']){
            const value=storage.getItem(prefix+to)
            if(value!==null)changes.set(prefix+detached,value)
            changes.set(prefix+to,null)
        }
        changes.set('reading-source:'+targetDigest,detached)
    }
    const resume=exact&&position(previousPosition)?previousPosition:targetPosition
    if(position(resume))changes.set(to,JSON.stringify(resume))
    const notes=exact?previousNotes:previousNotes.filter(note=>note.quote?.trim()||note.note?.trim()).map(note=>{
        const {page,highlightCfi,...copy}=note
        return {...copy,position:{index:0,offset:0},
            transferId:note.transferId??JSON.stringify(['relink',from,note]),
            unlocated:note.quote?.trim()?'search':'missing'}
    })
    if(notes.length||currentNotes.length)changes.set(bookmarks+to,JSON.stringify(mergeBookmarks(notes,currentNotes,false)))
    if(exact&&from!==to){
        stageElapsed(storage,changes,from,to)
        if(digest&&storage.getItem('reading-content:'+from)===digest)changes.set(bookmarks+from,null)
    }
    if(alternate&&alternate!==from){
        relocateNotes(storage,changes,alternate,to)
        stageElapsed(storage,changes,alternate,to)
    }
    if(entry)changes.set('archive-entry:'+replacement,entry)
    if(digest){
        changes.set(binding,digest)
        changes.set('reading-source:'+digest,to)
    }
    writeChanges(storage,changes)
}

// This lookup stays local. Only the matching reading records go into the ZIP.
export function transferSources(storage){
    const sources={}
    const prefix='reading-source:'
    for(let i=0;i<storage.length;i++){
        const key=storage.key(i)
        if(!key?.startsWith(prefix))continue
        const digest=key.slice(prefix.length),source=storage.getItem(key)
        if(/^[a-f0-9]{64}$/.test(digest)&&source?.startsWith('position:')&&positionKey.test(source)
            &&storage.getItem('reading-content:'+source)===digest)sources[digest]=source
    }
    return sources
}

export function exportReadingBackup(storage){
    const records={}
    for(let i=0;i<storage.length;i++){
        const key=storage.key(i)
        if(!isReadingKey(key))continue
        const value=JSON.parse(storage.getItem(key))
        if(!valid(key,value))throw new Error('Invalid reading record')
        records[key]=value
    }
    return records
}

export function readLibraryNotes(storage,{includeBookmarks=false}={}){
    const records={}, groups=new Map()
    for(let i=0;i<storage.length;i++){
        const key=storage.key(i)
        if(!key?.startsWith('bookmarks:position:')||!positionKey.test(key))continue
        try{
            const values=JSON.parse(storage.getItem(key))
            if(!Array.isArray(values))continue
            const notes=values.filter(value=>bookmark(value)&&(includeBookmarks||value.note?.trim()||value.quote?.trim()||tagsOf(value.tags).length))
            if(!notes.length)continue
            // Old releases copied notes for every URI. Group verified aliases
            // without modifying the original storage during a read or export.
            const path=key.slice('bookmarks:'.length)
            const hash=storage.getItem('reading-content:'+path)
            const group=hash?hash+memberOf(path):path
            const prior=groups.get(group)
            const primary=hash&&storage.getItem('reading-source:'+hash)===path
            if(!prior)groups.set(group,{key,notes})
            else if(primary)groups.set(group,{key,notes:mergeBookmarks(prior.notes,notes,true)})
            else prior.notes=mergeBookmarks(notes,prior.notes,true)
        }catch{}
    }
    for(const {key,notes} of groups.values())records[key]=notes
    return records
}

export function mergeBookmarks(incoming,existing,preferLocal){
    const signature=bookmark=>bookmark.transferId||bookmark.noteId||JSON.stringify([bookmark.position.index,
        bookmark.position.cfi||bookmark.position.offset,bookmark.note,bookmark.quote,bookmark.highlightCfi])
    const remaining=new Map()
    for(let i=incoming.length-1;i>=0;i--){
        const key=signature(incoming[i])
        if(!remaining.has(key))remaining.set(key,[])
        remaining.get(key).push(i)
    }
    const merged=[...incoming]
    for(const entry of existing){
        const index=remaining.get(signature(entry))?.pop()
        if(index==null)merged.push(entry)
        else{
            const current=preferLocal||entry.transferId?{...merged[index],...entry}:{...merged[index]}
            for(const field of ['color','bookTitle','bookAuthor'])
                if(current[field]==null&&entry[field]!=null)current[field]=entry[field]
            // Legacy backups have no tag field. Preserve labels when matching copies,
            // but respect an explicit edit (including removal) on local-first restore.
            if(merged[index].tags||entry.tags){
                current.tags=preferLocal&&entry.tags?tagsOf(entry.tags):
                    tagsOf([...(merged[index].tags??[]),...(entry.tags??[])])
            }
            merged[index]=current
        }
    }
    return merged
}

export function validateReadingBackup(records){
    if(!object(records))throw new Error('Invalid reading backup')
    for(const [key,value] of Object.entries(records))
        if(!valid(key,value))throw new Error('Invalid reading record')
    return true
}

// The native importer verifies each destination against the file on disk.
// Bind only those exact targets, never hashes supplied by a backup record.
function stageVerifiedNotes(storage,records,bindings,preferLocal,changes){
    const groups=new Map()
    for(const [key,digest] of Object.entries(bindings)){
        if(!key.startsWith('position:')||!positionKey.test(key)||!/^[a-f0-9]{64}$/.test(digest))
            throw new Error('Invalid verified destination')
        const prior=storage.getItem('reading-content:'+key)
        if(prior&&prior!==digest)throw new Error('Reading destination changed')
        const group=digest+memberOf(key)
        if(!groups.has(group))groups.set(group,{digest,keys:new Set()})
        groups.get(group).keys.add(key)
    }
    let count=0
    for(const {digest,keys} of groups.values()){
        const first=keys.values().next().value
        const source=storage.getItem('reading-source:'+digest)
        const owner=keys.has(source)?source:first
        if(source?.startsWith('position:')&&positionKey.test(source)&&memberOf(source)===memberOf(first)
            &&storage.getItem('reading-content:'+source)===digest)keys.add(source)
        let local=[],incoming=[],found=false
        for(const key of keys){
            changes.set('reading-content:'+key,digest)
            const name='bookmarks:'+key
            if(records[name]){
                incoming=mergeBookmarks(records[name],incoming,true)
                found=true
            }
            const raw=storage.getItem(name)
            if(raw==null)continue
            const notes=JSON.parse(raw)
            if(!valid(name,notes))throw new Error('Invalid local bookmarks')
            local=mergeBookmarks(notes,local,key!==owner)
            if(key!==owner)changes.set(name,null)
        }
        changes.set('reading-source:'+digest,owner)
        if(found||local.length)changes.set('bookmarks:'+owner,JSON.stringify(mergeBookmarks(incoming,local,preferLocal)))
        count+=incoming.length
    }
    return count
}

export function importReadingBackup(storage,records,revision,preferLocal=false,bindings={}){
    validateReadingBackup(records)
    const changes=new Map()
    let count=stageVerifiedNotes(storage,records,bindings,preferLocal,changes)
    for(const [key,value] of Object.entries(records)){
        if(key.startsWith('bookmarks:')){
            if(Object.hasOwn(bindings,key.slice('bookmarks:'.length)))continue
            count+=value.length
        }
        const previous=storage.getItem(key)
        let current
        if(key.startsWith('bookmarks:')||elapsedKey.test(key)||isJournalKey(key)||preferLocal){
            try{current=JSON.parse(previous)}catch{}
        }
        let merged=value
        if(valid(key,current)){
            if(key.startsWith('bookmarks:'))merged=mergeBookmarks(value,current,preferLocal)
            else if(isJournalKey(key))merged=mergeDay(current,value)
            else if(elapsedKey.test(key))merged=Math.max(value,current)
            else if(preferLocal)merged=current
        }
        const next=JSON.stringify(merged)
        if(previous!==next){
            changes.set(key,next)
            if(elapsedKey.test(key)){
                // Imported lifetime is a snapshot, not another reading session.
                const marker='tapex-import:'+key
                const old=Number(storage.getItem(marker))||0
                changes.set(marker,String(old+Math.max(0,merged-(Number(previous)||0))))
            }
        }
    }
    changes.set(readingBackupRevision,revision)
    writeChanges(storage,changes)
    return count
}

export function writeChanges(storage,changes){
    const previous=new Map()
    try{
        for(const [key,value] of changes){
            const old=storage.getItem(key)
            if(value===null)storage.removeItem(key)
            else storage.setItem(key,value)
            previous.set(key,old)
        }
    }catch(error){
        // Free the space occupied by new values before restoring the old ones.
        for(const key of previous.keys())storage.removeItem(key)
        for(const [key,value] of previous)if(value!==null)storage.setItem(key,value)
        throw error
    }
}
