import {t} from './i18n.js'
import {searchMatcher} from './vendor/fol/search.js'
import {textWalker} from './vendor/fol/text-walker.js'

const matcher=searchMatcher(textWalker,{})

export async function sectionDocument(section,signal){
    if(section.createDocument)return section.createDocument()
    const url=await section.load()
    try{
        const response=await fetch(url,{signal})
        if(!response.ok)throw Error(t('section_unavailable'))
        const mime=response.headers.get('content-type')?.includes('xhtml')?'application/xhtml+xml':'text/html'
        return new DOMParser().parseFromString(await response.text(),mime)
    }finally{section.unload?.()}
}

export async function* searchBook(createBook,query,signal){
    const book=await createBook()
    const navigation=document.createElement('foliate-view')
    navigation.book=book
    try{
        for(const [index,section] of book.sections.entries()){
            if(signal.aborted)return
            const doc=await sectionDocument(section,signal)
            if(!doc?.body||signal.aborted)continue
            for(const {range,excerpt} of matcher(doc,query)){
                if(signal.aborted)return
                yield {index,cfi:navigation.getCFI(index,range),before:excerpt.pre,match:range.toString(),after:excerpt.post}
            }
            await new Promise(resolve=>setTimeout(resolve,0))
        }
    }finally{book.destroy?.()}
}

// Library results carry the phrase, not fragile byte offsets into compressed markup.
// Map its first occurrence back to a DOM range, retaining offsets only for one window.
export function phraseStart(strings,query){
    const needle=query.toLowerCase().replaceAll('ё','е')
    if(!needle.length)return
    const prefix=new Uint16Array(needle.length)
    for(let i=1,j=0;i<needle.length;i++){
        while(j&&needle[i]!==needle[j])j=prefix[j-1]
        if(needle[i]===needle[j])j++
        prefix[i]=j
    }
    const nodes=new Uint32Array(needle.length),offsets=new Uint32Array(needle.length)
    let cursor=0,count=0,space=false
    for(let i=0;i<strings.length;i++){
        const text=strings[i].toLowerCase().replaceAll('ё','е')
        for(let k=0;k<text.length;k++){
            let c=text[k]
            if(c==='\u00ad'||c==='\u200b'||c==='\ufeff')continue
            if(/\s/u.test(c)){
                if(space)continue
                c=' '
            }
            space=c===' '
            nodes[cursor]=i
            offsets[cursor]=k
            cursor=(cursor+1)%needle.length
            while(count&&c!==needle[count])count=prefix[count-1]
            if(c===needle[count]&&++count===needle.length)
                return {node:nodes[cursor],offset:offsets[cursor]}
        }
    }
}

export async function locateLibraryPhrase(book,query,sectionId){
    const navigation=document.createElement('foliate-view')
    navigation.book=book
    const find=function* (strings,range){
        const hit=phraseStart(strings,query)
        if(hit)yield range(hit.node,hit.offset,hit.node,hit.offset)
    }
    // A ZIP's file order need not match the EPUB spine. Try the exact
    // chapter from the excerpt before any other instance of the phrase.
    const preferred=sectionId?book.sections.findIndex(section=>section.id===sectionId):-1
    let yielded=performance.now()
    for(let i=preferred<0?0:-1;i<book.sections.length;i++){
        if(preferred>=0&&i===preferred)continue
        const index=i<0?preferred:i,section=book.sections[index]
        try{
            const doc=await sectionDocument(section)
            if(doc?.body){
                for(const range of textWalker(doc,find))
                    return {index,offset:0,cfi:navigation.getCFI(index,range)}
            }
        }catch{/* A broken section should not prevent opening the rest of the book. */}
        if(performance.now()-yielded>30){
            await new Promise(resolve=>setTimeout(resolve,0))
            yielded=performance.now()
        }
    }
}
