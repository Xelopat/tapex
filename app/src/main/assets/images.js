import {t} from './i18n.js'
const imageType=name=>({jpg:'jpeg',jpeg:'jpeg',png:'png',webp:'webp',gif:'gif',avif:'avif',bmp:'bmp'}[name.split('.').pop().toLowerCase()])
const byName=new Intl.Collator(undefined,{numeric:true}).compare

async function comicBook(entries){
    const images=entries.filter(e=>imageType(e.name)&&!/(^|\/)(__MACOSX\/|\._)/i.test(e.name))
        .sort((a,b)=>byName(a.name,b.name))
    const info=entries.find(e=>/(^|\/)ComicInfo\.xml$/i.test(e.name))
    let manga='',series=''
    if(info&&info.size<1024*1024)try{
        const doc=new DOMParser().parseFromString(await (await info.load()).text(),'application/xml')
        manga=doc.querySelector('Manga')?.textContent?.trim().toLowerCase()||''
        series=doc.querySelector('Series')?.textContent?.trim()||''
    }catch{} // Optional metadata must not prevent reading the pictures.
    return {comic:true,manga,series,count:images.length,ratio:1.45,
        load:async index=>URL.createObjectURL(await images[index].load())}
}

export async function imageBook(file,type,entry) {
    if(type==='pdf'){
        const query=entry?'?entry='+encodeURIComponent(entry):''
        const response=await fetch('/pdf/meta'+query)
        if(!response.ok)throw Error(t('open_pdf_failed'))
        const {count,ratio,length}=await response.json()
        return {count,ratio,length,load:index=>'/pdf/page/'+index+query,
            async chunk(start,size){
                const url='/pdf/chunk'+query+(query?'&':'?')+'start='+start+'&size='+size
                const response=await fetch(url)
                if(!response.ok)throw Error(t('open_pdf_failed'))
                const bytes=new Uint8Array(await response.arrayBuffer())
                if(bytes.length!==size)throw Error(t('open_pdf_failed'))
                return bytes
            }}
    }
    if(type==='djvu'||type==='djv'){
        const {default:DjVuDocument}=await import('./vendor/djvu/DjVuDocument.js')
        const doc=new DjVuDocument(await file.arrayBuffer())
        return {count:doc.getPagesQuantity(),ratio:1.42,load:async index=>{
            const page=await doc.getPage(index+1), data=page.getImageData()
            const canvas=document.createElement('canvas');canvas.width=data.width;canvas.height=data.height
            canvas.getContext('2d').putImageData(data,0,0)
            return URL.createObjectURL(await new Promise((ok,fail)=>canvas.toBlob(blob=>blob?ok(blob):fail(Error(t('read_page_failed'))))))
        }}
    }
    if(type==='cbz'){
        const {ZipReader,BlobReader,BlobWriter,configure}=await import('./vendor/fol/vendor/zip.js')
        configure({useWebWorkers:false})
        const reader=new ZipReader(new BlobReader(file))
        return comicBook((await reader.getEntries()).filter(e=>!e.directory).map(e=>({
            name:e.filename,size:e.uncompressedSize,load:()=>e.getData(new BlobWriter('image/'+imageType(e.filename)))
        })))
    }
    if(type==='cbr'){
        return comicBook(await readRar(file))
    }
    throw Error(t('unknown_page_format'))
}

export async function readRar(file){
        const bytes=await file.arrayBuffer()
        if(new Uint8Array(bytes)[6]===1)throw Error(t('rar5_unsupported'))
        // Android WebView can serve the worker entry but fail to intercept its module imports.
        const worker=new Worker('./rar-bundle.js'), channel=new MessageChannel(), entries=[]
        const done=new Promise((resolve,reject)=>{
            const timeout=setTimeout(()=>reject(Error(t('cbr_timeout'))),30000)
            const finish=(callback,value)=>{clearTimeout(timeout);callback(value)}
            let started=false
            worker.onerror=()=>finish(reject,Error(t(started?'cbr_damaged':'cbr_start_failed')))
            channel.port1.onmessage=({data})=>{
                if(data.type==='start')started=true
                if(data.type==='finish')finish(resolve)
                if(data.type==='error')finish(reject,Error(t('cbr_extract_failed')))
                if(data.type==='extract'){
                    const {filename,fileData}=data.unarchivedFile
                    const image=imageType(filename),blob=new File([fileData],filename,{type:image?'image/'+image:''})
                    entries.push({name:filename.replaceAll('\\','/'),size:blob.size,load:()=>blob})
                }
            }
        })
        worker.postMessage(channel.port2,[channel.port2])
        channel.port1.postMessage({file:bytes},[bytes])
        try{await done}finally{worker.terminate();channel.port1.close()}
        return entries
}
