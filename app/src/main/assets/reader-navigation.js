// Fractions of the entire reading viewport, measured from the active edge.
export function tapPageDirection(x,scheme,rtl=false,leftWidth=.32,rightWidth=leftWidth,next=.24,previous=.18){
    if(scheme==='left'||scheme==='right'){
        const edge=scheme==='left'?x:1-x
        if(edge<next)return 1
        if(edge<next+previous)return -1
        return 0
    }
    const direction=x<leftWidth?-1:x>1-rightWidth?1:0
    return rtl?-direction:direction
}

export function visibleLineAnchor(doc,top,bottom,direction){
    if(!doc?.body||typeof doc.caretRangeFromPoint!=='function')return null
    const width=doc.documentElement.clientWidth
    const xs=[.07,.18,.35,.5,.65,.82,.93].map(x=>x*width)
    const depth=Math.min(bottom-top,160)
    for(let step=1;step<depth;step+=3){
        const y=direction>0?bottom-step:top+step
        for(const x of xs){
            const caret=doc.caretRangeFromPoint(x,y),node=caret?.startContainer
            if(node?.nodeType!==3||!node.data.trim())continue
            const offset=Math.min(caret.startOffset,node.length-1)
            const letter=doc.createRange()
            letter.setStart(node,offset)
            letter.setEnd(node,offset+1)
            const rect=letter.getBoundingClientRect()
            // Allow rounding of the chapter offset, but never count a clipped
            // line as read just because most of its height is visible.
            const tolerance=.5
            if(rect.width&&rect.top>=top-tolerance&&rect.bottom<=bottom+tolerance&&y>=rect.top&&y<rect.bottom){
                letter.collapse(true)
                return letter
            }
        }
    }
    return null
}

// The edge line belongs to the page being left. For a forward turn, put
// it at the bottom and advance. For a backward turn, put it at the top
// and go back. A partially visible line thus stays on the destination.
export async function turnPastVisibleLine(renderer,anchor,boundary){
    if(boundary.alignment==null){
        if(!await renderer.alignPageAt(anchor,-boundary.direction,true))return false
        // Cache before turning: the destination may be a different chapter.
        boundary.alignment=renderer.pageAlignment
    }else{
        if(boundary.alignment!==renderer.pageAlignment){
            renderer.setPageAlignment(boundary.alignment)
            renderer.render()
        }
        await renderer.scrollToAnchor(anchor)
    }
    if(boundary.direction>0)await renderer.next()
    else await renderer.prev()
    return true
}

export function fastScrollReturn(surface,snapshot,remember,{threshold=()=>2,now=()=>performance.now()}={}){
    const motionGap=260,fastWindow=620,minimumScreensPerSecond=1.65
    let origin
    return {
        input(){
            const time=now()
            if(!origin||time-origin.last>motionGap||!origin.saved&&time-origin.start>fastWindow){
                const place=snapshot()
                origin=place?{place,top:surface.scrollTop,start:time,last:time,saved:false}:null
            }
            if(origin)origin.last=time
        },
        move(){
            if(!origin)return
            const time=now()
            if(time-origin.last>motionGap){origin=null;return}
            origin.last=time
            const elapsed=time-origin.start
            const distance=Math.abs(surface.scrollTop-origin.top)/surface.clientHeight
            if(!origin.saved&&surface.clientHeight>0&&elapsed<=fastWindow&&distance>=threshold()&&
                distance>=minimumScreensPerSecond*elapsed/1000){
                origin.saved=true
                remember(origin.place)
            }
        },
        reset(){origin=null},
    }
}

// A chapter link needs its surrounding text. Only isolate an explicitly
// marked note, including links to a nested anchor within that note.
export function noteContainer(marker){
    for(let node=marker;node?.getAttribute&&node!==node.ownerDocument?.body;node=node.parentElement){
        const type=node.getAttributeNS?.('http://www.idpf.org/2007/ops','type')??node.getAttribute('epub:type')
        if(/(?:^|\s)(?:footnote|endnote)(?:\s|$)/.test(type)
            ||/(?:^|\s)doc-(?:footnote|endnote)(?:\s|$)/.test(node.getAttribute('role')))return node
    }
    return null
}

// Use the original TOC order for ties (e.g. a part and its first chapter).
// Slider marks are rounded and can merge several headings into one.
export function currentChapter(links,index,distance){
    let current,section=-1,nearest=-Infinity
    if(!Number.isInteger(index))return
    for(const [href,target] of links){
        if(target.index>index||target.index<section)continue
        let delta=-Infinity
        if(target.index===index&&typeof target.anchor==='function'){
            try{delta=distance(target.anchor)}catch{continue}
            if(!Number.isFinite(delta)||delta>0)continue
        }
        if(target.index===section&&delta<nearest)continue
        current=href
        section=target.index
        nearest=delta
    }
    return current
}

export async function collectChapterTargets(book,links){
    const targets=new Map(),seen=new Set()
    async function collect(items){
        for(const {href,subitems} of items){
            if(href&&!seen.has(href)){
                seen.add(href)
                try{
                    const {index,anchor}=await book.resolveHref(href)??{}
                    if(Number.isInteger(index)&&book.sections[index]){
                        if(!targets.has(index))targets.set(index,[])
                        targets.get(index).push(anchor)
                        links?.set(href,{index,anchor})
                    }
                }catch{}
            }
            if(subitems?.length)await collect(subitems)
        }
    }
    await collect(book.toc??[])
    return targets
}

// Start-of-section marks need no DOM measurement. Older FB2 layouts may
// contain only nested marks, so keep those and fill in missing starts.
export function addChapterStarts(pages,targets,fixed=false){
    for(const [index,anchors] of targets){
        if(!fixed&&anchors.every(anchor=>typeof anchor==='function'))continue
        const local=pages.get(index)??[]
        if(!local.includes(0))pages.set(index,[0,...local])
    }
}

// These are the real TOC boundaries, including chapters too short to draw.
// Build them once per layout, without walking all earlier sections per mark.
export function chapterTimeline(numbers,chapterPages,heights=null,screenHeight=0){
    if(!numbers?.total||!chapterPages.size)return []
    const starts=[]
    let page=0,word=0
    for(const [index,count] of numbers.counts.entries()){
        if(!count)continue
        const words=numbers.words?.[index]
        const span=numbers.flow?heights[index]:
            heights?.[index]>0&&screenHeight>0?heights[index]/screenHeight:count
        const localPages=chapterPages.get(index)
        if(localPages)for(const local of [...new Set(localPages)].sort((a,b)=>a-b)){
            if(!Number.isFinite(local)||local<0||local>=(numbers.flow?span:count))continue
            starts.push({page:numbers.flow?numbers.flow.pageAt(index,local):page+local,word:word!=null&&words!=null?
                word+Math.round(words*Math.min(1,local/span)):null})
        }
        page+=count
        word=word!=null&&words!=null?word+words:null
    }
    return starts
}

export function chapterMarkRatios(starts,total,width){
    if(!(total>1)||!(width>0))return []
    const marks=[]
    for(const {page} of starts){
        const ratio=page/(total-1)
        if(ratio>(marks.at(-1)??0)&&ratio<1)marks.push(ratio)
    }
    return marks
}

// Each pair of neighbours shares a cut. Reduce both the gap and corner
// radii in proportion to the shorter segment, without shifting the cut.
export function chapterSegments(marks,width){
    const points=[0,...marks,1]
    const lengths=points.slice(1).map((end,i)=>end-points[i])
    const edges=points.map((_,i)=>{
        const shortest=Math.min(lengths[i-1]??Infinity,lengths[i]??Infinity)
        const scale=Math.min(1,shortest*width/10)
        return {gap:i===0||i===lengths.length?0:1.5*scale,radius:2*scale}
    })
    return lengths.map((length,i)=>({start:points[i],length,left:edges[i],right:edges[i+1]}))
}
