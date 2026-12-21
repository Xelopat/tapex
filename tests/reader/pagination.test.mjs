import {FlowMeasure} from '../../app/src/main/assets/flow-pages.js'
import {chapterTimeline} from '../../app/src/main/assets/reader-navigation.js'
import test from 'node:test'
import assert from 'node:assert/strict'
import {PageNumbers,readPageLayout,savePageLayout,layoutTimeout,textColumnLimit} from '../../app/src/main/assets/pagination.js'
import {getEventListeners} from 'node:events'

test('tablet column follows font size without changing phones or fixed layouts',()=>{
    assert.equal(textColumnLimit(411,18),780)
    assert.equal(textColumnLimit(599,14),780)
    assert.equal(textColumnLimit(600,14),560)
    assert.equal(textColumnLimit(800,18),648)
    assert.equal(textColumnLimit(800,40),780)
    assert.equal(textColumnLimit(800,18,true),780)
})

test('a backgrounded reader can finish layout after the normal deadline',async()=>{
    const page=new EventTarget()
    let finish
    const layout=layoutTimeout(new Promise(resolve=>{finish=resolve}),5,page)
    page.hidden=true
    page.dispatchEvent(new Event('visibilitychange'))
    await new Promise(resolve=>setTimeout(resolve,20))
    page.hidden=false
    page.dispatchEvent(new Event('visibilitychange'))
    finish(3)
    assert.equal(await layout,3)
    assert.equal(getEventListeners(page,'visibilitychange').length,0)
})

test('the layout watchdog restarts on return and detaches on timeout',async()=>{
    const page=new EventTarget()
    page.hidden=true
    const layout=layoutTimeout(new Promise(()=>{}),5,page)
    page.hidden=false
    page.dispatchEvent(new Event('visibilitychange'))
    await assert.rejects(layout,Error)
    assert.equal(getEventListeners(page,'visibilitychange').length,0)
})

test('unknown section, non-linear content and changed chapter lengths invalidate only affected page offsets',()=>{
    const pages=new PageNumbers([{}, {linear:'no'}, {}, {}],false)
    pages.update(3,3)
    pages.update(0,2)
    assert.equal(pages.total,null)
    assert.equal(pages.locate(3),null)
    assert.deepEqual(pages.locate(2),{index:0,local:1,count:2})
    pages.words[0]=100
    assert.equal(pages.totalWords,null)
    pages.words[2]=250
    pages.words[3]=90
    assert.equal(pages.totalWords,440)
    assert.equal(pages.wordsAt(2,.5),225)
    pages.update(2,5)
    assert.equal(pages.total,10)
    pages.update(0,1)
    assert.equal(pages.total,9)
    assert.equal(pages.number(3,1),8)
    assert.deepEqual(pages.locate(2),{index:2,local:0,count:5})
    assert.equal(pages.locate(10),null)
})

test('reloading a saved layout replaces both page and word offsets',()=>{
    const previous=globalThis.localStorage
    let raw
    globalThis.localStorage={getItem:()=>raw,setItem:(key,value)=>{raw=value}}
    try{
        const book=new PageNumbers([{},{}],false,[100,200])
        book.update(0,10);book.update(1,11)
        savePageLayout('test',book,null,new Map())
        const different=new PageNumbers([{},{}],false,[10,20])
        different.update(0,4);different.update(1,3)
        assert.equal(different.total,7)
        assert.equal(different.totalWords,30)
        assert.ok(readPageLayout('test',different,false))
        assert.equal(different.total,21)
        assert.equal(different.totalWords,300)
        assert.deepEqual(different.locate(11),{index:1,local:0,count:11})
    }finally{globalThis.localStorage=previous}
})

test('page lookup agrees with a linear walk after repeated partial reflows',()=>{
    const sections=Array.from({length:300},(_,i)=>i%5?{}:{linear:'no'})
    const book=new PageNumbers(sections,false)
    for(let i=0;i<sections.length;i++)book.update(i,i%11+1)
    for(let i=0;i<60;i++){
        book.update(i*37%300,1+i%19)
        let page=0
        for(const [index,count] of book.counts.entries()){
            for(let local=0;local<count;local++){
                ++page
                assert.equal(book.number(index,local),page)
                assert.deepEqual(book.locate(page),{index,local,count})
            }
        }
        assert.equal(book.total,page)
    }
})

function joinedLayout(heights,screen=100){
    const pages=new PageNumbers(heights.map(h=>h?{}:{linear:'no'}),false,heights.map(h=>h??0))
    pages.joinSections=true
    const measure=new FlowMeasure(screen)
    for(const [index,height] of heights.entries()){
        if(!height)continue
        const lines=Array.from({length:height/10},(_,i)=>({top:10*i+1,bottom:10*i+9}))
        measure.append(lines,height)
        pages.update(index,Math.ceil(height/screen))
    }
    pages.flow=measure.finish(heights)
    return pages
}

test('small sections share a page and excluded notes do not move chapter markers',()=>{
    const heights=[30,20,null,50,40,10,60]
    const pages=joinedLayout(heights)
    assert.equal(pages.total,3)
    assert.deepEqual(pages.flow.cuts,[0,100,200,210])
    assert.deepEqual(pages.locate(2),{index:4,local:0,y:0,count:1})
    assert.equal(pages.number(3,0),1)
    assert.equal(pages.number(6,0),2)
    assert.equal(pages.number(6,1),3)
    const marks=chapterTimeline(pages,new Map([[0,[0]],[1,[0]],[3,[0]],[4,[0]],[6,[0,50]]]),heights,100)
    assert.deepEqual(marks.map(m=>m.page),[0,.3,.5,1,1.5,2])
    assert.deepEqual(marks.map(m=>m.word),[0,30,50,100,150,200])
})

test('global page numbers, jumps and reverse turns agree across hundreds of sections',()=>{
    const heights=Array.from({length:400},(_,i)=>i%9?10*(i*17%27+1):null)
    const pages=joinedLayout(heights)
    assert.equal(pages.total,Math.ceil(heights.reduce((s,n)=>s+n,0)/100))
    for(let page=pages.total;page>=1;page--){
        const {index,local,y}=pages.locate(page)
        assert.ok(y>=0&&y<heights[index])
        assert.equal(pages.flow.origins[index]+y,(page-1)*100)
        assert.equal(Math.floor(pages.flow.localAt(index,y+.35)),local)
        assert.equal(pages.number(index,local),page)
    }
})

test('joined cuts survive cache reload and stale or damaged layouts are rejected',()=>{
    const previous=globalThis.localStorage
    let raw
    globalThis.localStorage={getItem:()=>raw,setItem:(key,value)=>{raw=value}}
    try{
        const heights=[60,60,60,60]
        const pages=joinedLayout(heights)
        savePageLayout('joined',pages,heights,new Map())
        const other=joinedLayout([100,100,100,100])
        assert.ok(readPageLayout('joined',other,true))
        assert.deepEqual(other.locate(3),{index:3,local:1,y:20,count:1})
        for(const cuts of [null,[0,100,100,240],[0,200,100,240],[0,100,241]]){
            raw=JSON.stringify([{...JSON.parse(raw)[0],cuts}])
            assert.equal(readPageLayout('joined',other,true),null)
        }
    }finally{globalThis.localStorage=previous}
})
