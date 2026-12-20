import test from 'node:test'
import assert from 'node:assert/strict'
import {alignedEdge,cutsForLines,flowBreak,locateLinePage,pageHints,restoredFlowTop} from '../../app/src/main/assets/flow-pages.js'

test('old FB2 pages without an anchor resume within the same section',()=>{
    const old=offset=>({layout:'pages',offset})
    const cuts=[0,680,1362,1463]
    assert.equal(restoredFlowTop(old(1),1463,cuts),1362)
    assert.equal(restoredFlowTop(old(.5),1463,cuts),680)
    assert.equal(restoredFlowTop(old(1),240,[0,240]),0)
    assert.equal(restoredFlowTop({offset:.5},1463,cuts),731.5)
    assert.equal(restoredFlowTop(old(.5),1463),731.5)
})

test('after scrolling, incomplete lines stay on the next or previous page',()=>{
    const lines=[{top:3,bottom:21},{top:25,bottom:43},{top:48,bottom:66}]
    assert.equal(flowBreak(lines,31,true),23)
    assert.equal(flowBreak(lines,31,false),45)
    assert.equal(flowBreak(lines,12,true),3)
    assert.equal(flowBreak(lines,59,false),66)
    assert.equal(flowBreak([],180,true),180)
})

test('thousands of fractional line boxes remain whole across round trips',()=>{
    const lines=Array.from({length:150000},(_,i)=>{
        const top=5+i*26.2+Math.floor(i/4)*4
        return {top,bottom:top+21.4}
    })
    const cuts=cutsForLines(lines,lines.at(-1).bottom+7,711)
    assert.ok(cuts.length>5000)
    let k=0
    for(let i=0;i<cuts.length-1;i++){
        const start=cuts[i],end=cuts[i+1]
        assert.ok(end>start&&end<=start+711)
        assert.equal(Math.floor(locateLinePage(cuts,start-.35)),i)
        if(i>0)assert.equal(alignedEdge(cuts,start-.35,-1),cuts[i-1])
        if(i<cuts.length-2)assert.equal(alignedEdge(cuts,start+.35,1),end)
        while(k<lines.length&&lines[k].top<end){
            assert.ok(lines[k].top>=start&&lines[k].bottom<=end)
            k++
        }
    }
    assert.equal(k,lines.length)
    assert.equal(alignedEdge(cuts,73,1),undefined)
})

test('a full height illustration gets its own screen and tall images remain reachable',()=>{
    assert.deepEqual(cutsForLines([{top:4,bottom:20},{top:30,bottom:130}],130,100),[0,30,130])
    assert.deepEqual(cutsForLines([{top:0,bottom:305}],305,100),[0,100,200,300,305])
    assert.deepEqual(cutsForLines([],32,100),[0,32])
})

test('seeking can start inside a long paragraph without retaining book text',()=>{
    const blocks=[[5,40],[46,240],[245,288]].map(([top,bottom])=>({
        getBoundingClientRect:()=>({top,bottom}),
    }))
    assert.deepEqual(pageHints(blocks,[0,100,200,300,400]),[0,50,100,1,-540,100,1,-1540,100,-1,0,0])
    assert.deepEqual(pageHints([],[0,40]),[-1,0,0])
})
