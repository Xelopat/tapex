import {t} from './i18n.js'
import {FlowMeasure,FlowPages,lineLayout,locateLinePage,measureHints} from './flow-pages.js'
import {countReadingWords} from './reading-pace.js'
export class PageNumbers {
    constructor(sections, fixed, words) {
        this.counts = sections.map(section => section.linear === 'no' && !fixed ? 0 : fixed ? 1 : null)
        this.words = fixed ? null : words ?? this.counts.slice()
    }
    update(index, count) {
        if (this.counts[index] !== 0 && Number.isInteger(count) && count > 0) this.counts[index] = count
    }
    prefix(index) {
        let sum = 0
        for (let i = 0; i < index; i++) {
            if (this.counts[i] == null) return null
            sum += this.counts[i]
        }
        return sum
    }
    get total() { return this.flow?.total ?? (this.joinSections ? null : this.prefix(this.counts.length)) }
    get totalWords() {
        return this.words?.every(Number.isFinite) ? this.words.reduce((sum, count) => sum + count, 0) : null
    }
    wordsAt(index, fraction) {
        if (!this.words || !Number.isFinite(this.words[index]) || !Number.isFinite(fraction)) return null
        let sum = 0
        for (let i = 0; i < index; i++) {
            if (this.words[i] == null) return null
            sum += this.words[i]
        }
        return sum + this.words[index] * Math.max(0, Math.min(1, fraction))
    }
    number(index, local) {
        if(this.flow)return this.counts[index]?Math.min(this.flow.total,this.flow.base(index)+local+1):null
        if(this.joinSections)return null
        const before = this.prefix(index)
        return before == null || !this.counts[index] ? null : before + Math.min(local, this.counts[index] - 1) + 1
    }
    locate(number) {
        if(this.flow){
            const target=this.flow.locate(number)
            return target&&{...target,count:this.counts[target.index]}
        }
        if(this.joinSections)return null
        if (!Number.isInteger(number) || number < 1) return null
        let left = number - 1
        for (const [index, count] of this.counts.entries()) {
            if (count == null) return null
            if (left < count) return { index, local: left, count }
            left -= count
        }
        return null
    }
}

// Bump the storage key when the renderer changes how text occupies a page.
const layoutCacheKey='page-layouts-v1'
const maxLayoutCacheSize=256*1024
const maxLayouts=12

function storedLayouts(){
    try {
        const layouts=JSON.parse(localStorage.getItem(layoutCacheKey))
        return Array.isArray(layouts)?layouts:[]
    }catch{return []}
}

function validLayout(entry,numbers,scroll){
    if(!entry||!Array.isArray(entry.counts)||!Array.isArray(entry.words)||!Array.isArray(entry.marks))return false
    const length=numbers.counts.length
    if(entry.counts.length!==length||entry.words.length!==length)return false
    if(scroll&&(!Array.isArray(entry.heights)||entry.heights.length!==length))return false
    for(let i=0;i<length;i++){
        const count=entry.counts[i],words=entry.words[i]
        if(!Number.isSafeInteger(count)||!Number.isSafeInteger(words)||words<0)return false
        if(numbers.counts[i]===0?count!==0:count<1)return false
        if(scroll&&count>0&&(!Number.isFinite(entry.heights[i])||entry.heights[i]<=0))return false
    }
    return entry.marks.every(mark=>Array.isArray(mark)&&Number.isInteger(mark[0])&&mark[0]>=0&&mark[0]<length&&
        Array.isArray(mark[1])&&mark[1].every(page=>(scroll?Number.isFinite(page):Number.isSafeInteger(page))&&page>=0))
}

export function readPageLayout(key,numbers,scroll){
    if(!key)return null
    const entry=storedLayouts().find(layout=>layout?.key===key)
    if(!validLayout(entry,numbers,scroll))return null
    if(numbers.joinSections){
        const cuts=entry.cuts
        if(!Array.isArray(cuts)||cuts.length<2||cuts[0]!==0||
            !cuts.every((y,i)=>Number.isSafeInteger(y)&&(!i||y>cuts[i-1]))||
            cuts.at(-1)!==entry.heights.reduce((sum,h)=>sum+(h??0),0))return null
        numbers.flow=new FlowPages(entry.heights,cuts)
    }
    numbers.counts=entry.counts
    numbers.words=entry.words
    if(Array.isArray(entry.hints))numbers.hints=entry.hints
    return entry
}

export function savePageLayout(key,numbers,heights,chapterPages){
    if(!key)return
    const entry={key,counts:numbers.counts,words:numbers.words,heights,hints:numbers.hints,marks:[...chapterPages],cuts:numbers.flow?.cuts}
    if(!validLayout(entry,numbers,!!heights))return
    const layouts=[entry,...storedLayouts().filter(layout=>layout?.key!==key)].slice(0,maxLayouts)
    try{
        for(let length=layouts.length;length>0;length--){
            const data=JSON.stringify(layouts.slice(0,length))
            if(data.length<=maxLayoutCacheSize){
                localStorage.setItem(layoutCacheKey,data)
                return
            }
        }
    }catch{}
}

const maxTextWidth = 780

// Use the same line length for the visible page, page turns and background pagination.
export function textColumnLimit(shortSide,font,fixed=false){
    if(fixed||shortSide<600)return maxTextWidth
    return Math.min(maxTextWidth,Math.max(560,Math.round(font*36)))
}

export function configurePaginator(renderer, style, width, insets) {
    renderer.setAttribute('margin', Math.max(0,insets.block-4)+'px')
    renderer.style.setProperty('--readex-page-bottom-margin',Math.max(0,insets.block-9)+'px')
    renderer.setAttribute('gap', (100*insets.inline/Math.max(160,width))+'%')
    renderer.setAttribute('max-column-count', '1')
    renderer.setStyles(style)
}

const nextFrame = () => new Promise(resolve => requestAnimationFrame(resolve))
// Android can suspend iframe loads and rendering while speech keeps running.
// Only charge the layout watchdog for time the WebView can actually render.
export const layoutTimeout = (promise, ms, page = document) => {
    let timer
    const arm = () => {
        clearTimeout(timer)
        if (!page.hidden) timer = setTimeout(expire, ms)
    }
    let expire
    return Promise.race([promise, new Promise((_, reject) => {
        expire = () => reject(new Error(t('pagination_failed')))
        page.addEventListener('visibilitychange', arm)
        arm()
    })]).finally(() => {
        clearTimeout(timer)
        page.removeEventListener('visibilitychange', arm)
    })
}

export async function measurePages({ numbers, createBook, style, width, height, insets, prepare, changed, signal,
        sectionHeights, chapterTargets=new Map(), flowPages=false }) {
    const host = document.createElement('div')
    host.className = 'measurement'
    host.inert = true
    host.setAttribute('aria-hidden', 'true')
    const pageWidth=Math.min(maxTextWidth,width)
    Object.assign(host.style, { width: pageWidth + 'px', height: height + 'px' })
    document.body.append(host)
    let book, renderer
    let stable=true
    try {
        book = await createBook()
        if (signal.aborted) return
        if (insets) {
            await import('./vendor/fol/paginator.js')
            if (signal.aborted) return
            renderer = document.createElement('foliate-paginator')
            renderer.open(book)
            configurePaginator(renderer,style,pageWidth,insets)
            renderer.addEventListener('load',({detail})=>prepare(detail.doc,detail.index))
            host.append(renderer)
        }
        const joined=numbers.joinSections?new FlowMeasure(height):null
        for (const index of numbers.counts.keys()) {
            if (signal.aborted) break
            const targets = chapterTargets.get(index) ?? []
            const needsCount = numbers.counts[index] == null
            const needsWords = numbers.words != null && numbers.words[index] == null
            const needsHeight=sectionHeights!=null&&sectionHeights[index]==null
            if (numbers.counts[index] === 0 || !joined && !needsWords && !needsCount && !needsHeight &&
                !targets.some(a => typeof a === 'function')) continue
            const measured=renderer?await measurePaginatedChapter(renderer,index,targets,needsWords):
                await measureScrollChapter(host,book.sections[index],style,width,height,prepare,targets,needsWords,flowPages,joined)
            if (signal.aborted) break
            const {sectionHeight,chapterPages}=measured
            stable&&=measured.stable
            if (needsCount) numbers.update(index, measured.count??Math.max(1, Math.ceil(sectionHeight / height)))
            if (needsWords) numbers.words[index] = measured.words
            if(needsHeight||joined)sectionHeights[index]=sectionHeight
            if(measured.hints)(numbers.hints??=[])[index]=measured.hints
            changed(index, needsCount||joined ? sectionHeight : undefined, chapterPages)
        }
        if(joined&&!signal.aborted)numbers.flow=joined.finish(sectionHeights)
        return stable&&!signal.aborted
    } finally {
        renderer?.destroy()
        host.remove()
        book?.destroy?.()
    }
}

async function measurePaginatedChapter(renderer,index,targets,needsWords){
    await layoutTimeout(renderer.goTo({index}),8000)
    const content=renderer.getContents()[0]
    if(content?.index!==index)throw Error(t('section_unavailable'))
    await layoutTimeout(content.doc.fonts.ready,1500).catch(()=>{})
    await nextFrame()
    const count=renderer.textPages
    if(!count)throw Error(t('empty_section'))
    const chapterPages=measureChapterAnchors(targets,content.doc,anchor=>renderer.pageForAnchor(anchor))
    const body=content.doc.body
    return {count,chapterPages,stable:layoutSettled(content.doc),
        words:needsWords&&body?countReadingWords(body.innerText||body.textContent||''):0}
}
function layoutSettled(doc){return doc.fonts.status==='loaded'&&Array.from(doc.images).every(image=>image.complete)}
function measureChapterAnchors(targets, doc, locate) {
    return targets.flatMap(resolve=>{
        if(typeof resolve!=='function')return [0]
        try{
            const page=locate(resolve(doc))
            return Number.isFinite(page)?[page]:[]
        }catch{return []}
    })
}

async function measureScrollChapter(host, section, style, width, height, prepare, targets, needsWords, flowPages,joined) {
    const frame = document.createElement('iframe')
    frame.setAttribute('sandbox', 'allow-same-origin')
    Object.assign(frame.style, { width: Math.min(maxTextWidth,width) + 'px', height: '1px', border: '0' })
    const src = await section.load()
    try {
        const loaded = new Promise(resolve => frame.addEventListener('load', resolve, { once: true }))
        frame.src = src
        host.append(frame)
        await layoutTimeout(loaded, 8000)
        const doc = frame.contentDocument
        if (!doc?.body) throw Error(t('section_unavailable'))
        prepare(doc)
        const css = doc.createElement('style')
        css.textContent = style
        doc.head?.append(css)
        await layoutTimeout(doc.fonts.ready, 1500).catch(() => {})
        await nextFrame()
        const measuredHeight = Math.max(60, doc.body.getBoundingClientRect().height)
        const sectionHeight=joined?Math.ceil(measuredHeight):measuredHeight
        const layout=flowPages?lineLayout(doc,sectionHeight,height):null
        const cuts=joined?joined.append(layout.lines,sectionHeight):layout?.cuts
        const chapterPages = measureChapterAnchors(targets, doc, anchor=>{
            const top=typeof anchor==='number'?anchor*sectionHeight:anchor?.getBoundingClientRect?.().top
            if(!Number.isFinite(top))return null
            if(joined)return Math.max(0,top)
            return cuts?locateLinePage(cuts,top):Math.max(0,top)/height
        })
        const body=doc.body
        return {sectionHeight,count:layout?layout.cuts.length-1:undefined,hints:cuts?measureHints(doc,cuts):undefined,
            chapterPages,stable:layoutSettled(doc),
            words:needsWords?countReadingWords(body.innerText||body.textContent||''):0}
    } finally {
        frame.remove()
        section.unload?.()
    }
}
