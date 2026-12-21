// Measure line breaks in the scrolling FB2 document once per layout.
export function cutsForLines(lines,height,screen,start=0){
    const cuts=[start]
    if(!(screen>0)||!(height>0))return [0,Math.max(1,height||0)]
    let last=0
    for(const {top,bottom} of lines){
        if(bottom<=last||bottom<=top)continue
        const limit=cuts.at(-1)+screen
        if(bottom>limit&&top>=last-.5){
            // Keep a tall illustration together if it fits. If it is taller
            // than the viewport, every part must still be reachable.
            const cut=Math.min(limit,Math.floor(top),Math.max(Math.floor((last+top)/2),Math.ceil(bottom-screen)))
            if(last&&cut>cuts.at(-1)+1)cuts.push(cut)
            else if(!last&&start<0&&limit>=0)cuts.push(Math.min(limit,Math.floor(top)))
            while(bottom>cuts.at(-1)+screen)cuts.push(cuts.at(-1)+screen)
        }
        last=bottom
    }
    if(height>cuts.at(-1))cuts.push(height)
    return cuts
}

// Keep one book-wide list of page starts. A section can begin halfway down
// a page and need no new page of its own. Only the current section's line
// boxes are needed during measurement.
export class FlowPages {
    constructor(heights,cuts){
        this.cuts=cuts
        this.origins=[]
        this.order=[]
        let top=0
        heights.forEach((height,index)=>{
            if(!height)return
            this.order.push(index)
            this.origins[index]=top
            top+=height
        })
    }
    get total(){return this.cuts.length-1}
    pageAt(index,y){
        return locateLinePage(this.cuts,this.origins[index]+y)
    }
    base(index){return Math.floor(this.pageAt(index,0))}
    localAt(index,y){return this.pageAt(index,y)-this.base(index)}
    locate(number){
        if(!Number.isInteger(number)||number<1||number>this.total)return null
        const top=this.cuts[number-1]
        let lo=0,hi=this.order.length
        while(lo+1<hi){
            const mid=(lo+hi)>>1
            if(this.origins[this.order[mid]]<=top)lo=mid
            else hi=mid
        }
        const index=this.order[lo]
        return {index,local:number-1-this.base(index),y:top-this.origins[index]}
    }
}

export class FlowMeasure {
    constructor(screen){
        this.screen=screen
        this.height=0
        this.cuts=[0]
    }
    append(lines,height){
        const start=this.cuts.at(-1)-this.height
        const local=cutsForLines(lines,height,this.screen,start)
        // The section end is provisional until the next section is measured.
        for(let i=1;i<local.length-1;i++)this.cuts.push(this.height+local[i])
        this.height+=height
        if(start<0&&local[1]===0)local.shift()
        return local
    }
    finish(heights){
        return new FlowPages(heights,[...this.cuts,this.height])
    }
}

export function lineLayout(doc,height,screen){
    const lines=[]
    const add=rect=>{
        if(!rect.height||!rect.width)return
        const prev=lines.at(-1)
        if(prev&&prev.bottom>rect.top+.5){
            prev.top=Math.min(prev.top,rect.top)
            prev.bottom=Math.max(prev.bottom,rect.bottom)
        }else lines.push({top:rect.top,bottom:rect.bottom})
    }
    const range=doc.createRange()
    const walk=doc.createTreeWalker(doc.body,NodeFilter.SHOW_TEXT|NodeFilter.SHOW_ELEMENT)
    for(let node=walk.nextNode();node;node=walk.nextNode()){
        if(node.nodeType===3){
            if(!node.data.trim())continue
            range.selectNodeContents(node)
            for(const rect of range.getClientRects())add(rect)
        }else if(node.localName==='img')add(node.getBoundingClientRect())
    }
    return {cuts:cutsForLines(lines,height,screen),lines,height,screen}
}

// Used only when neither a saved scroll position nor a CFI resolved.
// Column mode stored a fraction of page indices, so 1 means the start
// of the final page, not the top of the following section.
export function restoredFlowTop(target,height,cuts){
    const offset=Math.max(0,Math.min(1,target.offset??0))
    if(target.layout==='pages'&&cuts?.length>=2)
        return cuts[Math.round(offset*(cuts.length-2))]
    return offset*height
}

export function locateLinePage(cuts,y){
    let lo=0,hi=cuts.length-1
    while(lo+1<hi){
        const mid=(lo+hi)>>1
        if(cuts[mid]<=y+.5)lo=mid
        else hi=mid
    }
    return lo+Math.max(0,Math.min(.99999,(y-cuts[lo])/Math.max(1,cuts[hi]-cuts[lo])))
}

// Put a page edge in the gap between adjacent lines. At the end of a
// manually scrolled viewport the partially visible line belongs to the
// next page. In reverse it belongs to the previous one.
export function flowBreak(lines,y,forward){
    let lo=0,hi=lines.length
    while(lo<hi){
        const mid=(lo+hi)>>1
        if(forward?lines[mid].bottom<=y:lines[mid].top<y)lo=mid+1
        else hi=mid
    }
    const before=lines[lo-1]?.bottom,after=lines[lo]?.top
    if(before==null)return forward&&after!=null?Math.min(y,Math.floor(after)):y
    if(after==null)return !forward?Math.max(y,Math.ceil(before)):y
    const cut=Math.floor((before+after)/2)
    if(Math.abs(cut-y)>100&&before<=y&&y<=after)return y
    return forward?Math.min(y,cut):Math.max(y,cut)
}

// A WebView scroll offset is rounded to a physical pixel. Prefer the
// measured boundary to repeatedly rounding line gaps on each turn.
export function alignedEdge(cuts,y,direction){
    const page=Math.floor(locateLinePage(cuts,y))
    if(Math.abs(cuts[page]-y)>.5)return
    if(direction>0&&page+1<cuts.length-1)return cuts[page+1]
    if(direction<0&&page>0)return cuts[page-1]
}

// Keep only paragraph indices and geometry in the layout cache. Text stays
// in the book. A paragraph spanning two screens has two different offsets.
const blockSelector='p,h1,h2,h3,h4,h5,h6'
export function pageHints(blocks,cuts){
    const hints=[]
    let index=0,rect=blocks[0]?.getBoundingClientRect()
    for(let page=0;page<cuts.length-1;page++){
        const top=cuts[page],end=cuts[page+1]
        while(rect&&rect.bottom<=top)rect=blocks[++index]?.getBoundingClientRect()
        if(!rect||rect.top>=end)hints.push(-1,0,0)
        else hints.push(index,Math.round((rect.top-top)*10),Math.ceil(end-top))
    }
    return hints
}
export function measureHints(doc,cuts){
    return pageHints(doc.querySelectorAll(blockSelector),cuts)
}

function sheetFrame(sheet,first){
    let frame=sheet.querySelector('iframe.flow-sheet')
    if(!frame){
        frame=document.createElement('iframe')
        frame.className='flow-sheet'
        frame.setAttribute('sandbox','allow-same-origin')
        frame.setAttribute('scrolling','no')
        frame.style='display:block;width:100%;height:100%;border:0;max-width:var(--text-column,780px);margin:auto'
        sheet.replaceChildren(frame)
    }
    const copy=frame.contentDocument
    if(!copy?.body)return null
    if(frame.source?.deref()!==first){
        frame.source=new WeakRef(first)
        copy.head.replaceChildren(...Array.from(first.head.querySelectorAll('style,link[rel="stylesheet"]'),
            node=>copy.importNode(node,true)))
        copy.documentElement.lang=first.documentElement.lang
        copy.documentElement.style.overflow='hidden'
    }
    return frame
}

// Parse at most one detached volume per change of section. Only a screen
// of prose gets laid out. Do not mount a novel in the live scroller on drag.
export function drawSeekPage(sheet,source,cache,section,hints,page,blockPadding){
    const start=hints?.[page*3],dy=hints?.[page*3+1],height=hints?.[page*3+2]
    if(!Number.isSafeInteger(start)||start<0||!Number.isFinite(dy)||!(height>0))return false
    if(cache.section!==section){
        cache.blocks=section.createDocument().querySelectorAll(blockSelector)
        cache.section=section
    }
    if(!cache.blocks[start])return false
    const frame=sheetFrame(sheet,source)
    if(!frame)return false
    const copy=frame.contentDocument,wrapper=copy.createElement('section')
    wrapper.style.cssText='display:flow-root;transform:translateY('+(dy/10-blockPadding)+'px)'
    const next=hints[page*3+3]
    const end=next>=start?next+1:start+48
    for(let i=start;i<end&&i<cache.blocks.length&&i<start+96;i++)
        wrapper.append(copy.importNode(cache.blocks[i],true))
    copy.body.replaceChildren(wrapper)
    frame.style.clipPath='inset(0 0 max(0px, 100% - '+height+'px) 0)'
    return true
}

// Only the neighbouring screen is copied into the inert swipe layer.
// The live document, selection and anchors stay in place until release.
export function drawFlowSheet(sheet,parts,height,clip){
    if(!parts.length)return false
    const frame=sheetFrame(sheet,parts[0].doc)
    if(!frame)return false
    const copy=frame.contentDocument
    const fragment=copy.createDocumentFragment()
    for(const {doc,offset} of parts){
        const visit=parent=>{
            const children=parent.children
            let low=0,high=children.length
            while(low<high){
                const mid=(low+high)>>1
                if(children[mid].getBoundingClientRect().bottom+offset<0)low=mid+1
                else high=mid
            }
            for(let i=low;i<children.length;i++){
                const node=children[i],rect=node.getBoundingClientRect()
                if(rect.top+offset>=height)break
                if(node.localName==='section'&&node.childElementCount){visit(node);continue}
                if(!rect.width||!rect.height)continue
                const block=copy.importNode(node,true)
                block.style.cssText+=';position:absolute!important;margin:0!important;left:'+rect.left+
                    'px!important;top:'+(rect.top+offset)+'px!important;width:'+rect.width+'px!important'
                fragment.append(block)
            }
        }
        visit(doc.body)
    }
    frame.style.clipPath=clip
    copy.body.replaceChildren(fragment)
    return true
}
