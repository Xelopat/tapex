import assert from 'node:assert/strict'
import test from 'node:test'

// Only the ordered text walker and element positions are needed for batch boundaries.
globalThis.NodeFilter={SHOW_ELEMENT:1,SHOW_TEXT:4,SHOW_CDATA_SECTION:8}
globalThis.Node={ELEMENT_NODE:1,DOCUMENT_POSITION_FOLLOWING:4}
const {prepareSpeech,speechSample,speechRange,createSpeechScroll,createSpeechFollow}=await import('../../app/src/main/assets/reader-speech.js')

test('voice preview uses a bounded excerpt from the current position without moving the reader',()=>{
    const doc=documentWith('Earlier text.','Skip this. Chapter two.','The lights went out and the sky filled with stars.')
    const range={startContainer:doc.nodes[1],startOffset:11,
        cloneRange(){return {...this,collapse(){},comparePoint:node=>node.order-1}}}
    assert.deepEqual(speechSample({doc,range}),{language:'en',text:'Chapter two. The lights went out and the sky filled with stars.'})
    assert.equal(range.startOffset,11)
    const long=speechSample({doc:documentWith('🌊ocean '.repeat(60))})
    assert.ok(Array.from(long.text).length<=140)
    assert.ok(long.text.endsWith('ocean'))
    assert.equal(speechSample({doc:documentWith('…','   ')}),null)
    assert.equal(speechSample(null),null)
})

test('manual reading defers following until five seconds after the last touch, never on pause',()=>{
    let now=0,due,task,returns=0
    const clock={
        setTimeout(fn,delay){task=fn;due=now+delay;return 1},
        clearTimeout(){task=null},
    }
    const advance=ms=>{now+=ms;if(task&&now>=due){const next=task;task=null;next()}}
    const follow=createSpeechFollow(()=>returns++,clock)
    follow.playback(true)
    assert.ok(follow.follows)
    follow.touch(true)
    advance(6000)
    assert.ok(!follow.follows)
    follow.touch(false)
    advance(4000)
    follow.playback(true)
    follow.touch(true)
    follow.touch(false)
    advance(4999)
    assert.ok(!follow.follows)
    assert.equal(returns,0)
    advance(1)
    assert.ok(follow.follows)
    assert.equal(returns,1)
    follow.touch(false)
    follow.clear()
    assert.ok(follow.follows)
    follow.touch(false)
    follow.playback(false)
    advance(9000)
    assert.equal(returns,1)
    assert.ok(!follow.follows)
    follow.playback(true)
    assert.ok(follow.follows)
})

test('speech scroll commits only the visible transform, including on interruption',()=>{
    const canvas={scrollTop:100,clientHeight:1000,scrollHeight:3000}
    let active,progress=0
    const scroll=createSpeechScroll(canvas,{animate(){
        active={effect:{getComputedTiming:()=>({progress})},cancel(){active=null}}
        return active
    }})
    scroll.reveal(840,20,1000,true)
    const first=active
    progress=.5
    scroll.reveal(845,20,1000,true)
    assert.equal(first,active)
    assert.equal(canvas.scrollTop,100)
    scroll.stop()
    assert.equal(canvas.scrollTop,190)
    assert.equal(active,null)
    scroll.reveal(930,20,1000,true)
    progress=1
    first.onfinish()
    assert.equal(canvas.scrollTop,190)
    active.onfinish()
    assert.equal(canvas.scrollTop,370)
})

test('voice scroll keeps context, does not restart for every word and stops on pause',t=>{
    let callback
    const saved=[globalThis.requestAnimationFrame,globalThis.cancelAnimationFrame]
    t.after(()=>{[globalThis.requestAnimationFrame,globalThis.cancelAnimationFrame]=saved})
    globalThis.requestAnimationFrame=fn=>{callback=fn;return 1}
    globalThis.cancelAnimationFrame=()=>{callback=null}
    const tick=now=>{const step=callback;callback=null;step(now)}
    const canvas={scrollTop:0,clientHeight:1000,scrollHeight:3000}
    const scroll=createSpeechScroll(canvas)
    scroll.reveal(690,20,1000,true)
    assert.ok(!callback)
    scroll.reveal(740,20,1000,true)
    tick(0)
    tick(450)
    assert.equal(canvas.scrollTop,90)
    scroll.reveal(750,20,1000,true)
    tick(900)
    assert.equal(canvas.scrollTop,180)
    assert.ok(!callback)
    scroll.reveal(940,20,1000,true)
    tick(1000)
    tick(1200)
    const paused=canvas.scrollTop
    scroll.reveal(940,20,1000,false)
    assert.ok(!callback)
    assert.equal(canvas.scrollTop,paused)
    scroll.reveal(1040,20,1000,true)
    tick(1300)
    canvas.scrollTop=500
    tick(1400)
    assert.equal(canvas.scrollTop,500)
    assert.ok(!callback)
    scroll.reveal(2200,20,1000,true,true)
    tick(2000)
    tick(2500)
    const half=canvas.scrollTop
    assert.ok(half>500&&half<1640)
    scroll.reveal(2200,20,1000,true)
    assert.equal(canvas.scrollTop,half)
    tick(3050)
    assert.equal(canvas.scrollTop,1640)
    scroll.reveal(500,20,1000,true,true)
    tick(3100)
    tick(4150)
    assert.equal(canvas.scrollTop,80)
})

function documentWith(...lines){
    const nodes=lines.map((data,order)=>({data,order,length:data.length,parentElement:{closest:()=>({})}}))
    return {
        body:{},documentElement:{getAttribute:()=> 'en'},
        nodes,
        createRange:()=>({
            setStart(node,index){this.startContainer=node;this.startOffset=index},
            setEnd(node,index){this.endContainer=node;this.endOffset=index},
        }),
        createTreeWalker:()=>{
            let i=0
            return {set currentNode(node){i=nodes.indexOf(node)+1},nextNode:()=>nodes[i++]}
        },
        marker:order=>({nodeType:1,order,compareDocumentPosition:node=>node.order>=order?4:2}),
    }
}

test('word positions survive normalized spaces, markup, repeated words and surrogate pairs',()=>{
    const doc=documentWith('prefix','xxслово  \t','  📚 сл','ово')
    const anchor={startContainer:doc.nodes[1],startOffset:2}
    const range=speechRange(doc,anchor,9,14)
    assert.equal(range.startContainer,doc.nodes[2])
    assert.equal(range.startOffset,5)
    assert.equal(range.endContainer,doc.nodes[3])
    assert.equal(range.endOffset,3)
    assert.equal(speechRange(doc,anchor,12,15),null)
    assert.equal(speechRange(doc,null,0,4),null)
})

test('back steps can cross spine items and long sentences continue across batches',async()=>{
    const previous=documentWith('Last line.')
    const doc=documentWith('Before.','word '.repeat(1300)+'end. Next sentence.')
    const anchor={startContainer:doc.nodes[1],startOffset:0,collapse(){},
        comparePoint:node=>node.order-1}
    const result=[]
    await prepareSpeech(async()=>({sections:[{createDocument:()=>previous},{linear:'no'},{}]}),
        {doc,index:2,range:{cloneRange:()=>anchor}},()=>{},batch=>result.push(batch),
        new AbortController().signal)
    assert.deepEqual(result.filter(b=>b.history).map(b=>b.parts[0].text),['Last line.','Before.'])
    const parts=result.filter(b=>!b.history).flatMap(b=>b.parts)
    assert.ok(parts.length>13)
    assert.ok(parts.every(p=>p.text.length<=500))
    assert.equal(parts[0].continuation,false)
    assert.ok(parts.slice(1,-1).every(p=>p.continuation))
    assert.equal(parts.at(-1).text,'Next sentence.')
    assert.equal(parts.at(-1).continuation,false)
})

async function batches(docs,targets){
    const result=[]
    const sections=docs.map(doc=>({createDocument:()=>doc}))
    await prepareSpeech(async()=>({sections}),{doc:docs[0],index:0},()=>{},batch=>{
        result.push({chapter:batch.chapter,lines:batch.parts.map(part=>part.text)})
    },new AbortController().signal,Promise.resolve(targets))
    return result
}

test('scene dividers are silent but dialogue, numbers and formulae survive',async()=>{
    const doc=documentWith('* * *','— Да!','———','Глава 12','2 × 3 = 6','⁂','…','−12 °C')
    const result=await batches([doc])
    assert.deepEqual(result.flatMap(x=>x.lines),['— Да!','Глава 12','2 × 3 = 6','−12 °C'])
    assert.equal(speechSample({doc:documentWith('***','— Да!')}).text,'— Да!')
})

test('paragraph starts survive batch edges without adding breaks inside sentences',async()=>{
    const doc=documentWith('One. Two.','***','word '.repeat(1300)+'end. Next sentence.','Final.')
    const parts=[]
    await prepareSpeech(async()=>({sections:[{}]}),{doc,index:0},()=>{},batch=>parts.push(...batch.parts),
        new AbortController().signal)
    assert.deepEqual(parts.filter(p=>p.paragraphStart).map(p=>p.text.slice(0,4)),['One.','word','Fina'])
    assert.ok(parts.some(p=>p.continuation))
    assert.ok(parts.every(p=>!p.continuation||!p.paragraphStart))
})

test('a TOC anchor inside a section flushes the batch before the new chapter',async()=>{
    const doc=documentWith('One','Two','Three','Four')
    const marker=doc.marker(2)
    const result=await batches([doc],new Map([[0,[()=>marker,()=>doc.marker(0),()=>marker]]]))
    assert.deepEqual(result.map(b=>b.lines),[['One','Two'],['Three','Four']])
    assert.notEqual(result[0].chapter,result[1].chapter)
})

test('a chapter can span several spine items',async()=>{
    const docs=['One','Two','Three'].map(line=>documentWith(line))
    const result=await batches(docs,new Map([[0,[()=>0]],[2,[()=>0]]]))
    assert.equal(result[0].chapter,result[1].chapter)
    assert.notEqual(result[1].chapter,result[2].chapter)
})

test('without a TOC each section is a chapter, even across a 12-utterance batch',async()=>{
    const first=documentWith(...Array.from({length:13},(_,i)=>'Line '+i))
    const result=await batches([first,documentWith('Next')])
    assert.deepEqual(result.map(b=>b.lines.length),[12,1,1])
    assert.equal(result[0].chapter,result[1].chapter)
    assert.notEqual(result[1].chapter,result[2].chapter)
})
