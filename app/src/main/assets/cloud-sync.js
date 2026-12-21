import {parseTags,tagsOf} from './note-tags.js'
import {transferSources,validateReadingBackup,writeChanges,readingBackupRevision} from './reading-backup.js'
import {isJournalKey,validDay,mergeDay,privateSource} from './reading-journal.js'
const pendingTime='tapex-cloud-time'
const paused='tapex-cloud-paused'
const counters='tapex-cloud-counters'

// A device only replaces its own document. Clocks are per item, so unrelated
// changes (including a position and a note on that page) never conflict.
const cache='tapex-cloud-v1'
const device=/^[a-f0-9]{32}$/
const hash=/^[a-f0-9]{64}$/
const sample='position:00000000-0000-0000-0000-000000000000'
const dict=x=>x!==null&&typeof x==='object'&&!Array.isArray(x)
const check=x=>{if(!x)throw Error('Invalid sync data')}
const stringify=JSON.stringify
// Object insertion order depends on Drive pagination and the order of devices.
const canonical=value=>stringify(value,(_,v)=>dict(v)?
    Object.fromEntries(Object.keys(v).sort().map(key=>[key,v[key]])):v)
const equal=(a,b)=>canonical(a)===canonical(b)
function portablePosition(position){
    const {layout,scrollLayout,scrollY,scrollHeight,anchorInset,...anchor}=position
    return anchor
}
// A different page size, title or scroll layout is not a new reading position.
const samePlace=(a,b)=>!!a&&!!b&&a.index===b.index&&(a.part??0)===(b.part??0)&&!!a.pdfText===!!b.pdfText&&
    (a.cfi&&b.cfi?a.cfi===b.cfi:a.offset===b.offset)&&
    (a.progress===100)===(b.progress===100)
const fields=(...objects)=>[...new Set(objects.flatMap(x=>Object.keys(x??{})))].sort()
const noteKey=n=>'n:'+(n.noteId||n.transferId||stringify([n.position.index,n.position.cfi||n.position.offset,n.quote,n.note,n.highlightCfi]))
const safeNote=n=>dict(n)&&['noteId','transferId'].every(k=>n[k]==null||typeof n[k]==='string')
function validate(doc){
    check(doc?.version===1&&device.test(doc.id)&&dict(doc.books))
    for(const [digest,items] of Object.entries(doc.books)){
        check(hash.test(digest)&&dict(items))
        for(const [key,row] of Object.entries(items)){
            check((key==='pos'||key.startsWith('n:'))&&dict(row)&&dict(row.clock)&&Object.keys(row.clock).length)
            for(const [id,n] of Object.entries(row.clock))
                check(device.test(id)&&Number.isSafeInteger(n)&&n>0&&n<1e12)
            if(key==='pos'){
                validateReadingBackup({[sample]:row.value})
                check(row.value.bookTitle==null||typeof row.value.bookTitle==='string')
                const p=row.value.progress
                check(p==null||Number.isInteger(p)&&p>=0&&p<=100)
            }else if(row.value!==null){
                check(safeNote(row.value)&&key===noteKey(row.value))
                validateReadingBackup({['bookmarks:'+sample]:[row.value]})
            }
        }
    }
    return doc
}
function localBook(storage,key){
    const read=k=>JSON.parse(storage.getItem(k))
    const pos=read(key), notes=read('bookmarks:'+key)??[]
    const items={}
    if(pos!=null){
        validateReadingBackup({[key]:pos})
        items.pos=portablePosition(pos)
    }
    validateReadingBackup({['bookmarks:'+key]:notes})
    for(const n of notes){
        check(safeNote(n))
        const id=noteKey(n)
        check(!Object.hasOwn(items,id))
        items[id]=n
    }
    return items
}
function covers(a,b){
    return Object.entries(b).every(([d,n])=>(a[d]??0)>=n)
}
function combine(rows){
    const clock={}
    for(const row of rows)for(const [d,n] of Object.entries(row.clock))clock[d]=Math.max(clock[d]??0,n)
    return clock
}
function update(value,rows,id,origin){
    // Device and detection time are labels only. They never decide which edit wins.
    const clock=combine(rows)
    clock[id]=(clock[id]??0)+1
    return {clock,value,...(origin?{origin}:{})}
}
// Record the user's intent against the version they saw. A missing list
// (or a partial list restored from a ZIP) never constitutes a deletion.
// A library entry can be the merged view of identical files under different
// paths. Remove the same note from those aliases atomically, never another
// member of a book archive or a different quote on the same page.
export function removeLibraryNote(storage,listKey,note){
    return removeLibraryNotes(storage,[[listKey,note]])
}

export function removeLibraryNotes(storage,selection){
    return !!editLibraryNotes(storage,selection)
}

// The receipt exists only in the open dialog. Preserve the exact rows (including
// positions on alias paths), not a whole snapshot that could overwrite new notes.
export function editLibraryNotes(storage,selection,tagText=null){
    if(!selection.length)return false
    const receipt=[],labels=tagText===null?null:parseTags(tagText)
    if(labels&&!labels.length)return false
    const prefix='bookmarks:position:',groups=new Map(),changes=new Map()
    // Mirror readLibraryNotes: copies share notes, archive members do not.
    const groupOf=key=>{
        const digest=storage.getItem('reading-content:'+key.slice('bookmarks:'.length))
        return digest?digest+key.slice(prefix.length+36):key
    }
    for(const [key,note] of selection){
        if(!key.startsWith(prefix)||!note?.position)return false
        const group=groupOf(key),id=noteKey(note)
        if(!groups.has(group))groups.set(group,new Map())
        const wanted=groups.get(group)
        if(!wanted.has(id))wanted.set(id,{note,count:0,found:0})
        wanted.get(id).count++
    }
    for(let i=0;i<storage.length;i++){
        const key=storage.key(i)
        if(!key?.startsWith(prefix))continue
        const wanted=groups.get(groupOf(key))
        if(!wanted)continue
        const rows=JSON.parse(storage.getItem(key))
        if(!Array.isArray(rows))return false
        const seen=new Map(),keep=[],removed=[]
        for(const row of rows){
            const item=row?.position&&wanted.get(noteKey(row))
            const count=seen.get(item)||0
            if(!item||count>=item.count){keep.push(row);continue}
            // Reject stale selections before writing anything, even for an alias.
            if(!['note','quote','color','tags'].every(k=>stringify(row[k])===stringify(item.note[k])))return false
            if(labels)keep.push({...row,tags:tagsOf([...(row.tags??[]),...labels])})
            else removed.push([keep.length+removed.length,row])
            seen.set(item,count+1)
            item.found=Math.max(item.found,count+1)
        }
        if(seen.size)changes.set(key,stringify(keep))
        if(removed.length)receipt.push([key,groupOf(key),removed])
    }
    for(const group of groups.values())for(const item of group.values())if(item.found!==item.count)return false
    if(labels){writeChanges(storage,changes);return true}
    commitRemovals(storage,selection,false,changes)
    return receipt
}

export function restoreLibraryNotes(storage,receipt){
    const changes=new Map(),selection=[]
    for(const [key,group,removed] of receipt){
        const path=key.slice('bookmarks:'.length),digest=storage.getItem('reading-content:'+path)
        if((digest?digest+path.slice('position:'.length+36):key)!==group)return false
        const rows=JSON.parse(storage.getItem(key))
        if(!Array.isArray(rows))return false
        const existing=new Set(rows.map(noteKey))
        for(const [index,note] of removed){
            if(existing.has(noteKey(note)))return false
            rows.splice(index,0,note)
            selection.push([key,note])
        }
        changes.set(key,stringify(rows))
    }
    if(!selection.length)return false
    commitRemovals(storage,selection,true,changes)
    return true
}
export function saveNoteRemoval(storage,listKey,notes,note,undo=false){
    commitRemovals(storage,[[listKey,note]],undo,new Map([[listKey,stringify(notes)]]))
}
function commitRemovals(storage,selection,undo,changes){
    const key=storage.getItem(cache)!==null?cache:paused
    let doc,dirty=false
    for(const [listKey,note] of selection){
        const digest=storage.getItem('reading-content:'+listKey.slice('bookmarks:'.length))
        if(!digest||!hash.test(digest))continue
        if(doc===undefined)doc=JSON.parse(storage.getItem(key))
        const name=noteKey(note)
        const row=doc?.books?.[digest]?.[name]
        if(row&&(undo?row.value===null:row.value!==null)){
            const label=storage.getItem('tapex-sync-model')
            const origin=label?{label,device:doc.id.slice(-4),time:Date.now()}:null
            doc.books[digest][name]=update(undo?note:null,[row],doc.id,origin)
            dirty=true
        }
    }
    if(dirty)changes.set(key,stringify(doc))
    writeChanges(storage,changes)
}
function mergeItem(local,remote,id,choices,conflicts,digest,name,origin){
    const stamp=row=>row.origin&&typeof row.origin.label==='string'&&Number.isSafeInteger(row.origin.time)?
        {label:row.origin.label.slice(0,64),time:row.origin.time,
            ...(/^[a-f0-9]{4}$/.test(row.origin.device)?{device:row.origin.device}:{})}:null
    function joined(rows,value){
        const source=rows.map(stamp).filter(Boolean).sort((a,b)=>a.time-b.time||(a.label<b.label?-1:1))[0]
        return {clock:combine(rows),value,...(source?{origin:source}:{})}
    }
    let rows=local?[local,...remote]:remote
    rows=rows.filter((a,i)=>!rows.some((b,j)=>i!==j&&covers(b.clock,a.clock)&&
        (!covers(a.clock,b.clock)||j<i&&equal(a.value,b.value))))
    if(rows.every(r=>equal(r.value,rows[0].value)))return joined(rows,rows[0].value)
    if(name==='pos'&&rows.every(r=>samePlace(r.value,rows[0].value))){
        const value=rows.map(r=>r.value).sort((a,b)=>stringify(a)<stringify(b)?-1:1)[0]
        return joined(rows,value)
    }
    // The choice is valid only for the exact revisions shown to the reader.
    if(digest==='shelves'&&rows.every(r=>r.value!==null))
        return joined(rows,{rank:Math.min(...rows.map(r=>r.value.rank))})
    const token=canonical([digest,name,rows.map(({clock,value})=>({clock,value}))])
    const selected=choices[token]
    if(!Number.isInteger(selected)||!rows[selected]){
        conflicts.push({token,digest,position:name==='pos',values:rows.map(r=>r.value),local:rows.indexOf(local),origins:rows.map(stamp)})
        return null
    }
    return update(rows[selected].value,rows,id,origin)
}
export function noteOrder(a,b){
    const x=a.position,y=b.position
    return x.index-y.index||(x.part??0)-(y.part??0)||x.offset-y.offset||
        (noteKey(a)<noteKey(b)?-1:noteKey(a)>noteKey(b)?1:0)
}
function stage(storage,key,items,changes,blocked=new Set()){
    const notes=JSON.parse(storage.getItem('bookmarks:'+key))??[]
    // Position order with a stable tie break even when peers arrived in reverse order.
    const known=new Set(notes.map(noteKey))
    const incoming=Object.entries(items).filter(([k,r])=>k!=='pos'&&!blocked.has(k)&&r.value!==null&&!known.has(k)).map(([,r])=>r.value)
    const list=[...incoming,...notes.map(n=>blocked.has(noteKey(n))?n:items[noteKey(n)]?.value).filter(Boolean)].sort(noteOrder)
    if(!equal(notes,list))changes.set('bookmarks:'+key,stringify(list))
    const current=JSON.parse(storage.getItem(key))
    if(items.pos&&!blocked.has('pos')&&!samePlace(current,items.pos.value)){
        const anchor=portablePosition(items.pos.value)
        if(current?.layout)anchor.layout=current.layout
        changes.set(key,stringify(anchor))
    }
}

// A downloaded position can arrive before the first local open. Only use it
// after the reader has hashed the actual bytes and established the binding.
export function firstOpen(storage,key,digest){
    if(storage.getItem(key)||storage.getItem('bookmarks:'+key))return
    const raw=storage.getItem(cache)
    if(!raw)return
    const items=JSON.parse(raw).books[digest]
    const changes=new Map()
    if(items)stage(storage,key,items,changes)
    const ms=JSON.parse(storage.getItem(pendingTime))?.[digest]
    if(ms>0&&!storage.getItem('elapsed:'+key))changes.set('elapsed:'+key,String(ms))
    writeChanges(storage,changes)
}

// Optional sections have separate documents. An older client can update its
// positions, or an opt-out device can sync notes, without erasing any of them.
function syncItems(id,kind,{docs,base,local,linked},choices,conflicts,origin,hidden){
    const peers=docs.slice().sort((a,b)=>a.id.localeCompare(b.id))
    const before=base?.items??{}
    const items={}
    for(const doc of peers){
        check(doc.version===1&&device.test(doc.id)&&dict(doc.items))
        for(const [key,row] of Object.entries(doc.items)){
            check(kind==='words'?key.includes('|'):/^[a-f0-9]{64}:(favorites|queue|group:.+)$/.test(key))
            check(dict(row)&&dict(row.clock)&&Object.keys(row.clock).length>0)
            for(const [owner,n] of Object.entries(row.clock))
                check(device.test(owner)&&Number.isSafeInteger(n)&&n>0&&n<1e12)
            check(row.value===null||dict(row.value))
            if(row.value!==null&&kind==='shelves')
                check(Number.isInteger(row.value.rank)&&row.value.rank>=-1&&row.value.rank<=10000000)
        }
    }
    for(const key of fields(before,local,...peers.map(d=>d.items))){
        if(hidden(key))continue
        let current=before[key]
        // A missing file on this device is not a request to remove it from a shelf.
        if(key in local||current&&(kind==='words'||linked[key.slice(0,64)])){
            const value=local[key]??null
            if(!equal(value,current?.value))current=update(value,current?[current]:[],id,origin)
        }
        const rows=peers.map(d=>d.items[key]).filter(Boolean)
        const item=mergeItem(current,rows,id,choices,conflicts,kind,key,origin)
        if(item)items[key]=item
        else {
            // Keep the last applied baseline for an unresolved local edit.
            if(before[key])items[key]=before[key]
            Object.assign(conflicts.at(-1),{kind,key})
        }
    }
    if(kind==='shelves'){
        const groups=new Map()
        for(const [key,row] of Object.entries(items)){
            if(!row.value||row.value.rank<0||conflicts.some(c=>c.kind===kind&&c.key===key))continue
            const group=key.slice(65)
            if(!groups.has(group))groups.set(group,[])
            groups.get(group).push(key)
        }
        for(const keys of groups.values()){
            keys.sort((a,b)=>items[a].value.rank-items[b].value.rank||(a<b?-1:1))
            let last=-1
            for(const key of keys){
                const row=items[key],rank=Math.max(last+1,row.value.rank)
                if(rank!==row.value.rank)items[key]=update({rank},[row],id,origin)
                last=rank
            }
        }
    }
    return {version:1,id,items}
}

function syncStats(storage,id,{docs,base,local},sources,changes,excluded){
    const days={},dates={},elapsed={}
    const add=(key,value)=>{
        check(isJournalKey(key)&&validDay(value))
        const {[privateSource]:ignored,...shared}=value
        if(Object.keys(shared).length)days[key]=mergeDay(days[key]??{},shared)
    }
    for(let i=0;i<storage.length;i++){
        const key=storage.key(i)
        if(isJournalKey(key))add(key,JSON.parse(storage.getItem(key)))
    }
    // A re-read extends the history. Combine corresponding start/end dates
    // instead of counting the same completion again on the second device.
    function history(digest,value){
        check(hash.test(digest)&&typeof value==='string'&&value.length<=65536)
        if(excluded.has(digest))return
        const periods=dates[digest]?.split(';')??[]
        for(const [i,pair] of value.split(';').entries()){
            const [a,b]=pair.split('/')
            const [oldA,oldB]=(periods[i]??'').split('/')
            const earliest=(a,b)=>[a,b].filter(x=>x&&x!=='?').sort()[0]||a||b||''
            periods[i]=earliest(oldA,a)+'/'+earliest(oldB,b)
        }
        dates[digest]=periods.join(';')
    }
    for(const [digest,value] of Object.entries(local))history(digest,value)
    for(const doc of [...docs,...(base?[base]:[])]){
        check(doc.version===1&&device.test(doc.id)&&dict(doc.days)&&dict(doc.dates)&&dict(doc.elapsed))
        for(const [key,value] of Object.entries(doc.days))add(key,value)
        for(const [digest,value] of Object.entries(doc.dates))history(digest,value)
        for(const [digest,counts] of Object.entries(doc.elapsed)){
            check(hash.test(digest)&&dict(counts))
            if(excluded.has(digest))continue
            const row=elapsed[digest]??={}
            for(const [source,ms] of Object.entries(counts)){
                check(device.test(source)&&Number.isSafeInteger(ms)&&ms>=0)
                row[source]=Math.max(row[source]??0,ms)
            }
        }
    }
    for(const [key,day] of Object.entries(days)){
        const current=JSON.parse(storage.getItem(key))
        const full=current?.[privateSource]?{...day,[privateSource]:current[privateSource]}:day
        if(!equal(current,full))changes.set(key,stringify(full))
    }
    const total=row=>Object.values(row??{}).reduce((a,b)=>a+b,0)
    const pending={},timeChanges=new Map()
    // Keep the applied vector in the same WebView transaction as elapsed.
    // Android SharedPreferences may still contain the previous successful baseline.
    const ledger=JSON.parse(storage.getItem(counters))??{}
    const source=storage.getItem('reading-journal-source')
    const shared=!base&&source&&docs.some(doc=>Object.values(doc.days).some(day=>Object.hasOwn(day,source)))
    for(const digest of fields(sources,elapsed,ledger)){
        if(excluded.has(digest))continue
        const key=sources[digest],time='elapsed:'+key
        const localTime=key?Number(storage.getItem(time)):0
        check(Number.isSafeInteger(localTime)&&localTime>=0)
        const row=elapsed[digest]??{}
        const prior=ledger[digest]??base?.elapsed[digest]
        for(const [owner,ms] of Object.entries(prior??{}))row[owner]=Math.max(row[owner]??0,ms)
        const marker='tapex-import:'+time
        const imported=key?Number(storage.getItem(marker)):0
        const baseline=total(prior??(shared?row:null))
        // Legacy ZIPs contain a total, not the per-device counters. Count only
        // the part of that snapshot not already represented by the remote sum.
        const increase=Math.max(0,localTime-baseline)
        const overlap=Math.min(imported,increase,Math.max(0,total(row)-baseline))
        const delta=increase-overlap
        if(delta>0)row[id]=(row[id]??0)+delta
        const ms=total(row)
        check(Number.isSafeInteger(ms)&&ms>=0)
        if(imported)timeChanges.set(marker,null)
        if(ms){
            elapsed[digest]=row
            ledger[digest]=row
            if(key&&ms>localTime)timeChanges.set(time,String(ms))
            if(!key)pending[digest]=ms
        }
    }
    if(Object.keys(ledger).length&&!equal(ledger,JSON.parse(storage.getItem(counters))))
        changes.set(counters,canonical(ledger))
    // If the process dies between writes, a missing total can be restored
    // from the vector. A total saved first would count remote minutes twice.
    for(const [key,value] of timeChanges)changes.set(key,value)
    const pendingValue=Object.keys(pending).length?canonical(pending):null
    if(storage.getItem(pendingTime)!==pendingValue)changes.set(pendingTime,pendingValue)
    return {version:1,id,days,dates,elapsed}
}

export function sync(storage,id,documents,revision,choice='',extra={}){
    if(!id){
        const moves=new Map([[pendingTime,null]])
        if(storage.getItem(cache)){
            moves.set(cache,null)
            moves.set(paused,storage.getItem(cache))
        }
        writeChanges(storage,moves)
        return {cleared:true}
    }
    check(device.test(id)&&Array.isArray(documents))
    const previous=JSON.parse(storage.getItem(cache)??storage.getItem(paused))
    const peers=documents.map(validate).sort((a,b)=>a.id.localeCompare(b.id))
    // The native side authenticates the account before allowing a change of
    // namespace. A document from our former installation also proves continuity.
    const returning=previous&&!extra.allowTransfer&&(previous.id===id||peers.some(d=>d.id===previous.id)||
        ['stats','shelves','words'].some(k=>extra[k]?.docs?.some(d=>d.id===previous.id)))
    if(previous&&!returning&&!extra.allowTransfer)return {accountChange:true}
    const base=returning?validate(previous).books:{}
    const sources=transferSources(storage)
    const excluded=new Set(extra.excluded??[])
    const localWords=new Set(extra.localWords??[])
    const origin=extra.deviceLabel?{label:extra.deviceLabel.slice(0,64),device:id.slice(-4),time:Date.now()}:null
    for(const digest of Object.keys(sources)){
        const parent=storage.getItem('tapex-container:'+digest)
        const path=sources[digest]
        if(excluded.has(parent)||(path.length>45&&extra.localReaders?.includes(path.slice(9,45))))excluded.add(digest)
    }
    // Metadata edits keep their original reading identity. Never conflate
    // different translations or user-grouped editions with a verified rewrite.
    for(const [hash,original] of Object.entries(extra.editions??{})){
        if(!sources[hash]||!/^[a-f0-9]{64}$/.test(original)||hash===original)continue
        if(excluded.has(hash)||excluded.has(original)){excluded.add(hash);excluded.add(original);continue}
        sources[original]=sources[hash]
        delete sources[hash]
    }
    const own=peers.find(d=>d.id===id)
    const books={},outgoing={},changes=new Map(),progress={}
    const choices=choice?JSON.parse(choice):{}, conflicts=[]
    for(const digest of fields(sources,base,...peers.map(d=>d.books))){
        const key=sources[digest], before=base[digest]??{}
        if(excluded.has(digest)){
            // Freeze the local baseline and the last public version independently.
            if(base[digest])books[digest]=before
            if(own?.books[digest])outgoing[digest]=own.books[digest]
            continue
        }
        const local=key?localBook(storage,key):{}
        const others=peers.map(d=>d.books[digest]).filter(Boolean)
        const book={},publish={},blocked=new Set()
        for(const name of fields(before,local,...others)){
            let current=before[name]
            const remote=others.map(b=>b[name]).filter(Boolean)
            const position=name==='pos'
            if(key&&name in local){
                const value=local[name]??null
                const same=position?samePlace:equal
                if(!same(value,current?.value)&&!(current?.value===null&&value!==null)){
                    const parents=current?[current]:[]
                    // An independent save of the unchanged starting point must
                    // not compete with a subsequent move away from that point.
                    if(current&&position)for(const peer of remote)
                        if(samePlace(peer.value,current.value)&&covers(peer.clock,current.clock)
                            &&(peer.clock[id]??0)===(current.clock[id]??0))parents.push(peer)
                    current=update(value,parents,id,origin)
                }
            }
            const item=mergeItem(current,remote,id,choices,conflicts,digest,name,origin)
            if(item)book[name]=publish[name]=item
            else{
                blocked.add(name)
                if(before[name])book[name]=before[name]
                const prior=own?.books[digest]?.[name]
                if(prior)publish[name]=prior
            }
        }
        if(Object.keys(book).length)books[digest]=book
        if(Object.keys(publish).length)outgoing[digest]=publish
        if(key&&Object.keys(book).length){
            stage(storage,key,book,changes,blocked)
            if(changes.has(key)&&book.pos?.value.progress!=null)
                progress[key.slice(9,45)]=book.pos.value.progress
        }
    }
    const sections={}
    for(const kind of ['words','shelves','stats']){
        if(!extra[kind])continue
        const hidden=key=>kind==='words'?localWords.has(key):excluded.has(key.slice(0,64))
        const doc=kind==='stats'?syncStats(storage,id,extra[kind],sources,changes,excluded):
            syncItems(id,kind,extra[kind],choices,conflicts,origin,hidden)
        const own=extra[kind].docs.find(d=>d.id===id)
        const skip=conflicts.filter(c=>c.kind===kind).map(c=>c.key)
        let wire=doc
        if(kind!=='stats'){
            const prior=extra[kind].base?.items??{}
            for(const key of fields(prior,own?.items).filter(hidden)){
                if(prior[key])doc.items[key]=prior[key]
                skip.push(key)
            }
        }
        if(skip.length){
            wire={...doc,items:{...doc.items}}
            for(const key of skip){
                const prior=own?.items[key]
                if(prior)wire.items[key]=prior
                else delete wire.items[key]
            }
        }
        check(new TextEncoder().encode(stringify(wire)).length<=4*1024*1024)
        const upload=!equal(wire,own)&&(!!own||kind==='stats'||!!Object.keys(wire.items).length)
        sections[kind]={doc,upload,...(skip.length?{skip,...(upload?{wire}:{})}:{})}
    }
    const doc=validate({version:1,id,books})
    const wire=validate({version:1,id,books:outgoing})
    const data=stringify(doc)
    check(new TextEncoder().encode(data).length<=4*1024*1024)
    check(new TextEncoder().encode(stringify(wire)).length<=4*1024*1024)
    const changed=[...changes.keys()].some(k=>k!==counters&&k!==pendingTime&&!k.startsWith('tapex-import:'))
    if(changed)changes.set(readingBackupRevision,revision)
    if(origin&&storage.getItem('tapex-sync-model')!==origin.label)changes.set('tapex-sync-model',origin.label)
    if(storage.getItem(paused))changes.set(paused,null)
    if(!returning&&previous){
        if(!extra.stats)changes.set(counters,null)
        if(!changes.has(pendingTime))changes.set(pendingTime,null)
    }
    if(!equal(doc,JSON.parse(storage.getItem(cache))))changes.set(cache,data)
    writeChanges(storage,changes)
    const upload=!equal(wire,own)&&Object.keys(outgoing).length?wire:null
    const catalogProgress={}
    if(extra.catalogProgress)for(const [digest,book] of Object.entries(books)){
        const value=book.pos?.value?.progress
        if(!excluded.has(digest)&&Number.isFinite(value))catalogProgress[digest]=Math.round(value)
    }
    return {changed,progress,sections,count:Object.keys(books).length,
        ...(extra.catalogProgress?{catalogProgress}:{}),
        ...(conflicts.length?{conflicts,...(upload?{upload}:{})}:{upload})}
}
