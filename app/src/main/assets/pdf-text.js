// PDF pages keep their source indices in both modes. Only the text viewer
// needs PDF.js; opening the original never starts a worker or scans the book.
function median(values){
    const sorted=values.slice().sort((a,b)=>a-b)
    return sorted[sorted.length>>1]||1
}

export function pdfLines(items,width,height){
    const pieces=items.filter(p=>p.text.trim()&&p.h>0).sort((a,b)=>a.y-b.y||a.x-b.x)
    const size=median(pieces.map(p=>p.h)),rows=[]
    for(const piece of pieces){
        let row=rows.at(-1)
        if(!row||piece.y-row.y>size*.4)rows.push(row={y:piece.y,parts:[]})
        row.parts.push(piece)
    }
    const lines=[]
    let gridRows=0
    for(const row of rows){
        const start=lines.length
        let line
        for(const p of row.parts.sort((a,b)=>a.x-b.x)){
            const gap=line?p.x-line.end:Infinity
            if(!line||gap>size*1.35){
                line={...p,end:p.x+p.w}
                lines.push(line)
            }else{
                if(p.text===line.text&&Math.abs(p.x-line.x)<1)continue
                line.text+=(gap>size*.14?' ':'')+p.text
                line.end=Math.max(line.end,p.x+p.w)
                line.h=Math.max(line.h,p.h)
            }
        }
        if(lines.length-start>=3)gridRows++
    }
    for(const line of lines){
        line.text=line.text.replace(/\s+/g,' ').trim()
        line.edge=line.y<height*.1||line.y>height*.9
    }
    return {lines,size,width,table:gridRows>=4&&gridRows>rows.length*.55}
}

const headerKey=line=>line.text.toLowerCase().replace(/\d+/g,'#')
export function pdfParagraphs({lines,size,width},neighbors=[]){
    const repeated=new Set(neighbors.flatMap(page=>page.lines.filter(l=>l.edge).map(headerKey)))
    const body=lines.filter(l=>!l.edge||l.text.length>110||
        !/^[-–—\s]*\d{1,5}[-–—\s]*$/.test(l.text)&&!repeated.has(headerKey(l)))
    // Find a persistent vertical gutter. A title spanning the gutter splits
    // columns into bands, so it is read before the text beneath it.
    let split=0,best=0
    for(let i=35;i<=65;i++){
        const x=width*i/100
        let left=0,right=0,cross=0
        for(const line of body){
            if(line.end<=x-size*.3)left++
            else if(line.x>=x+size*.3)right++
            else cross++
        }
        const score=Math.min(left,right)-cross
        if(Math.min(left,right)>=3&&score>best){best=score;split=x}
    }
    const result=[]
    function column(lines){
        if(!lines.length)return
        const margin=median(lines.map(l=>l.x)),right=median(lines.map(l=>l.end))
        let prev
        for(const line of lines){
            const join=prev&&/[\p{L}][\u00ad-]$/u.test(prev.text)&&/^\p{Ll}/u.test(line.text)&&line.y-prev.y<size*1.65
            const newBlock=!prev||line.y-prev.y>size*1.65||Math.abs(line.h-prev.h)>size*.22||
                line.x>margin+size||prev.end<right-size*1.6||/^[•▪●]/.test(line.text)
            if(join)result[result.length-1]=result.at(-1).slice(0,-1)+line.text
            else if(newBlock)result.push(line.text)
            else result[result.length-1]+=' '+line.text
            prev=line
        }
    }
    if(!split)column(body)
    else{
        let left=[],right=[]
        for(const l of body){
            if(l.end<=split)left.push(l)
            else if(l.x>=split)right.push(l)
            else{column(left);column(right);column([l]);left=[];right=[]}
        }
        column(left);column(right)
    }
    return result
}

export async function openPdfText(pdf){
    const {getDocument,GlobalWorkerOptions,PDFDataRangeTransport}=await import('./vendor/pdfjs/pdf.js')
    GlobalWorkerOptions.workerSrc=new URL('./vendor/pdfjs/pdf.worker.js',import.meta.url).href
    const block=128*1024
    const range=new PDFDataRangeTransport(pdf.length,await pdf.chunk(0,Math.min(block,pdf.length)),true)
    range.requestDataRange=async(start,end)=>{
        try{
            const data=new Uint8Array(end-start)
            for(let at=start;at<end;at+=block)
                data.set(await pdf.chunk(at,Math.min(block,end-at)),at-start)
            range.onDataRange(start,data)
        }catch(error){console.warn(error);void task.destroy()}
    }
    const task=getDocument({range,length:pdf.length,rangeChunkSize:block,disableStream:true,disableAutoFetch:true,
        disableFontFace:true,useSystemFonts:true,useWorkerFetch:false,useWasm:false,isEvalSupported:false})
    // The original renderer owns document access. Never leave a second password prompt pending.
    task.onPassword=()=>{void task.destroy()}
    const doc=await task.promise
    if(doc.numPages!==pdf.count){await task.destroy();throw Error('PDF page count mismatch')}
    const cache=new Map()
    async function read(index){
        const page=await doc.getPage(index+1)
        try{
            const viewport=page.getViewport({scale:1}),items=[]
            const {items:parts}=await page.getTextContent()
            for(const p of parts){
                if(!p.str)continue
                const [x,y]=viewport.convertToViewportPoint(p.transform[4],p.transform[5])
                items.push({x,y,w:p.width,h:p.height||Math.hypot(p.transform[2],p.transform[3]),text:p.str})
            }
            return pdfLines(items,viewport.width,viewport.height)
        }finally{page.cleanup()}
    }
    function page(index){
        if(!cache.has(index)){
            if(cache.size>=12)cache.delete(cache.keys().next().value)
            cache.set(index,read(index).catch(error=>{console.warn(error);cache.delete(index);return null}))
        }
        return cache.get(index)
    }
    async function paragraphs(index){
        const current=await page(index)
        if(current?.table||!current?.lines.length)return []
        const neighbors=await Promise.all([index-1,index+1].filter(i=>i>=0&&i<pdf.count).map(page))
        return pdfParagraphs(current,neighbors.filter(Boolean))
    }
    async function content(index,illustrations){
        const lines=await paragraphs(index)
        const doc=document.implementation.createHTMLDocument('')
        for(const line of lines){
            const p=doc.createElement('p')
            p.textContent=line
            doc.body.append(p)
        }
        if(!lines.length&&illustrations){
            // Preserve scans and dense tables visually, without decoding images for speech.
            const image=doc.createElement('img')
            image.src=new URL(pdf.load(index),location.href).href
            image.alt=''
            doc.body.append(image)
        }
        return doc
    }
    function section(_,index){
        let url
        return {id:index,size:6000,createDocument:()=>content(index,false),async load(){
            if(url)return url
            const {body}=await content(index,true)
            const html='<!doctype html><meta charset="utf-8">'+body.outerHTML
            return url??=URL.createObjectURL(new Blob([html],{type:'text/html'}))
        },unload(){if(url)URL.revokeObjectURL(url);url=null}}
    }
    function createBook(){
        const sections=Array.from({length:pdf.count},section)
        return {sections,metadata:{},splitTOCHref:()=>[],getTOCFragment:()=>null,
            destroy(){for(const section of sections)section.unload()}}
    }
    return {createBook,paragraphs,close(){
        return task.destroy().catch(error=>console.warn(error))
    }}
}
