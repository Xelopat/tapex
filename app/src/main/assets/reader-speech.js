import {sectionDocument} from './reader-search.js'
import * as CFI from './vendor/fol/epubcfi.js'

const silent='script,style,template,noscript,rt,rp,[hidden],[aria-hidden="true"],[role="doc-noteref"]'
const blocks='p,div,h1,h2,h3,h4,h5,h6,li,blockquote,pre,td,th,figcaption,dd,dt,section,article'
const word=/[\p{L}\p{M}\p{N}]/u
const limit=500

// Hold off navigation for the entire gesture, then count from finger-up.
export function createSpeechFollow(onReturn,clock=globalThis){
    let playing=false,browsing=false,timer
    function clear(){
        clock.clearTimeout(timer)
        browsing=false
    }
    function playback(active){
        if(active===playing)return
        playing=active
        clear()
    }
    function touch(pressed){
        if(!playing)return
        clock.clearTimeout(timer)
        browsing=true
        if(!pressed)timer=clock.setTimeout(()=>{
            if(!playing)return
            browsing=false
            onReturn()
        },5000)
    }
    return {playback,touch,clear,get follows(){return playing&&!browsing}}
}

// Keep a few lines of context ahead of the voice. New words on the same line
// must not restart the easing curve, especially at high speech rates.
export function createSpeechScroll(canvas,layer){
    let frame=null,motion=null
    function stop(){
        if(frame!==null)cancelAnimationFrame(frame)
        frame=null
        if(motion){
            // Commit the *visible* offset on interruption, even halfway through easing.
            const {animation,from,distance}=motion
            motion=null
            const progress=animation.effect.getComputedTiming().progress??0
            animation.cancel()
            if(Math.abs(canvas.scrollTop-from)<1)canvas.scrollTop=from+distance*progress
        }
    }
    function reveal(y,lineHeight,available,playing,returning=false){
        const from=canvas.scrollTop,top=y-from
        if(available<=0)return
        if(playing&&(frame!==null||motion))return
        const bottom=top+lineHeight
        if(!playing||!returning&&(bottom<=0||top>=available)){
            stop()
            if(bottom<=0||bottom>available)canvas.scrollTop=Math.max(0,y-available*.5)
            return
        }
        const returningAbove=returning&&top<available*.12
        if(!returningAbove&&bottom<available*.76)return
        const target=returningAbove?top-available*.42:bottom-available*.58
        const distance=Math.max(-from,Math.min(target,canvas.scrollHeight-canvas.clientHeight-from))
        if(Math.abs(distance)<1)return
        const duration=Math.min(1050,Math.max(650,Math.abs(distance)*5))
        // Keep ordinary speech steps on the compositor. Long returns still need
        // real scroll events to mount the intermediate chapters as they pass.
        if(layer?.animate&&Math.abs(distance)<=available){
            const animation=layer.animate([{transform:'translate3d(0,0,0)'},
                {transform:'translate3d(0,'+(-distance)+'px,0)'}],
                {duration,fill:'both',easing:'cubic-bezier(.33,0,.67,1)'})
            motion={animation,from,distance}
            animation.onfinish=()=>{if(motion?.animation===animation)stop()}
            return
        }
        let started,previous=from
        function advance(now){
            frame=null
            // Let a manual swipe or a layout correction take over.
            if(Math.abs(canvas.scrollTop-previous)>1)return
            started??=now
            const t=Math.min(1,(now-started)/duration)
            canvas.scrollTop=from+distance*t*t*(3-2*t)
            previous=canvas.scrollTop
            if(t<1)frame=requestAnimationFrame(advance)
        }
        frame=requestAnimationFrame(advance)
    }
    return {stop,reveal}
}

function* textNodes(doc,first,root=doc.body){
    const walker=doc.createTreeWalker(root,NodeFilter.SHOW_ELEMENT|NodeFilter.SHOW_TEXT|NodeFilter.SHOW_CDATA_SECTION,{
        acceptNode(node){
            if(node.nodeType!==Node.ELEMENT_NODE)return NodeFilter.FILTER_ACCEPT
            return node.matches(silent)||node.getAttribute('epub:type')==='noteref'
                ?NodeFilter.FILTER_REJECT:NodeFilter.FILTER_SKIP
        },
    })
    if(first){
        walker.currentNode=first
        yield first
    }
    for(let node; (node=walker.nextNode());)yield node
}

export function speechParagraph(doc,target){
    const block=target?.closest?.(blocks)
    if(!block||target.closest(silent))return null
    // A section wrapper may span a whole chapter. Ignore taps on its empty margins.
    for(const node of textNodes(doc,null,block)){
        if(!node.data.trim()||node.parentElement?.closest(blocks)!==block)continue
        const range=doc.createRange()
        range.setStart(node,0)
        range.collapse(true)
        return range
    }
    return null
}

// TTS offsets use UTF-16 in the whitespace-normalized utterance. Follow the
// original DOM from its CFI instead of searching for a potentially repeated word.
export function speechRange(doc,anchor,start,end){
    const first=anchor?.startContainer
    if(!first?.data||!(end>start))return null
    const range=doc.createRange()
    let offset=0,space=false
    for(const node of textNodes(doc,first)){
        for(let i=node===first?anchor.startOffset:0;i<node.data.length;i++){
            const blank=/\s/.test(node.data[i])
            if(blank&&space)continue
            space=blank
            if(offset===start)range.setStart(node,i)
            if(++offset===end){
                range.setEnd(node,i+1)
                return range
            }
        }
    }
    return null
}

let highlighted
export function highlightSpeech(range){
    const doc=range?.startContainer.ownerDocument
    if(highlighted!==doc)highlighted?.defaultView?.CSS?.highlights?.delete('readex-speech')
    highlighted=doc
    const view=doc?.defaultView
    if(!view?.CSS?.highlights||!view.Highlight)return
    if(!doc.head.querySelector('style[data-speech]')){
        const style=doc.createElement('style')
        style.dataset.speech=''
        style.textContent='::highlight(readex-speech){background-color:#ffd369!important;color:#221c0d!important}'
        doc.head.append(style)
    }
    const mark=new view.Highlight(range)
    mark.priority=2
    view.CSS.highlights.set('readex-speech',mark)
}

// Find the first readable line when the top of a scrolling viewport falls in a margin or image.
export function visibleSpeechStart(doc,top,bottom){
    if(!doc?.body)return null
    const range=doc.createRange()
    for(const node of textNodes(doc)){
        if(!node.data.trim())continue
        range.selectNodeContents(node)
        const rect=range.getBoundingClientRect()
        if(rect.bottom<=top||rect.top>=bottom||!rect.width)continue
        let start=0,end=node.length
        while(start<end){
            const middle=(start+end)>>1
            range.setEnd(node,middle+1)
            if(range.getBoundingClientRect().bottom>top)end=middle
            else start=middle+1
        }
        range.setStart(node,start)
        range.collapse(true)
        return range
    }
    return null
}

function* paragraphs(doc,anchor,before=false){
    let block, text='', spans=[]
    for(const node of textNodes(doc)){
        if(before&&anchor.comparePoint(node,0)>=0)break
        if(!before&&anchor?.comparePoint(node,node.length)<0)continue
        const next=node.parentElement?.closest(blocks)??doc.body
        if(block!==next){
            if(text.trim())yield {text,spans}
            block=next
            text=''
            spans=[]
        }
        let start=anchor?.startContainer===node?anchor.startOffset:0
        while(start>0&&word.test(node.data[start]??'')&&word.test(node.data[start-1]))start--
        const end=before&&anchor.startContainer===node?start:node.length
        if(before)start=0
        if(start<end){
            spans.push({node,start,offset:text.length})
            text+=node.data.slice(start,end)
        }
    }
    if(text.trim())yield {text,spans}
}

function* utterances(text,segmenter){
    // Ignore scene dividers, not the punctuation in dialogue, formulae or numbered headings.
    if(/^[\s*⁂∗✧✦★☆❦❧•·…._~—–―=─━-]+$/u.test(text))return
    const sentences=segmenter?segmenter.segment(text):[{segment:text,index:0}]
    for(const {segment,index} of sentences){
        let sentence=segment.trimStart(),offset=index+segment.length-sentence.length,continuation=false
        sentence=sentence.trimEnd()
        while(sentence.length>limit){
            const cut=sentence.slice(0,limit+1).search(/\s\S*$/)
            let end=cut>0?cut:limit
            if(/[\uD800-\uDBFF]/.test(sentence[end-1]))end--
            yield {text:sentence.slice(0,end).replace(/\s+/g,' '),offset,continuation}
            continuation=true
            const rest=sentence.slice(end).trimStart()
            offset+=sentence.length-rest.length
            sentence=rest
        }
        if(sentence)yield {text:sentence.replace(/\s+/g,' '),offset,continuation}
    }
}

// A sample never starts a reading session or advances its queue.
export function speechSample(start){
    if(!start?.doc?.body)return null
    const {doc,range}=start
    const language=doc.documentElement.getAttribute('lang')||''
    let segmenter
    try{segmenter=new Intl.Segmenter(language||undefined,{granularity:'sentence'})}catch{}
    const anchor=range?.cloneRange()
    anchor?.collapse(true)
    let sample=''
    for(const {text} of paragraphs(doc,anchor)){
        for(const part of utterances(text,segmenter)){
            if(!word.test(part.text))continue
            sample=sample?sample+' '+part.text:part.text
            // A title or a sentence fragment alone is too short to compare speeds.
            if(sample.length<36)continue
            const chars=Array.from(sample)
            if(chars.length>140){
                sample=chars.slice(0,140).join('')
                const space=sample.lastIndexOf(' ')
                if(space>=36&&!/\s/.test(chars[140]))sample=sample.slice(0,space)
            }
            return {language,text:sample.trimEnd()}
        }
    }
    return sample?{language,text:sample}:null
}

function speechSection(doc,range,setLanguage){
    if(!doc?.body)return null
    const anchor=range?.cloneRange()
    anchor?.collapse(true)
    setLanguage(doc)
    const language=doc.documentElement.getAttribute('lang')||''
    return {language,blocks:Array.from(paragraphs(doc,anchor)),doc,
        prior:anchor?Array.from(paragraphs(doc,anchor,true)).slice(-32):[]}
}

function* anchoredParts(paragraph,segmenter,doc,base){
    const range=doc.createRange()
    let spanIndex=0,first=true
    for(const {text,offset,continuation} of utterances(paragraph.text,segmenter)){
        const {spans}=paragraph
        while(spanIndex+1<spans.length&&spans[spanIndex+1].offset<=offset)spanIndex++
        const {node,start,offset:spanOffset}=spans[spanIndex]
        let cfi=''
        try{
            range.setStart(node,start+offset-spanOffset)
            range.collapse(true)
            cfi=CFI.joinIndir(base,CFI.fromRange(range))
        }catch{}
        yield {text,cfi,continuation,paragraphStart:first}
        first=false
    }
}

// A spine item can contain several TOC targets, or continue a previous chapter.
function chapterBoundaries(doc,targets){
    const markers=new Set()
    let startsChapter=false
    for(const resolve of targets??[]){
        let marker
        try{marker=resolve?.(doc)}catch{}
        if(marker?.nodeType===Node.ELEMENT_NODE)markers.add(marker)
        else startsChapter=true
    }
    const ordered=[...markers].sort((a,b)=>a.compareDocumentPosition(b)&Node.DOCUMENT_POSITION_FOLLOWING?-1:1)
    return {startsChapter,ordered}
}

export async function prepareSpeech(createBook,start,setLanguage,send,signal,chapterTargets){
    // The rendered document can be released when the reader navigates away.
    const first=speechSection(start.doc,start.range,setLanguage)
    const source=await createBook()
    try{
        const targets=await chapterTargets
        let chapter=0
        // Seed Back even when listening starts mid-book. Keep only a small lead-in.
        let previous=start.index-1
        while(previous>=0&&source.sections[previous].linear==='no')previous--
        for(let index=previous>=0?previous:start.index;index<source.sections.length&&!signal.aborted;index++){
            if(index<start.index&&index!==previous)continue
            const section=source.sections[index]
            if(index!==start.index&&section.linear==='no')continue
            let text
            try{text=index===start.index&&first?first:speechSection(await sectionDocument(section,signal),null,setLanguage)}
            catch(error){if(index<start.index)continue;throw error}
            if(!text||signal.aborted)continue
            const {language,blocks,doc}=text
            const {startsChapter,ordered}=chapterBoundaries(doc,targets?.get(index))
            if(startsChapter||!targets?.size)chapter++
            let marker=0
            const base=section.cfi??CFI.fake.fromIndex(index)
            let segmenter
            try{segmenter=new Intl.Segmenter(language||undefined,{granularity:'sentence'})}catch{}
            const groups=index<start.index?[[true,blocks.slice(-32)]]:[[true,text.prior],[false,blocks]]
            for(const [history,paragraphs] of groups){
                let batch=[]
                for(const paragraph of paragraphs){
                    const firstNode=paragraph.spans[0].node
                    while(marker<ordered.length&&ordered[marker].compareDocumentPosition(firstNode)&Node.DOCUMENT_POSITION_FOLLOWING){
                        if(batch.length)send({language,index,chapter,parts:batch,history})
                        batch=[]
                        chapter++
                        marker++
                    }
                    for(const part of anchoredParts(paragraph,segmenter,doc,base)){
                        batch.push(part)
                        if(batch.length<12)continue
                        send({language,index,chapter,parts:batch,history})
                        batch=[]
                        await new Promise(resolve=>setTimeout(resolve,0))
                        if(signal.aborted)return
                    }
                }
                if(batch.length)send({language,index,chapter,parts:batch,history})
            }
        }
    }finally{source.destroy?.()}
}
