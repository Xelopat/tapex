import {normalizeOptions,readerCss} from './reader-appearance.js'
import {localizeDocument} from './i18n.js'

localizeDocument()
globalThis.applyReadingPreview=(options,limit=220)=>{
    const settings=normalizeOptions(options)
    document.getElementById('appearance').textContent=readerCss(settings,true,true)
    // Fit whole paragraphs, without an inner scroll area or cutting a line.
    const body=document.body
    const [sample,extra]=body.querySelectorAll('p')
    body.style.zoom=1
    extra.hidden=true
    const line=settings.font*settings.leading
    extra.hidden=sample.getBoundingClientRect().height>2.5*line
    let height=body.getBoundingClientRect().height
    if(height>limit){
        body.style.zoom=limit/height
        height=body.getBoundingClientRect().height
    }
    return Math.ceil(height)
}
document.fonts.addEventListener('loadingdone',()=>{location.href='/reading-preview-ready'})
let initial={}
try{initial=JSON.parse(decodeURIComponent(location.hash.slice(1)))}catch{}
globalThis.applyReadingPreview(initial)
location.href='/reading-preview-ready'
