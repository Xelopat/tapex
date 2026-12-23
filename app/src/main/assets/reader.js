import {bookmarkNeighbors,quoteUndoIndex} from './bookmark-navigation.js'
import {makeBook} from './vendor/fol/view.js'
import {makeDocument} from './documents.js'
import {imageBook} from './images.js'
import {pinch,detectMode,pageImages,drawRegion,pagePart,pageStep,imageGestures} from './image-layout.js'
import {fileType,archiveEntries,chmBook,fb3Book} from './containers.js'
import {PageNumbers,configurePaginator,measurePages,readPageLayout,savePageLayout,textColumnLimit} from './pagination.js'
import {createAutoReading,scrollMotion} from './auto-reading.js'
import {wordsBetween,ReadingPace,ActiveReadingTime,elapsedLabel,typicalReadingSpeed,readingSpeedSamples,readingPercentile,readingTimeLabel,readingDuration,chapterSeconds} from './reading-pace.js'
import {scrollGuard} from './scroll-guard.js'
import {bindPageSlider} from './page-slider.js'
import {flowBreak,lineLayout,locateLinePage,drawFlowSheet,drawSeekPage,measureHints,alignedEdge,restoredFlowTop} from './flow-pages.js'
import {bindPageSwipe} from './page-swipe.js'
import {adjacentPage,previewQueue,slidePage,coveredTurn} from './page-preview.js'
import {defaults,appearanceCatalog,normalizeOptions,layoutSettings,readerCss,backgroundStyle,darkTheme} from './reader-appearance.js'
import {searchBook,locateLibraryPhrase} from './reader-search.js'
import {tapPageDirection,visibleLineAnchor,turnPastVisibleLine,fastScrollReturn,noteContainer,currentChapter,collectChapterTargets,addChapterStarts,chapterTimeline,chapterMarkRatios,chapterSegments} from './reader-navigation.js'
import {bookmarkColor,bookmarkColors,defaultBookmarkColor,paintQuoteHighlights,quoteAtPoint} from './reader-highlights.js'
import {createPassageSelection,watchSelection,signedQuote,quoteParts,quoteDrafts} from './reader-selection.js'
import {connectImageViewer,prepareIllustrations,settleVisibleIllustrations} from './reader-images.js'
import {prepareSpeech,visibleSpeechStart,speechParagraph,speechRange,speechSample,highlightSpeech,createSpeechScroll,createSpeechFollow} from './reader-speech.js'
import {readPreparedBook,savePreparedBook} from './prepared-book.js'
import {continuations} from './reading-next.js'
import {readingCycles} from './reading-dates.js'
import {ReadingJournal} from './reading-journal.js'
import {connectCalendar} from './reading-calendar.js'
import {tagKey,tagsOf,tagText,parseTags,collectTags,tagged} from './note-tags.js'
import {saveNoteRemoval,firstOpen,noteOrder} from './cloud-sync.js'
import {readingBackupRevision,readLibraryNotes} from './reading-backup.js'
import {localizeDocument,locale,t} from './i18n.js'

localizeDocument()
const $=id=>document.getElementById(id)
const [encodedName,id,encodedTitle,encodedAuthor,resuming,encodedOptions,initialOrientation,initialInset,metadataEdited,
    encodedNextVolumes,wasRead,preparedKey,fileRevision,hasBookTitle,completedBefore,encodedQueued,initialNavInset,encodedSeries]=location.hash.slice(1).split('&')
const filename=decodeURIComponent(encodedName||'')
const titleFromLibrary=decodeURIComponent(encodedTitle||'')
const authorFromLibrary=decodeURIComponent(encodedAuthor||'')
const openingNote=JSON.parse(new URLSearchParams(location.search).get('note')??'null')
const nextVolumes=JSON.parse(decodeURIComponent(encodedNextVolumes||'%5B%5D'))
const next=continuations(nextVolumes,decodeURIComponent(encodedQueued||''))
const hasContinuation=next.actions.length>0
let readMarked=wasRead==='1'
let observeCycle
const type=fileType(filename)
const imageTypes=new Set('pdf djvu djv cbz cbr'.split(' '))
const docTypes=new Set('txt md htm html xhtml doc docx odt rtf'.split(' '))
const stored=(key,def)=>{try{return JSON.parse(localStorage.getItem(key))??def}catch{return def}}
const save=(key,value)=>localStorage.setItem(key,JSON.stringify(value))
const openedBackupRevision=localStorage.getItem(readingBackupRevision)
let reloadingReadingBackup=false
const hasRestoredReadingBackup=()=>reloadingReadingBackup||localStorage.getItem(readingBackupRevision)!==openedBackupRevision
globalThis.prepareReadingBackupReload=()=>{reloadingReadingBackup=true}
function launchOptions(){
    try{return JSON.parse(decodeURIComponent(encodedOptions||''))}catch{return {}}
}
const settings=normalizeOptions({...stored('settings',{}),...launchOptions()})
const percentLabel=new Intl.NumberFormat(locale,{style:'percent'})
let key='position:'+id
let book, createBook, fixed, controller, rendering=false, renderQueued=false, position=stored(key,{index:0,offset:0})
let pdfOriginal,pdfText,pdfBusy=false,pdfNoticeTimer
let finishSwipe
let flowPages=false
let inPages=position.layout==='pages', scrollAfterLayout=null
let lastSave=0,saveTimer
let numbers, measurement, located, measuringFailed=false
let bookRevision=fileRevision
let restoredPageLayout=false
let stageSize='', resizeTimer
let pace,paceLayout,paceKey,paceScrollTimer,lastInput=-Infinity,scrollInputAt=-Infinity,foreground=true
let waitForReadingMove=resuming==='1'
const journal=new ReadingJournal(localStorage)
connectCalendar(journal,showDialog)
const speedKey='reading-speed-v1'
let bookSpeedKey=speedKey+':'+id
let readingSpeeds=readingSpeedSamples(stored(speedKey,[]))
let bookReadingSpeeds=[],sectionWords,elapsed,elapsedStorageKey,elapsedTimer,speechActive=false
function readingActive(){
    return !!controller&&foreground&&!document.hidden&&!speechActive&&!rendering&&!navigationPending&&!sliderPreview&&
        document.body.classList.contains('reading')&&!document.querySelector('dialog[open]')&&!passageSelection.isActive()
}
function syncElapsed(input=false,flush=false){
    if(!elapsed||hasRestoredReadingBackup())return
    const active=readingActive()
    const value=elapsed.update(performance.now(),active,input||autoReading.active)
    if(active&&!elapsedTimer)elapsedTimer=setInterval(()=>syncElapsed(false,true),15000)
    if(!active&&elapsedTimer){clearInterval(elapsedTimer);elapsedTimer=null}
    if(flush||!active){
        try{
            if(value>0)save(elapsedStorageKey,value)
            journal.flush()
        }catch(error){console.warn(error)}
    }
}
let overlayOpen=false, screenOrientation=initialOrientation||'system', activeSearch
let activePanel
let chapterTargetsPromise,chapterPages=new Map(),chapterMarkSignature,chapterMarkTotal
let chapterStarts=[],chapterHeights,chapterScreenHeight,trackWidth=0
let navigationId=0,navigationPending=0
let sliderPreview, removedBookmark, abortSliderGesture
let newBookmarkColor=defaultBookmarkColor
let speechPreparation,pendingSpeechPosition,applyingSpeechSession,liveSpeech,followingSpeech=false,speechPlaying=false
let scrollLockedUntil=0
const usePassageSelection=()=>!settings.systemSelection&&!bookFixed&&CSS.supports('clip-path','polygon(0 0,1px 0,0 1px)')&&!!document.caretRangeFromPoint
const passageSelection=createPassageSelection($('passage-selection'),$('stage'),bookmarkSelectedText,syncDialogState,usePassageSelection,flowForSelection,()=>{
    const position=controller?.selectedBookmark?.()?.position
    if(position?.cfi)return {reader:id,entry:activeArchiveEntry,position}
})

function screenWords(){
    const range=located?.range
    if(inPages&&range&&!range.collapsed){
        const edge=range.cloneRange()
        edge.collapse(false)
        const words=wordsBetween(range,edge)
        if(words)return words
    }
    const visible=controller?.visibleWords?.()
    if(visible)return visible
    const index=located?.index
    return numbers?.words?.[index]/numbers?.counts?.[index]||100
}
const autoReading=createAutoReading({
    preferences:stored('auto-reading',{}),
    save:options=>save('auto-reading',options),
    context:()=>({pagesOnly:bookFixed,images:!!fixed||bookFixed,book:bookReadingSpeeds,
        overall:readingSpeeds,pageSeconds:pace?.remaining(0,1)}),
    ready:readingActive,end:atEnd,screenWords,show:showDialog,
    started:()=>{
        controller?.resetScrollTracking?.()
        setControlsVisible(false)
    },
    prepare:async mode=>{
        if(mode==='scroll'&&inPages&&!bookFixed){
            if(fixed)imagePrefs={...imagePrefs,mode:fixed.comic?'strip':'scroll'}
            inPages=false
            if(fixed)imageControls()
            await render()
        }
    },
    stopped:()=>{
        checkpointReadingPosition()
        resetReadingInterval()
        syncReadingBars()
    },
    beginScroll:()=>controller.beginScroll(),
    turn:()=>requestTurn(1)
})

const speechFollow=createSpeechFollow(()=>{
    if(activePanel||overlayOpen||sliderPreview)speechFollow.touch(false)
    else void followSpeech(true)
})
let tappedSpeech,keepReadingSession
globalThis.speechTouch=pressed=>{
    if(!speechActive)return
    controller?.stopSpeechScroll?.()
    speechFollow.touch(pressed)
}
globalThis.setReadAloudActive=(active,timed)=>{
    if(active)autoReading.stop()
    $('speech-controls').hidden=!active
    $('pdf-mode').disabled=active||pdfBusy
    if(!active){
        if(liveSpeech&&!speechFollow.follows&&foreground&&!document.hidden)keepReadingSession=liveSpeech.session
        liveSpeech=null
        tappedSpeech=null
        speechPlaying=false
        speechFollow.playback(false)
        controller?.stopSpeechScroll?.()
        highlightSpeech(null)
    }
    $('auto-menu').disabled=active||!controller
    if(speechActive!==active){
        speechActive=active
        resetReadingInterval()
    }
    $('read-aloud').querySelector('span').textContent=active?t('stop_reading'):t('read_aloud')
    $('sleep-timer').hidden=!active
    $('sleep-timer').querySelector('span').textContent=t(timed?'sleep_timer_on':'sleep_timer')
}
globalThis.speechPlayback=(playing,previous,next,cursor)=>{
    if(!speechActive)return
    speechPlaying=playing
    speechFollow.playback(playing)
    if(!playing)controller?.stopSpeechScroll?.()
    const toggle=$('speech-toggle')
    toggle.setAttribute('aria-label',t(playing?'speech_pause':'speech_resume'))
    toggle.querySelector('path').setAttribute('d',playing?'M6 4h4v16H6zM14 4h4v16h-4z':'M6 3v18l15-9z')
    $('speech-previous').disabled=!previous
    $('speech-next').disabled=!next
    liveSpeech=cursor
    if(!cursor)highlightSpeech(null)
    void followSpeech()
}

async function showSpokenRange(active,cursor,live,returning){
    const {index,cfi,start,end}=cursor
    let frame=active.speechFrame?.(index)
    if(!frame||!end){
        if(live&&!speechFollow.follows)return
        await active.goToPosition({index,offset:0,cfi,layout:position.layout})
        frame=active.speechFrame?.(index)
    }
    if(!frame||!end||active!==controller||!foreground||document.hidden||live&&cursor!==liveSpeech)return cfi
    const anchor=resolveReadingPosition(frame.nav,cursor).anchor?.(frame.doc)
    const range=speechRange(frame.doc,anchor,start,end)
    if(!range){
        highlightSpeech(null)
        if(cfi&&(!live||speechFollow.follows))await active.goToPosition({index,offset:0,cfi,layout:position.layout})
        return cfi
    }
    if(live)highlightSpeech(range)
    if(!live||speechFollow.follows)await frame.reveal(range,live,returning)
    if(live)return
    range.collapse(true)
    return frame.nav.getCFI(index,range)
}

async function followSpeech(returning=false){
    if(followingSpeech||!controller||rendering||!foreground||document.hidden||!liveSpeech)return
    const active=controller,cursor=liveSpeech
    if(cursor.entry!==activeArchiveEntry||!book?.sections[cursor.index])return
    followingSpeech=true
    try{await showSpokenRange(active,cursor,true,returning)}
    catch(error){console.warn(error)}
    finally{
        followingSpeech=false
        if(pendingSpeechPosition)void resumeSpeechPosition()
        else if(cursor!==liveSpeech||active!==controller)void followSpeech()
    }
}
globalThis.resumeAfterSpeech=cursor=>{
    if(cursor.session===keepReadingSession){
        void fetch('/reader-spoken-position-applied?session='+encodeURIComponent(cursor.session))
        return
    }
    pendingSpeechPosition=cursor
    void resumeSpeechPosition()
}
async function resumeSpeechPosition(){
    if(!pendingSpeechPosition||followingSpeech||!controller||rendering||!foreground||document.hidden)return
    const {entry,index,session}=pendingSpeechPosition
    if(entry!==activeArchiveEntry||!book?.sections[index]||applyingSpeechSession===session)return
    const active=controller
    applyingSpeechSession=session
    try{
        if(activePanel?.contains($('read-aloud')))dismissPanel()
        const spoken=await showSpokenRange(active,pendingSpeechPosition,false)
        if(active!==controller)return
        active.capturePosition?.()
        if(position.index===index&&spoken)position={...position,cfi:spoken}
        persistReadingPosition()
        if(pendingSpeechPosition?.session===session)pendingSpeechPosition=null
        await fetch('/reader-spoken-position-applied?session='+encodeURIComponent(session))
    }catch(error){console.warn(error)}
    finally{
        if(applyingSpeechSession===session)applyingSpeechSession=null
        if(active!==controller)void resumeSpeechPosition()
    }
}
addEventListener('message',async({data,ports})=>{
    const reposition=data==='readex-seek-tts'
    if((!reposition&&data!=='readex-start-tts')||ports.length!==1||(!createBook&&!pdfOriginal))return
    const [port]=ports
    speechPreparation?.abort()
    const preparation=speechPreparation=new AbortController()
    port.onmessage=({data})=>{if(data==='cancel')preparation.abort()}
    if(pdfOriginal&&fixed)await switchPdfMode()
    if(preparation.signal.aborted){port.close();return}
    const start=reposition?tappedSpeech:controller?.speechPosition?.()
    tappedSpeech=null
    const entry=activeArchiveEntry
    if(!start){port.postMessage(JSON.stringify({done:true,error:true}));port.close();return}
    if(!reposition)setControlsVisible(false)
    const send=value=>{
        if(!preparation.signal.aborted)port.postMessage(JSON.stringify({...value,entry}))
    }
    void prepareSpeech(createBook,start,setTextLanguage,send,preparation.signal,chapterTargetsPromise)
        .then(()=>send({done:true})).catch(()=>send({done:true,error:true})).finally(()=>port.close())
})

const returnKey=()=>'return:'+key
const readingLocation=()=>located?{position:{...position},local:located.local+located.fraction}:null
let returnTimer,readingClock
const appTime=()=>readingClock.total+(readingClock.since==null?0:performance.now()-readingClock.since)
globalThis.setReadingClock=(total,running)=>{
    readingClock={total,since:running?performance.now():null}
    syncReturnButton()
}
function syncReturnButton(){
    clearTimeout(returnTimer)
    const button=$('return-to-reading')
    const target=stored(returnKey(),null)
    if(!target||!readingClock){button.hidden=true;return null}
    const now=appTime(),duration=settings.returnSeconds*1000
    if(!Number.isFinite(target.shownAtActive)||target.shownAtActive>now){
        target.shownAtActive=Number.isFinite(target.shownAt)?
            now-Math.min(duration,Math.max(0,Date.now()-target.shownAt)):now
        delete target.shownAt
        save(returnKey(),target)
    }
    const remaining=target.shownAtActive+duration-now
    button.hidden=!(remaining>0)
    if(remaining>0){
        if(readingClock.since!=null)returnTimer=setTimeout(syncReturnButton,remaining)
        return target
    }
    localStorage.removeItem(returnKey())
    return null
}
function clearReturn(){
    localStorage.removeItem(returnKey())
    syncReturnButton()
}
function rememberReturn(place){
    if(!settings.returnSeconds||!readingClock||syncReturnButton())return
    save(returnKey(),{...place.position,layout:paceLayout,shownAtActive:appTime()})
    syncReturnButton()
}
function rememberJumpFrom(from){
    const to=readingLocation()
    if(!from||!to)return
    const start=numbers.number(from.position.index,Math.floor(from.local))
    const end=numbers.number(to.position.index,Math.floor(to.local))
    const distance=start!=null&&end!=null?Math.abs(end-start):from.position.index===to.position.index?
        Math.abs(Math.floor(to.local)-Math.floor(from.local)):Infinity
    if(distance>=2)rememberReturn(from)
}
async function jumpWithReturn(jump){
    if(!controller)return
    const active=controller,from=readingLocation(),request=++navigationId
    navigationPending=request
    active.resetScrollTracking?.()
    resetReadingInterval()
    try{
        await jump(active)
        if(request===navigationId&&active===controller){rememberJumpFrom(from);reconcileFinished(from)}
    }catch(error){console.warn(error)}
    finally{finishNavigation(request)}
}
async function returnToReading(){
    const target=syncReturnButton()
    if(!controller||!target)return
    const request=++navigationId, from=readingLocation()
    navigationPending=request
    controller.resetScrollTracking?.()
    setControlsVisible(false)
    const sameScrollLayout=!inPages&&!bookFixed&&target.layout===paceLayout
    try{
        // Older return points only have a chapter fraction for this exact layout.
        await controller.goToPosition(sameScrollLayout&&!target.scrollLayout?{index:target.index,offset:target.offset}:target)
        if(request===navigationId){clearReturn();reconcileFinished(from)}
    }catch(error){console.warn(error)}
    finally{finishNavigation(request)}
}
function finishNavigation(request){
    if(navigationPending!==request)return
    navigationPending=0
    trackCycle(false)
    resetReadingInterval()
}
function connectReturnButton(){
    const button=$('return-to-reading')
    let press, timer
    const end=(event,tapped)=>{
        if(press?.id!==event.pointerId)return
        const {held,moved}=press
        press=null
        clearTimeout(timer)
        button.classList.remove('dismissing')
        if(held)clearReturn()
        else if(tapped&&!moved)void returnToReading()
    }
    button.onclick=event=>{if(event.detail===0)void returnToReading()}
    button.addEventListener('pointerdown',event=>{
        if(!event.isPrimary||event.button!==0||press)return
        event.preventDefault()
        button.setPointerCapture(event.pointerId)
        press={id:event.pointerId,x:event.clientX,y:event.clientY,held:false,moved:false}
        timer=setTimeout(()=>{
            press.held=true
            button.classList.add('dismissing')
        },500)
    })
    button.addEventListener('pointermove',event=>{
        if(press?.id!==event.pointerId||Math.hypot(event.clientX-press.x,event.clientY-press.y)<=8)return
        press.moved=true
        clearTimeout(timer)
    })
    button.addEventListener('pointerup',event=>end(event,true))
    for(const type of ['pointercancel','lostpointercapture'])button.addEventListener(type,event=>end(event,false))
    for(const type of ['touchstart','contextmenu','selectstart'])
        button.addEventListener(type,event=>event.preventDefault(),{passive:false})
    button.addEventListener('keydown',event=>{
        if(event.key==='Delete'){event.preventDefault();clearReturn()}
    })
}
function trackFastScroll(surface){
    const tracker=fastScrollReturn(surface,readingLocation,place=>{
        resetReadingInterval(false)
        rememberReturn(place)
    },{threshold:()=>settings.returnScrollScreens})
    const connect=scrollGuard(surface,()=>settings.guard,()=>{noteScrollInput();tracker.input()},()=>!!finishSwipe)
    return {...tracker,connect}
}

function report(next,local=0,count,range){
    const from=performance.now()-lastInput<1600&&!rendering?readingLocation():null
    if(bookmarkCursor){
        const {visible}=bookmarkCursor
        if(visible.index!==next.index||visible.cfi!==next.cfi||visible.offset!==next.offset)
            bookmarkCursor=null
    }
    position=inPages?{...next,layout:'pages'}:next
    if(pdfOriginal&&!fixed)position.pdfText=true
    located={index:next.index,local:Math.floor(local),fraction:local-Math.floor(local),range}
    warmedPage=null
    if(count&&!pdfOriginal)numbers?.update(next.index,count)
    if(sliderPreview)return
    reconcileFinished(from)
    paintPages()
    const wait=250-(Date.now()-lastSave)
    if(wait<=0)persistReadingPosition()
    else if(!saveTimer)saveTimer=setTimeout(persistReadingPosition,wait)
}
function elapsedProgress(){
    const page=located&&numbers?.number(located.index,located.local)
    return page==null?null:page-1+located.fraction
}
function pageNumber(){
    if(!located)return null
    // A short final page with continuation actions shares a viewport with
    // the previous page. Keep the saved line anchor but show the last number.
    if((hasContinuation||fixed)&&numbers?.total&&controller?.isAtEnd?.())return numbers.total
    return numbers?.number(located.index,located.local)
}
function atEnd(){
    return controller?.isAtEnd?.()??(numbers?.total>0&&pageNumber()===numbers.total)
}
function reconcileFinished(from){
    if(sliderPreview||!controller)return
    if(atEnd()){
        readMarked=true
        return
    }
    const to=from&&readMarked?readingLocation():null
    if(to&&(to.position.index<from.position.index||
        to.position.index===from.position.index&&to.local<from.local-.01)){
        readMarked=false
    }
}
globalThis.readingProgress=()=>{
    if(hasRestoredReadingBackup())return null
    if(rendering||!controller||!located||sliderPreview)return null
    return progressPercent(pageNumber(),numbers?.total)
}
function progressPercent(page,total){
    if(readMarked||atEnd())return 100
    if(!page||!total)return null
    return Math.min(99,Math.floor(100*(page-1)/Math.max(1,total-1)))
}
function noteReadingInput(){
    const now=performance.now()
    if(now-lastInput>500)syncElapsed(true)
    lastInput=now
}
function noteScrollInput(){
    noteReadingInput()
    scrollInputAt=lastInput
}
function readingWordPosition(){
    if(!located||!numbers?.words)return null
    const fraction=inPages?(located.local+located.fraction)/numbers.counts[located.index]:position.offset
    return numbers.wordsAt(located.index,fraction)
}
function trackReading(moved=false){
    if(autoReading.active)return
    const at=elapsedProgress()
    if(!pace||!moved&&(pace.anchor||waitForReadingMove)||at==null||numbers.total==null||!readingActive())return
    if(waitForReadingMove){
        waitForReadingMove=false
        pace.reset()
    }
    const referenceSpeed=moved?typicalReadingSpeed(bookReadingSpeeds)??typicalReadingSpeed(readingSpeeds):null
    const sample=pace.observe(at,performance.now(),moved,readingWordPosition(),referenceSpeed,located.range)
    if(!sample)return
    save(paceKey,{layout:paceLayout,samples:pace.samples})
    if(sample.speed!=null){
        journal.sample(sample.speed)
        const recent=readingSpeedSamples(stored(speedKey,readingSpeeds))
        readingSpeeds=readingSpeedSamples([...recent,sample.speed])
        save(speedKey,readingSpeeds)
        const recentForBook=readingSpeedSamples(stored(bookSpeedKey,bookReadingSpeeds))
        bookReadingSpeeds=readingSpeedSamples([...recentForBook,sample.speed])
        save(bookSpeedKey,bookReadingSpeeds)
    }
}
function settleScrollPace(){
    const now=performance.now()
    if(now-scrollInputAt>450||navigationPending||rendering||sliderPreview)return
    scrollInputAt=now
    clearTimeout(paceScrollTimer)
    paceScrollTimer=setTimeout(()=>trackReading(true),320)
}
function resetReadingInterval(restart=true){
    syncElapsed()
    clearTimeout(paceScrollTimer)
    pace?.reset()
    scrollInputAt=-Infinity
    if(restart){
        lastInput=-Infinity
        trackReading()
    }
}
function paintReadingTime(){
    const info=$('reading-time')
    info.hidden=!!fixed||!!pdfOriginal||!pace||document.body.classList.contains('reading')
    if(info.hidden)return
    const {seconds,chapter}=readingEstimates()
    $('time-single').hidden=chapter!=null
    $('time-pair').hidden=chapter==null
    if(chapter==null)$('time-single').textContent=seconds==null?t('stats_short'):readingTimeLabel(seconds)
    else{
        $('time-chapter').textContent=readingDuration(chapter)
        $('time-book').textContent=readingDuration(seconds)
    }
}
function readingEstimates(){
    const speed=numbers?.words?(typicalReadingSpeed(bookReadingSpeeds)??typicalReadingSpeed(readingSpeeds)):null
    const words=speed==null?null:readingWordPosition()
    const totalWords=speed==null?null:numbers.totalWords
    const seconds=words!=null&&totalWords>words?60*(totalWords-words)/speed:
        pace.remaining(elapsedProgress(),numbers?.total)
    const chapter=chapterSeconds(chapterStarts,elapsedProgress(),words,speed,pace,seconds)
    return {seconds,chapter}
}
function openReadingStats(){
    syncElapsed(false,true)
    const {seconds,chapter}=readingEstimates()
    const pending='—'
    $('estimate-pending').hidden=seconds!=null
    $('estimate-book').textContent=seconds==null?pending:readingDuration(seconds)
    $('estimate-chapter').textContent=chapter==null?(chapterStarts.length<2?t('no_chapter_estimate'):pending):readingDuration(chapter)
    $('reading-elapsed').textContent=elapsedLabel(elapsed?.elapsed??0)
    const speed=typicalReadingSpeed(readingSpeeds)
    const bookSpeed=typicalReadingSpeed(bookReadingSpeeds)
    const format=value=>value==null?pending:t('reading_speed',Math.round(value))
    $('reading-speed-overall').textContent=format(speed)
    $('reading-speed-book').textContent=format(bookSpeed)
    const percentile=readingPercentile(speed)
    const comparison=$('reading-speed-comparison')
    comparison.hidden=percentile==null
    if(!comparison.hidden){
        const rounded=Math.round(percentile*100)
        const displayed=rounded<1?'<'+percentLabel.format(.01):rounded>99?'>'+percentLabel.format(.99):percentLabel.format(percentile)
        $('reading-speed-rank').textContent=t('reading_speed_rank',displayed)
        $('reading-speed-meter').value=percentile
    }
    showDialog($('reading-stats'))
}
function paintPages(){
    if(!numbers)return
    reconcileFinished()
    const page=sliderPreview?.page??pageNumber(),total=numbers.total
    if(!sliderPreview&&!$('fine-pages').hidden&&Number($('fine-pages').children[2].textContent)!==page)
        showFinePages(null)
    const badge=$('position')
    badge.style.minWidth=total?'calc('+ (2*String(total).length+2)+'ch + 16px)':''
    badge.textContent=page?(total?page+' / '+total:t('page_short',page)):total?'':measuringFailed?t('pages_unavailable'):t('counting_pages')
    badge.ariaLabel=page?(total?t('page_position',page,total):t('page_number',page)):badge.textContent
    $('position').disabled=$('page-slider').disabled=!total
    $('last-page-next').hidden=!(bookFixed&&hasContinuation&&atEnd())
    $('compact-track').hidden=!$('last-page-next').hidden
    $('page-slider').max=total||1
    const percent=settings.progressDisplay==='percent'?progressPercent(page,total):null
    $('compact-page').textContent=settings.progressDisplay==='percent'?(percent==null?'':percentLabel.format(percent/100)):
        page?(total?page+' / '+total:t('page_short',page)):''
    $('compact-track').max=Math.max(1,(total||1)-1)
    $('compact-track').value=total===1&&page?1:total&&page?page-1:0
    $('page-slider').value=page||1
    paintTrack(page||1)
    if(total!==chapterMarkTotal)paintChapterMarks()
    if(!sliderPreview){
        trackReading()
        paintReadingTime()
    }
}
function paintTrack(page){
    const total=numbers?.total||1
    const completion=100*(page-1)/Math.max(1,total-1)
    $('chapter-marks').style.setProperty('--completion',completion+'%')
}
function paintChapterMarks(){
    chapterMarkTotal=numbers?.total
    chapterStarts=chapterTimeline(numbers,chapterPages,chapterHeights,chapterScreenHeight)
    drawChapterTrack()
    paintReadingTime()
}
function drawChapterTrack(){
    const marks=settings.chapterMarks?chapterMarkRatios(chapterStarts,chapterMarkTotal,trackWidth):[]
    const signature=trackWidth+':'+marks.join(',')
    if(signature===chapterMarkSignature)return
    chapterMarkSignature=signature
    const segments=chapterSegments(marks,trackWidth)
    $('chapter-marks').replaceChildren(...segments.map(({start,length,left,right})=>{
        const segment=document.createElement('span')
        segment.style.left=100*start+'%'
        segment.style.width=100*length+'%'
        const l=left.radius+'px',r=right.radius+'px'
        segment.style.clipPath='inset(0 '+right.gap+'px 0 '+left.gap+'px round '+[l,r,r,l].join(' ')+')'
        segment.style.setProperty('--start',100*start+'%')
        segment.style.setProperty('--scale',String(1/length))
        return segment
    }))
}
function syncDialogState(){
    resetReadingInterval()
    if(!passageSelection.isActive())controller?.releaseSelection?.()
    const dialog=document.querySelector('dialog[open]')
    const visible=!!dialog||passageSelection.isActive()
    if(visible===overlayOpen)return
    overlayOpen=visible
    location.href='/reader-overlay?open='+Number(visible)+(dialog?.id==='image-viewer'?'&image=1':'')
}
function showDialog(dialog){
    $('quote-stored').hidden=true
    dismissPanel()
    dialog.showModal()
    syncDialogState()
}
const showIllustration=connectImageViewer($('image-viewer'),showDialog)
function dismissPanel(){
    if(!activePanel)return false
    activePanel.hidden=true
    if(activePanel.id==='navigation'){
        activeSearch?.abort()
        $('word-query').blur()
    }
    document.querySelector('[aria-controls="'+activePanel.id+'"]').setAttribute('aria-expanded','false')
    activePanel=null
    return true
}
function togglePanel(button){
    const panel=$(button.getAttribute('aria-controls'))
    const wasOpen=panel===activePanel
    dismissPanel()
    if(wasOpen)return
    activePanel=panel
    panel.hidden=false
    button.setAttribute('aria-expanded','true')
    if(panel.id==='navigation'){
        $('word-form').hidden=!createBook
        if(!createBook)$('word-status').textContent=t('search_text_required')
        else $('word-query').focus()
    }
}
function nativeMenuAction(path){
    dismissPanel()
    overlayOpen=false
    document.querySelector('dialog[open]')?.close()
    persistReadingPosition()
    location.href=path
}
function markRead(){
    readMarked=true
    nativeMenuAction('/reader-read')
}
function openSeriesEnd(finished=atEnd(),kind=null){
    const options=next.choices.filter(item=>!kind||item.kind===kind)
    const multiple=options.length>1,combined=!kind&&next.actions.length>1
    const single=options.length===1?options[0]:null
    const heading=combined?'what_next':multiple?'choose_next_volume':single?.kind==='queue'?'next_queued':
        finished?'end_of_book':'next_volume'
    $('series-end-title').textContent=t(heading)
    $('series-end-book').hidden=!single
    $('series-end-book').textContent=single?.title??''
    const openBook=index=>nativeMenuAction('/reader-next-volume?finished='+Number(finished)+'&choice='+index)
    const choices=$('series-end-choices')
    choices.hidden=!multiple
    choices.replaceChildren(...(multiple?options.map(({title,index,kind})=>{
        const button=document.createElement('button')
        button.type='button'
        if(combined){
            const label=document.createElement('small')
            label.textContent=t(kind==='queue'?'from_queue':'next_volume')
            button.append(label)
        }
        button.append(title)
        button.onclick=()=>openBook(index)
        return button
    }):[]))
    const action=$('series-end-action')
    action.hidden=multiple
    action.textContent=t(!single?'mark_finished':single.kind==='queue'?'open_queued':'open_next_volume')
    action.onclick=single?()=>openBook(single.index):markRead
    showDialog($('series-end'))
}
function appendSeriesContinuation(parent,interactive=true){
    const doc=parent.ownerDocument
    const html=name=>doc.createElementNS('http://www.w3.org/1999/xhtml',name)
    const continuation=html('div')
    continuation.className='series-continuation'
    continuation.style.cssText='display:flex;justify-content:center;flex-wrap:wrap;gap:8px;box-sizing:border-box;width:100%;padding:12px 8px 10px;text-align:center;break-inside:avoid;'
    const shadow=continuation.attachShadow({mode:'closed'})
    for(const {kind,label} of next.actions){
        const button=html('button')
        button.type='button'
        button.style.cssText='appearance:none;box-sizing:border-box;max-width:100%;min-height:44px;padding:8px 12px;border:0;border-radius:12px;background:color-mix(in srgb,currentColor 11%,transparent);color:inherit;font:600 14px/1.3 system-ui,sans-serif;cursor:pointer;'
        button.textContent=t(label)
        if(interactive)button.addEventListener('click',event=>{
            event.stopPropagation()
            openSeriesEnd(true,kind)
        })
        shadow.append(button)
    }
    parent.append(continuation)
}
let newTags=[],tagFilter='',quoteTimer
function chip(text,onClick){
    const button=document.createElement('button')
    button.type='button'
    button.textContent=text
    button.onclick=onClick
    return button
}
function editTags(initial,onSave){
    const dialog=$('tag-editor'),input=$('tag-input'),current=$('tag-current'),options=$('tag-suggestions')
    let selected=tagsOf(initial)
    // Only scan the shared WebView origin when the user asks for suggestions.
    const known=collectTags(Object.values(readLibraryNotes(localStorage)).flat())
    const matches=()=>{
        const needle=tagKey(input.value.replace(/^#/,''))
        const used=new Set(selected.map(tagKey))
        options.replaceChildren()
        for(const tag of known){
            if(used.has(tag.key)||!tag.key.includes(needle))continue
            options.append(chip(tag.label,()=>add([tag.label])))
            if(options.childElementCount===24)break
        }
        $('tag-add').disabled=!parseTags(input.value).length
    }
    const render=()=>{
        current.replaceChildren(...selected.map((name,i)=>{
            const button=chip(name+'  ×',()=>{selected.splice(i,1);render()})
            button.ariaLabel=t('tag_remove',name)
            return button
        }))
        matches()
    }
    function add(labels){
        selected=tagsOf([...selected,...labels])
        input.value=''
        render()
        current.scrollTop=current.scrollHeight
    }
    input.value=''
    input.oninput=matches
    input.onkeydown=e=>{
        if(e.key==='Enter'&&!e.isComposing){
            e.preventDefault()
            add(parseTags(input.value))
        }
    }
    $('tag-add').onclick=()=>{add(parseTags(input.value));input.focus()}
    $('tag-form').onsubmit=e=>{
        e.preventDefault()
        add(parseTags(input.value))
        onSave(selected)
        dialog.close()
    }
    render()
    showDialog(dialog)
    sizeBookmarkSheet()
}
function tagButton(button,labels){
    button.className='tag-button'
    button.classList.toggle('marked',labels.length>0)
    button.type='button'
    button.setAttribute('aria-haspopup','dialog')
    button.ariaLabel=[t('note_tags'),tagText(labels)].filter(Boolean).join(', ')
    button.replaceChildren($('tag-icon').content.cloneNode(true))
}
function updateDraft(labels){
    newTags=labels
    tagButton($('bookmark-new-tags'),labels)
    $('bookmark-draft-tags').textContent=tagText(labels)
    $('bookmark-draft-tags').hidden=!labels.length
}
function tagBookmark(bookmark,index){
    const key=bookmarkKey()
    editTags(bookmark.tags,labels=>{
        if(hasRestoredReadingBackup()||key!==bookmarkKey())return
        // Re-read so we never roll back a relocation or an updated highlight.
        const items=stored(key,[])
        const id=bookmark.noteId||bookmark.transferId
        const fresh=id?items.find(b=>(b.noteId||b.transferId)===id):items[index]
        if(!fresh||(!id&&JSON.stringify(fresh)!==JSON.stringify(bookmark)))return
        fresh.tags=labels
        save(key,items)
        if($('bookmarks').open)paintBookmarks(fresh)
    })
}
function showQuoteSaved(bookmark){
    const bar=$('quote-stored')
    clearTimeout(quoteTimer)
    bar.hidden=false
    const key=bookmarkKey()
    $('quote-tags').onclick=()=>{
        bar.hidden=true
        if(key===bookmarkKey())tagBookmark(bookmark,0)
    }
    $('quote-undo').onclick=()=>{
        bar.hidden=true
        if(key!==bookmarkKey()||hasRestoredReadingBackup())return
        const notes=stored(key,[])
        const index=quoteUndoIndex(notes,bookmark)
        if(index<0)return
        const [item]=notes.splice(index,1)
        saveNoteRemoval(localStorage,key,notes,item)
        if(removedBookmark?.key===key&&removedBookmark.index>index)removedBookmark.index--
        refreshHighlights()
    }
    quoteTimer=setTimeout(()=>{bar.hidden=true},5500)
}
function renderTagFilter(bookmarks){
    const bar=$('bookmark-tag-filter'),choices=collectTags(bookmarks)
    if(!choices.some(t=>t.key===tagFilter))tagFilter=''
    bar.hidden=!choices.length
    bar.replaceChildren()
    if(!choices.length)return
    for(const {key,label} of [{key:'',label:t('tag_all')},...choices]){
        const button=chip(label,()=>{
            tagFilter=key===tagFilter?'':key
            paintBookmarks()
            $('bookmark-entries').scrollTop=0
        })
        button.setAttribute('aria-pressed',String(key===tagFilter))
        bar.append(button)
    }
    if(!tagFilter)bar.scrollLeft=0
}

let imePixels=0
globalThis.setKeyboardInset=pixels=>{
    imePixels=pixels
    sizeBookmarkSheet()
}
function sizeBookmarkSheet(){
    const view=window.visualViewport
    const keyboard=Math.max(0,imePixels/devicePixelRatio,view?innerHeight-view.height-view.offsetTop:0)
    document.documentElement.style.setProperty('--keyboard',keyboard+'px')
}
window.visualViewport?.addEventListener('resize',sizeBookmarkSheet)
window.visualViewport?.addEventListener('scroll',sizeBookmarkSheet)
// Drafts stay on this device. Only explicit saves enter the synced bookmark list.
let draftKey, draftQuote
function draftLocation(){
    const anchor=position.cfi||[position.part,position.offset,position.scrollY]
    return 'note-draft:'+JSON.stringify([key,position.index,anchor])
}
function paintDraft(){
    const writing=!!($('bookmark-note').value.trim()||draftQuote)
    $('bookmark-form').classList.toggle('writing',writing)
    const button=$('bookmark-save')
    button.querySelector('span').hidden=!writing
    button.querySelector('svg').toggleAttribute('hidden',writing)
    const note=$('bookmark-note')
    note.placeholder=t(draftQuote?'note_comment':'note_optional')
    button.disabled=!!draftQuote&&!note.value.trim()
    button.ariaLabel=t(writing?'tag_save':'add_bookmark')
    $('bookmark-new-color').dataset.kind=writing?'note':'bookmark'
    $('draft-passage').hidden=!draftQuote
    $('draft-passage').querySelector('span').textContent=draftQuote?.quote||''
}
function rememberDraft(){
    paintDraft()
    if(!draftKey)return
    const text=$('bookmark-note').value
    try{
        if(text||newTags.length||draftQuote)save(draftKey,{text,tags:newTags,color:newBookmarkColor,passage:draftQuote})
        else localStorage.removeItem(draftKey)
    }catch(error){console.warn(error)}
}
function showBookmarks(target=null,passage=null){
    tagFilter=''
    draftKey=draftLocation()
    const draft=stored(draftKey,{})
    draftQuote=passage||draft.passage
    updateDraft(draft.tags||[])
    $('bookmark-note').value=draft.text||''
    newBookmarkColor=draft.color||defaultBookmarkColor
    if(passage)rememberDraft()
    else paintDraft()
    setBookmarkColorButton($('bookmark-new-color'),newBookmarkColor)
    clearBookmarkUndo()
    paintBookmarks(target)
    showDialog($('bookmarks'))
    sizeBookmarkSheet()
    const entries=$('bookmark-entries')
    entries.scrollTop=0
    entries.querySelector('[aria-current=true]')?.scrollIntoView({block:'center'})
}
const bookmarkKey=()=>'bookmarks:'+key
function clearBookmarkUndo(){
    removedBookmark=null
    $('bookmark-feedback').hidden=true
    $('bookmark-feedback-text').textContent=''
}
function refreshHighlights(){
    controller?.refreshHighlights?.()
    for(const {doc,index} of sheetView?.renderer.getContents()??[])if(doc)paintStoredQuotes(doc,index,sheetView)
}
function paintStoredQuotes(doc,index,nav){
    paintQuoteHighlights(doc,index,stored(bookmarkKey(),[]),cfi=>nav.resolveCFI(cfi))
}
function setBookmarkColorButton(button,color){
    const name=bookmarkColor(color)
    button.style.setProperty('--bookmark-color',bookmarkColors[name])
    button.ariaLabel=t('bookmark_color_value',t('bookmark_color_'+name))
}
function chooseBookmarkColor(button,current,change){
    const dialog=$('bookmark-colors'), options=$('bookmark-color-options')
    options.replaceChildren(...Object.entries(bookmarkColors).map(([name,value])=>{
        const option=document.createElement('button')
        option.type='button'
        option.className='bookmark-color-option'
        option.textContent=t('bookmark_color_'+name)
        option.style.setProperty('--bookmark-color',value)
        option.setAttribute('aria-pressed',String(name===bookmarkColor(current)))
        option.onclick=()=>{
            change(name)
            setBookmarkColorButton(button,name)
            dialog.close()
        }
        return option
    }))
    showDialog(dialog)
}
// Several quotes can land on the same page. Until the reader moves,
// navigate from the last chosen quote rather than the top of that page.
let bookmarkCursor
async function jumpBookmark(bookmark){
    $('bookmarks').close()
    setControlsVisible(false)
    bookmarkCursor=null
    await jumpWithReturn(async reader=>{
        await reader.goToPosition(bookmark.position)
        if(reader===controller)bookmarkCursor={visible:position,at:bookmark.position}
    })
}
// Use the existing delete action so the reader keeps its undo and sync behavior.
function enableNoteSwipe(row,remove){
    let start=null,suppress=false
    const reset=()=>{
        start=null
        row.style.translate=''
        row.style.opacity=''
    }
    row.addEventListener('pointerdown',event=>{
        suppress=false
        if(!event.isPrimary||event.button!==0){reset();return}
        start={x:event.clientX,y:event.clientY,id:event.pointerId}
    })
    row.addEventListener('pointermove',event=>{
        if(!start||start.id!==event.pointerId)return
        const dx=start.x-event.clientX,dy=Math.abs(start.y-event.clientY)
        if(!suppress&&(dy>10||dx< -10)){reset();return}
        if(dx<10&&!suppress)return
        if(!suppress)row.setPointerCapture(event.pointerId)
        suppress=true
        const offset=Math.min(.48*row.clientWidth,Math.max(0,dx))
        row.style.translate=-offset+'px'
        row.style.opacity=1-offset/row.clientWidth
    })
    row.addEventListener('pointercancel',reset)
    row.addEventListener('pointerup',event=>{
        if(!start||start.id!==event.pointerId)return
        const dx=start.x-event.clientX
        const commit=suppress&&dx>row.clientWidth*.3&&dx>Math.abs(start.y-event.clientY)*1.5
        reset()
        if(commit)remove.click()
    })
    row.addEventListener('click',event=>{
        if(suppress&&event.detail>0){event.preventDefault();event.stopPropagation()}
    },true)
}

function paintBookmarks(target=null){
    const bookmarks=stored(bookmarkKey(),[])
    renderTagFilter(bookmarks)
    const matching=tagFilter?bookmarks.filter(b=>tagged(b,tagFilter)):bookmarks
    $('bookmark-count').textContent=matching.length||''
    const cursor=bookmarkCursor
    const base=cursor?cursor.at:position
    const adjacent=bookmarkNeighbors(matching,base,fixed?.count??book?.sections?.length??0)
    for(const [index,id] of ['bookmark-prev','bookmark-next'].entries()){
        const button=$(id),destination=adjacent[index]
        button.hidden=!bookmarks.length
        button.disabled=!destination
        button.onclick=destination?()=>jumpBookmark(destination):null
    }
    $('bookmarks-empty').hidden=bookmarks.length>0||!!removedBookmark
    const entries=$('bookmark-entries')
    entries.replaceChildren()
    const current=target&&bookmarks.find(b=>target.noteId?b.noteId===target.noteId:
        b.quote===target.quote&&b.position.index===target.position.index&&
        b.position.cfi===target.position.cfi&&b.highlightCfi===target.highlightCfi)
    bookmarks.map((bookmark,i)=>({bookmark,i})).sort((a,b)=>noteOrder(a.bookmark,b.bookmark)).forEach(({bookmark,i})=>{
        if(!tagged(bookmark,tagFilter))return
        const row=document.createElement('div'), jump=document.createElement('button'), remove=document.createElement('button')
        row.className='bookmark-entry'
        jump.className='bookmark-jump'
        if(bookmark===current)row.setAttribute('aria-current','true')
        const place=bookmark.unlocated?t('bookmark_fragment_unlocated'):
            bookmark.page?t('page_number',bookmark.page):t('section_number',bookmark.position.index+1)
        const comment=bookmark.note?.trim()
        const kind=comment?'note':bookmark.quote?.trim()?'quote':'bookmark'
        const description=comment||bookmark.quote||place
        const summary=document.createElement('span')
        const quote=bookmark.quote?.trim()
        const quoted=quote && (/^(?:«.*»|“.*”|".*")[.!?…]?$/s.test(quote)?quote:t('note_quoted',quote))
        summary.textContent=comment||quoted||place
        jump.ariaLabel=[t('kind_'+kind),comment,quoted,place].filter(Boolean).join(', ')
        const labels=tagsOf(bookmark.tags)
        const text=document.createElement('div')
        text.className='bookmark-text'
        text.append(summary)
        if(comment&&quoted){
            const excerpt=document.createElement('span')
            excerpt.className='bookmark-excerpt'
            excerpt.textContent=quoted
            text.append(excerpt)
        }
        if(labels.length){
            const line=document.createElement('div')
            line.className='bookmark-tags'
            line.textContent=tagText(labels)
            text.append(line)
        }
        jump.append(text)
        const tags=document.createElement('button')
        tagButton(tags,labels)
        tags.onclick=()=>tagBookmark(bookmark,i)
        if(description!==place){
            const detail=document.createElement('small')
            detail.textContent=bookmark.page&&!bookmark.unlocated?t('page_short',bookmark.page):place
            jump.append(detail)
        }
        jump.onclick=()=>jumpBookmark(bookmark)
        jump.disabled=!!bookmark.unlocated
        const color=document.createElement('button')
        color.type='button'
        color.className='bookmark-color'
        color.dataset.kind=kind
        color.setAttribute('aria-haspopup','dialog')
        setBookmarkColorButton(color,bookmark.color)
        color.onclick=()=>chooseBookmarkColor(color,bookmark.color,name=>{
            bookmark.color=name
            save(bookmarkKey(),bookmarks)
            refreshHighlights()
        })
        const removal=bookmark.note?'delete_note':bookmark.quote?'delete_quote':'delete_bookmark'
        remove.append($('bookmark-trash').content.cloneNode(true))
        remove.ariaLabel=t(removal,description)
        remove.onclick=()=>{
            bookmarks.splice(i,1)
            saveNoteRemoval(localStorage,bookmarkKey(),bookmarks,bookmark)
            removedBookmark={bookmark,index:i,key:bookmarkKey()}
            $('bookmark-feedback').hidden=false
            $('bookmark-feedback-text').textContent=bookmark.note?t('note_removed'):bookmark.quote?t('quote_removed'):t('bookmark_removed')
            paintBookmarks()
            refreshHighlights()
            $('bookmark-undo').focus()
        }
        enableNoteSwipe(row,remove)
        row.append(color,jump,tags,remove);entries.append(row)
    })
}
function storeBookmark(bookmark){
    if(removedBookmark?.key===bookmarkKey())removedBookmark.index++
    const bookmarks=stored(bookmarkKey(),[])
    const noteId=Array.from(crypto.getRandomValues(new Uint8Array(16)),b=>b.toString(16).padStart(2,'0')).join('')
    const item={...bookmark,noteId,bookTitle:$('title').textContent,bookAuthor:$('author').textContent}
    bookmarks.unshift(item)
    save(bookmarkKey(),bookmarks)
    return item
}
function addBookmark(){
    if(!controller||!located)return
    const note=$('bookmark-note')
    if(draftQuote&&!note.value.trim()){note.focus();return}
    const anchor=draftQuote||{position:{...position},page:pageNumber()}
    storeBookmark({...anchor,note:note.value.trim(),color:newBookmarkColor,...(newTags.length?{tags:newTags}:{})})
    if(draftQuote)refreshHighlights()
    draftQuote=null
    updateDraft([])
    tagFilter=''
    note.value='';note.blur()
    rememberDraft()
    paintBookmarks()
    $('bookmark-entries').scrollTop=0
}
function selectedExcerpt(doc){
    const custom=passageSelection.rangeFor(doc)
    if(custom){
        const range=custom.cloneRange(),anchor=range.cloneRange()
        anchor.collapse(true)
        const quote=globalThis.selectedPassage().trim().replace(/\s+/g,' ')
        return quote?{range,anchor,quote}:null
    }
    const selection=doc?.getSelection()
    if(!selection?.rangeCount||selection.isCollapsed)return
    const text=selection.toString().trim().replace(/\s+/g,' ')
    if(!text)return
    const range=selection.getRangeAt(0).cloneRange(),anchor=range.cloneRange()
    anchor.collapse(true)
    return {range,anchor,quote:text}
}
function excerptBookmark(nav,index,excerpt,offset,local){
    let cfi,highlightCfi
    try{cfi=nav.getCFI(index,excerpt.anchor)}catch{}
    try{highlightCfi=nav.getCFI(index,excerpt.range)}catch{}
    return {position:{index,offset,cfi},page:local==null?null:numbers?.number(index,local),quote:excerpt.quote,highlightCfi}
}
function bookmarkSelectedText(){
    const bookmark=controller?.selectedBookmark?.()
    if(!bookmark)return false
    showQuoteSaved(storeBookmark(bookmark))
    refreshHighlights()
    return true
}
globalThis.bookmarkSelectedText=bookmarkSelectedText
globalThis.startPassageNote=()=>{
    const passage=controller?.selectedBookmark?.()
    if(!passage)return false
    globalThis.dismissPassage?.()
    showBookmarks(null,passage)
    $('bookmark-note').focus()
    return true
}
function jumpToPage(page){
    const target=numbers?.locate(Number(page))
    if(!target||!controller)return false
    void jumpWithReturn(reader=>reader.goToPage(target))
    return true
}
function showFinePages(page,total){
    const row=$('fine-pages')
    row.hidden=page==null
    if(row.hidden)return
    for(const [i,label] of Array.from(row.children).entries()){
        const n=page+i-2
        label.disabled=n<1||n>total
        label.textContent=label.disabled?'':n
        label.ariaLabel=label.disabled?'':t('page_number',n)
    }
}
function previewSliderPage(page){
    const total=numbers?.total
    if(!total||!Number.isInteger(page)||page<1||page>total||!controller||sliderPreview?.cancelled)return
    if(!sliderPreview){
        controller.capturePosition?.()
        persistReadingPosition()
        sliderPreview={reader:controller,from:readingLocation(),page,queued:null,running:false,finished:false}
        navigationId++
        controller.resetScrollTracking?.()
        resetReadingInterval()
    }
    const preview=sliderPreview
    preview.finished=false
    preview.page=preview.queued=page
    preview.movedAt=performance.now()
    // Only the thumb, number and track follow the finger. Progress, estimates
    // and saved anchors belong to the final page.
    $('page-slider').value=page
    $('position').textContent=page+' / '+total
    paintTrack(page)
    if(!preview.running)void navigateSlider(preview)
}
async function navigateSlider(preview){
    preview.running=true
    while(sliderPreview===preview&&preview.reader===controller&&preview.queued!=null){
        await new Promise(requestAnimationFrame)
        if(sliderPreview!==preview||preview.reader!==controller)return
        if(preview.cancelled)break
        const page=preview.queued
        const target=numbers?.locate(page)
        // Lift can arrive before the last animation frame. Keep the final
        // text visible while WebView opens the selected volume.
        if(preview.finished&&flowPages&&target&&target.index!==located?.index&&preview.shown!==page)
            preview.reader.previewPage(target)
        if(!preview.finished&&target){
            if(preview.reader.previewPage?.(target)){
                preview.shown=page
                preview.temporary=true
                preview.queued=null
                continue
            }
            // Only defer full loads when there is no lightweight preview.
            if(target.index!==located?.index&&target.count>=80&&
                    performance.now()-preview.movedAt<90)continue
        }
        preview.queued=null
        if(target&&(preview.temporary||page!==pageNumber())){
            try{await preview.reader.goToPage(target);preview.temporary=false}
            catch(error){console.warn(error)}
        }
    }
    preview.running=false
    if(preview.cancelled)await restoreSliderStart(preview)
    else if(preview.finished)finishSliderPreview(preview)
}
function cancelSliderPreview(){
    const preview=sliderPreview
    if(!preview||preview.cancelled||preview.finished)return
    preview.cancelled=true
    preview.queued=null
    if(!preview.running)void restoreSliderStart(preview)
}
async function restoreSliderStart(preview){
    hidePreviewImage()
    // A pending page load must finish before restoring the original text anchor.
    if(sliderPreview!==preview||preview.reader!==controller)return
    try{
        if(preview.from)await preview.reader.goToPosition(preview.from.position)
    }catch(error){console.warn(error)}
    if(sliderPreview!==preview)return
    sliderPreview=null
    resetReadingInterval()
    paintPages()
}
function finishSliderPreview(preview){
    if(!preview||preview!==sliderPreview||preview.cancelled)return
    const commit=preview.temporary&&!preview.finished
    preview.finished=true
    if(preview.running)return
    if(commit){
        preview.queued=preview.page
        void navigateSlider(preview)
        return
    }
    hidePreviewImage()
    sliderPreview=null
    rememberJumpFrom(preview.from)
    reconcileFinished(preview.from)
    trackCycle(false)
    resetReadingInterval()
    persistReadingPosition()
    paintPages()
}
function openJump(){
    const total=numbers?.total
    if(!total)return
    $('page-error').textContent=''
    $('page-description').textContent=t('page_range',total)
    $('page-number').value=pageNumber()||''
    showDialog($('jump'))
    const number=$('page-number')
    if($('chapters').hidden){
        number.focus()
        number.select()
    }
}
function persistReadingPosition(){
    clearTimeout(saveTimer)
    saveTimer=null
    if(rendering||!controller||!located||sliderPreview||hasRestoredReadingBackup())return
    save(key,{...position,progress:globalThis.readingProgress(),bookTitle:$('title').textContent})
    lastSave=Date.now()
    trackCycle()
}
function trackCycle(advance=true){
    if(!observeCycle||navigationPending||rendering||sliderPreview||hasRestoredReadingBackup())return
    const event=observeCycle(elapsedProgress(),numbers?.total,atEnd(),advance)
    if(!event)return
    if(event==='reread')readMarked=false
    // Keep page-turn and ready notifications in their own navigation ticks.
    setTimeout(()=>{if(!hasRestoredReadingBackup())location.href='/reader-cycle?event='+event},0)
}
function checkpointReadingPosition(){
    if(rendering||!controller||sliderPreview)return
    controller.capturePosition?.()
    persistReadingPosition()
}
globalThis.checkpointReadingPosition=checkpointReadingPosition
function resumeReadingViewport(){
    if(!foreground||document.hidden)controller?.stopSpeechScroll?.()
    scheduleViewportReflow()
    if(foreground&&!document.hidden)controller?.loadVisible?.()
    void resumeSpeechPosition()
    void followSpeech()
}
globalThis.repaintReadingViewport=resumeReadingViewport
globalThis.setReaderForeground=visible=>{
    foreground=visible
    if(!visible){finishSwipe?.();abortSliderGesture?.();autoReading.stop()}
    if(!visible)waitForReadingMove=true
    resumeReadingViewport()
    resetReadingInterval()
}
addEventListener('pagehide',()=>{autoReading.stop();syncElapsed(false,true);checkpointReadingPosition()})
document.addEventListener('visibilitychange',()=>{
    if(document.hidden){finishSwipe?.();abortSliderGesture?.();waitForReadingMove=true;autoReading.stop()}
    resetReadingInterval()
    syncReturnButton()
    if(document.hidden)checkpointReadingPosition()
    resumeReadingViewport()
})

function setTextLanguage(doc){
    const root=doc.documentElement
    const declared=root.getAttribute('lang')||root.getAttribute('xml:lang')
    const languages=[declared,...[book?.metadata?.language].flat()]
    for(const language of languages){
        if(typeof language!=='string'||!language.trim()||language==='und')continue
        let value=language.trim().replaceAll('_','-').toLowerCase()
        if(value==='rus')value='ru'
        if(value==='eng')value='en'
        try{
            root.setAttribute('lang',Intl.getCanonicalLocales(value)[0])
            return
        }catch{}
    }
    const sample=[...doc.querySelectorAll('p')].slice(0,6).map(p=>p.textContent.slice(0,300)).join(' ')
    if(/[А-Яа-яЁё]{4}/.test(sample))root.setAttribute('lang','ru')
}
const css=scroll=>readerCss(settings,scroll,true)+
    (usePassageSelection()?'html,body,body *:not(input,textarea){-webkit-user-select:none!important;user-select:none!important}':'')
globalThis.setReadingInset=(pixels,bottom=0)=>{
    document.documentElement.style.setProperty('--status-inset',Math.max(0,Number(pixels)||0)/devicePixelRatio+'px')
    document.documentElement.style.setProperty('--nav-inset',Math.max(0,Number(bottom)||0)/devicePixelRatio+'px')
}
globalThis.setReadingInset(initialInset,initialNavInset)
function toggleControls(){
    setControlsVisible(document.body.classList.contains('reading'))
}
function setControlsVisible(visible){
    dismissPanel()
    if(!visible)abortSliderGesture?.()
    document.body.classList.toggle('reading',!visible)
    syncReadingBars()
    resetReadingInterval()
    paintReadingTime()
}
function requestTurn(direction){
    if(rendering||!controller||sliderPreview||document.querySelector('dialog[open]'))return
    if(direction>0&&atEnd()){
        if(hasContinuation||!readMarked)openSeriesEnd()
        return
    }
    scrollLockedUntil=performance.now()+160
    controller.resetScrollTracking?.()
    noteReadingInput()
    if(fixed&&!inPages){controller.step(direction);return}
    // Comic pages are decoded ahead of time. A native turn would synchronously
    // rasterize the outgoing full-resolution scan just to animate a tap.
    if(fixed?.comic){void globalThis.completePageTurn(direction,0);return}
    const stage=$('stage').getBoundingClientRect(), footer=document.querySelector('footer').getBoundingClientRect()
    const toolbar=document.querySelector('.top-menu').getBoundingClientRect()
    const full=document.body.classList.contains('reading')
    const top=full?0:Math.max(stage.top,toolbar.bottom)/innerHeight
    const bottom=(full?stage.bottom:Math.min(stage.bottom,footer.top))/innerHeight
    const edge=reverseReading()?-direction:direction
    location.href='/reader-turn?step='+direction+'&edge='+edge+'&top='+top.toFixed(4)+'&bottom='+bottom.toFixed(4)+'&full='+Number(full)
}
globalThis.turnWithButton=direction=>{globalThis.speechTouch(false);autoReading.stop();requestTurn(direction)}
function scrollReader(pixels,changingLayout=false){
    if(!controller?.scrollByPen)return
    if(changingLayout)noteReadingInput()
    else noteScrollInput()
    controller.scrollByPen(pixels,!changingLayout)
}
async function flowForSelection(gesture,range,anchor){
    if(!inPages||bookFixed||rendering)return
    // Keep the original iframe alive until the finger lifts. The browser still
    // delivers this gesture to it, even after the scrolling view takes over.
    const marker=controller?.selectionMarker?.(range,anchor)
    if(!marker)return
    inPages=false
    gesture.selection=true
    location.href='/reader-turn-interrupt'
    await render(gesture)
    return controller?.restoreSelection?.(marker)
}
async function scrollFromPage(pixels,gesture){
    if(bookFixed||!pixels)return
    if(gesture&&settings.guard){
        const previous=gesture.distance??0, limit=$('stage').clientHeight*.95
        gesture.distance=Math.max(-limit,Math.min(limit,previous+pixels))
        pixels=gesture.distance-previous
    }
    if(inPages){
        if(rendering)return
        inPages=false
        scrollAfterLayout=pixels
        location.href='/reader-turn-interrupt'
        await render(gesture)
        const distance=scrollAfterLayout
        scrollAfterLayout=null
        scrollReader(distance,true)
    }else if(scrollAfterLayout!==null){
        scrollAfterLayout+=pixels
    }else scrollReader(pixels,true)
}
globalThis.scrollWithPen=pixels=>{
    globalThis.speechTouch(false)
    autoReading.stop()
    if(!foreground||sliderPreview||activePanel||!Number.isFinite(pixels)||document.querySelector('dialog[open]'))return
    if(fixed&&inPages)return
    if(inPages||scrollAfterLayout!==null){void scrollFromPage(pixels);return}
    scrollReader(pixels)
}
let holdFrame,penHoldSpeed=0,buttonHoldSpeed=0
globalThis.setPenHold=speed=>{penHoldSpeed=speed;updateHoldScroll()}
globalThis.setButtonHold=speed=>{buttonHoldSpeed=speed;updateHoldScroll()}
function updateHoldScroll(){
    cancelAnimationFrame(holdFrame)
    const speed=buttonHoldSpeed||penHoldSpeed
    if(!speed)return
    let previous=performance.now(),remainder=0
    const animate=now=>{
        remainder+=speed*Math.min(50,Math.max(0,now-previous))/1000
        previous=now
        const pixels=Math.trunc(remainder)
        if(pixels){remainder-=pixels;globalThis.scrollWithPen(pixels)}
        holdFrame=requestAnimationFrame(animate)
    }
    holdFrame=requestAnimationFrame(animate)
}
globalThis.completePageTurn=async(direction,token,swipe)=>{
    if(!swipe)finishSwipe?.()
    const before=position.index+':'+located?.local+':'+(position.part||0)
    const switchToPages=!fixed&&!inPages&&!bookFixed&&!flowPages
    const oldY=position.scrollY
    try{
        if(flowPages){
            noteReadingInput()
            await controller.turnFlow(direction,swipe?.window)
            trackReading(true)
            return
        }
        if(switchToPages){
            const boundary=swipe?swipe.boundary:controller?.scrollBoundary?.(direction)
            inPages=true
            await render(undefined,boundary,false,!!swipe)
        }
        noteReadingInput()
        if(!switchToPages||!controller?.turnedFromScroll)await controller?.step(direction)
        if(!switchToPages)trackReading(true)
        scrollLockedUntil=Math.max(scrollLockedUntil,performance.now()+80)
    }
    finally{
        const changed=switchToPages||flowPages&&oldY!==position.scrollY||before!==position.index+':'+located?.local+':'+(position.part||0)
        autoReading.turned(changed)
        if(token){
            // Android waits for postVisualStateCallback before animating.
            await new Promise(requestAnimationFrame)
            location.href='/reader-turn-ready?token='+token+'&changed='+Number(changed)
        }
    }
}
function applyTheme(remember=false){
    const {paper,ink,image,size,repeat,dark}=backgroundStyle(settings.theme)
    const root=document.documentElement
    root.dataset.dark=String(dark)
    for(const [key,value] of Object.entries({paper,ink,texture:image,'texture-size':size,'texture-repeat':repeat}))
        root.style.setProperty('--'+key,value)
    $('night').setAttribute('aria-pressed',String(darkTheme(settings.theme)))
    syncReadingBars(remember)
}
function syncReadingBars(remember=false,font=false){
    const {paper}=backgroundStyle(settings.theme)
    const menu=Number(!document.body.classList.contains('reading'))
    location.href='/reader-bars?paper='+encodeURIComponent(paper)+'&menu='+menu+'&fullscreen='+Number(!!fixed&&!!imagePrefs?.full)+'&font='+Number(font)+'&auto='+(autoReading.scrolling?'scroll':Number(autoReading.active))+(remember?'&save=1':'')
}
function toggleNight(){
    settings.theme=darkTheme(settings.theme)?settings.dayTheme:settings.nightTheme
    applyTheme(true)
    controller?.style?.()
}
globalThis.readingOptions=(includeSample=false)=>{
    const typography=!fixed&&!bookFixed
    const result={options:settings,defaults,catalog:appearanceCatalog,typography,entry:activeArchiveEntry,bookTitle:$('title').textContent}
    if(typography&&includeSample){
        try{result.sample=speechSample(controller?.speechPosition?.())}catch(error){console.warn(error)}
    }
    return result
}
globalThis.setReadingOrientation=mode=>{screenOrientation=mode}
function applyProgressDisplay(){
    const hidden=settings.progressDisplay==='hidden'
    document.body.classList.toggle('no-compact-progress',hidden)
    document.querySelector('.compact-progress').hidden=hidden
}
globalThis.applyReadingOptions=values=>{
    const next=normalizeOptions({...settings,...values})
    const selectionChanged=next.systemSelection!==settings.systemSelection
    const progressChanged=next.progressDisplay!==settings.progressDisplay
    const marksChanged=next.chapterMarks!==settings.chapterMarks
    const reflow=['face','align','hyphenation',...layoutSettings].some(key=>next[key]!==settings[key])||
        (next.progressDisplay==='hidden')!==(settings.progressDisplay==='hidden')
    const recolor=next.theme!==settings.theme
    const textRecolor=['textColorDay','textColorNight'].some(key=>next[key]!==settings[key])
    const returnChanged=next.returnSeconds!==settings.returnSeconds
    const thresholdChanged=next.returnScrollScreens!==settings.returnScrollScreens
    Object.assign(settings,next)
    if(returnChanged)syncReturnButton()
    if(thresholdChanged)controller?.resetScrollTracking?.()
    if(recolor)applyTheme()
    if(progressChanged)applyProgressDisplay()
    if(reflow&&(controller||rendering))void render()
    else {
        if(recolor||textRecolor||selectionChanged)controller?.style?.()
        if(marksChanged)paintChapterMarks()
        if(progressChanged)paintPages()
    }
}
let citationTitle=''
const drafts=quoteDrafts()
globalThis.sharedPassage=(image=false)=>{
    const text=globalThis.selectedPassage?.()
    const bookmark=image||!text?controller?.selectedBookmark?.():null
    const parts=(image?quoteParts:signedQuote)(text||bookmark?.quote,citationTitle,$('author').textContent)
    if(image&&parts)parts.draft=drafts.capture(bookmarkKey(),bookmark)
    return parts
}
globalThis.saveQuoteCard=id=>{
    if(hasRestoredReadingBackup())return false
    return drafts.save(id,bookmarkKey(),bookmark=>{
        if(bookmark.highlightCfi&&stored(bookmarkKey(),[]).some(item=>
            item.highlightCfi===bookmark.highlightCfi&&item.quote===bookmark.quote))return
        storeBookmark(bookmark)
        refreshHighlights()
    })
}
function heading(title,author,hasTitle=true){
    citationTitle=hasTitle?title:''
    $('title').textContent=title
    $('author').textContent=author
    $('author').hidden=!author
}
function metadataText(value){
    if(typeof value==='string')return value
    if(Array.isArray(value))return value.map(metadataText).filter(Boolean).join(', ')
    if(value && typeof value==='object')return metadataText(value.name??value.ru??value.en??Object.values(value)[0])
    return ''
}
// A separate inert view keeps the current page (including its text selection
// and scroll offset) intact until the gesture is committed.
const sheet=$('turn-sheet')
const turnLayers={leaf:$('leaf'),sheet,shade:$('turn-shade')}
let sheetView,sheetBook,sheetLayout,warmedPage
function pageTarget(direction){
    if(!controller||!located||rendering||sliderPreview)return null
    if(direction>0?atEnd():controller.isAtStart?.())return null
    const index=located.index
    if(fixed)return controller.target?.(direction)??null
    if(flowPages)return {window:controller.flowTarget(direction)}
    if(!inPages&&!bookFixed){
        const boundary=controller.scrollBoundary?.(direction)
        return {flow:true,boundary,at:{...position},direction}
    }
    const page=adjacentPage(book.sections,index,located.local,controller.pageCount(),direction,position.pageAlignment)
    return page&&{page}
}
async function turnFromScroll(view,boundary){
    const target=boundary?.cfi?view.resolveNavigation(boundary.cfi):null
    if(!target)return false
    await view.renderer.goTo(target)
    const {doc,index}=view.renderer.getContents()[0]??{}
    if(!doc||index!==target.index)return false
    await settleReadingFont(doc)
    const anchor=target.anchor?.(doc)
    if(!anchor)return false
    return turnPastVisibleLine(view.renderer,anchor,boundary)
}
function navigateToPosition(view,target){
    const start=resolveReadingPosition(view,target)
    const anchor=start.anchor?doc=>start.anchor(doc)??start.offset:start.offset
    return view.renderer.goTo({index:start.index,anchor})
}
async function renderSheet(target){
    if(fixed)return controller.drawPreview(target,sheet)
    if(!sheetView||sheetLayout!==target.layout){
        sheetView?.close()
        sheetView=null
        const source=sheetBook??=await createBook()
        const view=document.createElement('foliate-view')
        if(bookFixed){source.rendition.spread='none';view.dataset.fixed=''}
        sheet.replaceChildren(view)
        await view.open(source)
        if(!bookFixed){
            configurePaginator(view.renderer,css(false),view.clientWidth,settings)
        }
        view.addEventListener('load',({detail:{doc,index}})=>{
            if(!bookFixed)preparePaginatedDocument(doc,index,false)
            paintStoredQuotes(doc,index,view)
        })
        sheetLayout=target.layout
        sheetView=view
    }
    const view=sheetView,renderer=view.renderer
    const {page,flow,boundary,at,direction}=target
    if(flow&&renderer.pageAlignment){
        renderer.setPageAlignment(0)
        renderer.render()
    }
    if(flow){
        if(!await turnFromScroll(view,boundary)){
            await navigateToPosition(view,at)
            await settleReadingFont(renderer.getContents()[0]?.doc)
            await navigateToPosition(view,at)
            await (direction>0?view.next():view.prev())
        }
    }else{
        const destination={index:page.index,anchor:page.offset}
        if(bookFixed||renderer.getContents()[0]?.index!==page.index){
            await renderer.goTo(destination)
            if(bookFixed){
                await settleVisibleIllustrations(sheet,renderer.getContents().map(item=>item.doc).filter(Boolean))
                return
            }
            const {doc,index}=renderer.getContents()[0]??{}
            if(!doc||index!==page.index)throw Error('Missing page preview')
            await settleReadingFont(doc)
        }
        if(renderer.pageAlignment!==page.alignment){
            renderer.setPageAlignment(page.alignment)
            renderer.render()
        }
        renderer.previewPage(page.offset)
    }
    const docs=renderer.getContents().map(item=>item.doc).filter(doc=>doc?.images.length)
    if(docs.length)await settleVisibleIllustrations(sheet,docs)
}
const prepareSheet=previewQueue(renderSheet)
function prepareTarget(direction){
    if(!controller||!located||rendering||sliderPreview)return null
    const layout=JSON.stringify([paceLayout,settings.theme,settings.textColorDay,settings.textColorNight,
        fixed&&[imageMode(),imagePrefs.split,imagePrefs.trim]])
    if(warmedPage?.layout===layout&&warmedPage.direction===direction)
        return warmedPage
    const target=pageTarget(direction)
    if(!target)return null
    const drawn=flowPages&&controller.drawWindow(target.window)
    const ready=flowPages?Promise.resolve(drawn):
        prepareSheet(target.flow?target:JSON.stringify([layout,target]),{...target,layout})
    const job=warmedPage={layout,direction,target,ready,drawn}
    ready.then(ok=>{if(!ok&&warmedPage===job)warmedPage=null})
    return job
}
let swipeId=0,nativeSwipe
globalThis.turnCover=(id,ok)=>id===swipeId&&!!nativeSwipe?.cover(ok)
globalThis.turnFinished=id=>{if(id===swipeId)nativeSwipe?.close()}

function addSwipes(target,allow=()=>true){
    // Selection must see motion before swipe handling consumes the sequence.
    if(target.nodeType===Node.DOCUMENT_NODE)watchSelection(target,passageSelection,selectionDelay)
    return bindPageSwipe(target,{
        enabled:event=>allow()&&foreground&&!rendering&&controller&&!finishSwipe&&!sliderPreview&&!activePanel&&
            !document.querySelector('dialog[open]')&&!passageSelection.isActive()&&
            !target.getSelection?.()?.toString()&&!(globalThis.visualViewport?.scale>1)&&
            !event.target.closest?.('button,input,textarea,[contenteditable=true]'),
        width:()=>$('stage').clientWidth,
        begin(edge,width){
            const direction=reverseReading()?-edge:edge
            // First horizontal motion is the only trigger for preview layout.
            // Scrolling, reading pauses and cancelled turns never schedule it.
            const preview=prepareTarget(direction)
            if(!preview)return {move(){},release(commit){if(commit&&direction>0)requestTurn(direction)}}
            const reader=controller
            const commit=loaded=>{
                if(reader!==controller||rendering)return
                reader.resetScrollTracking?.()
                scrollLockedUntil=performance.now()+100
                return globalThis.completePageTurn(direction,0,loaded?preview.target:null)
            }
            const done=()=>{finishSwipe=null;nativeSwipe=null}
            const fallback=()=>slidePage(turnLayers,width,edge,preview.ready,commit,done,!!fixed?.comic)
            let drag
            if(preview.drawn&&document.body.classList.contains('reading')&&
                    !matchMedia('(prefers-reduced-motion: reduce)').matches){
                const url='/reader-swipe?id='+(++swipeId)
                drag=nativeSwipe=coveredTurn({
                    start:()=>{location.href=url+'&edge='+edge},
                    show:()=>{turnLayers.leaf.style.opacity='0';sheet.style.visibility='visible'},
                    restore:()=>{turnLayers.leaf.style.opacity='';sheet.style.visibility='hidden'},
                    commit:()=>commit(true),
                    release:ok=>{location.href=url+'&commit='+Number(ok)},
                    done,fallback
                })
            }else drag=fallback()
            finishSwipe=drag.close
            return drag
        }
    })
}
function addPageScroll(target){
    const horizontal=addSwipes(target)
    let gesture,last=0
    const end=()=>{
        if(!gesture)return
        gesture.ended=true
        gesture.release?.()
        gesture=null
    }
    target.addEventListener('touchstart',event=>{
        end()
        const touch=event.touches[0]
        if(event.touches.length===1)gesture={id:touch.identifier,x:touch.screenX,y:touch.screenY,lastY:touch.screenY}
    },{passive:true})
    target.addEventListener('touchcancel',end)
    target.addEventListener('touchmove',event=>{
        if(event.touches.length!==1){end();return}
        const touch=event.touches[0]
        if(!gesture||touch.identifier!==gesture.id)return
        if(!gesture.dragging){
            const dy=Math.abs(touch.screenY-gesture.y),dx=Math.abs(touch.screenX-gesture.x)
            if(dy<12||dy<=dx*1.25||passageSelection.isActive()||target.getSelection?.()?.toString()||
                activePanel||document.querySelector('dialog[open]'))return
        }
        if(event.cancelable)event.preventDefault()
        if(performance.now()>=scrollLockedUntil){
            gesture.dragging=true
            void scrollFromPage(gesture.lastY-touch.screenY,gesture)
        }
        gesture.lastY=touch.screenY
    },{capture:true,passive:false})
    target.addEventListener('touchend',event=>{
        if(gesture?.dragging){
            if(event.cancelable)event.preventDefault()
            event.stopImmediatePropagation()
            last=Date.now()
        }
        end()
    },{capture:true,passive:false})
    return ()=>horizontal()||Date.now()-last<350
}
function tapDirection(x){
    return tapPageDirection(x,settings.tapZones,reverseReading(),settings.tapZoneLeftWidth/100,settings.tapZoneRightWidth/100,
        settings.tapZoneNextWidth/100,settings.tapZonePreviousWidth/100)
}
function tapPageAt(x,event,index){
    const direction=tapDirection(x)
    if(direction&&speechActive){
        if(!event||!Number.isInteger(index))return
        const doc=event.target.ownerDocument
        const range=speechParagraph(doc,event.target)
        if(!range)return
        speechFollow.clear()
        tappedSpeech={doc,index,range}
        location.href='/reader-speech?action=paragraph'
    }
    else if(direction)requestTurn(direction)
    else toggleControls()
}
const selectionDelay=Number(new URLSearchParams(location.search).get('hold'))||500
function prepareReadingDocument(doc){
    doc.documentElement.style.setProperty('-webkit-tap-highlight-color','transparent')
    setTextLanguage(doc)
    prepareIllustrations(doc)
}
function preparePaginatedDocument(doc,index,interactive){
    prepareReadingDocument(doc)
    if(hasContinuation&&doc.body&&index===book.sections.findLastIndex(section=>section.linear!=='no'))
        appendSeriesContinuation(doc.body,interactive)
}
function frameActions(doc,swiped,index){
    if(!bookFixed)connectFontGesture(doc)
    let dismissedSelection=false
    doc.addEventListener('pointerdown',()=>{
        dismissedSelection=passageSelection.dismiss()
    },{capture:true,passive:true})
    const illustration=event=>!bookFixed&&event.target.closest?.('img,svg.readex-illustration')
    const openImage=(event,image)=>{
        if(!image||!showIllustration(image))return false
        event.preventDefault()
        event.stopImmediatePropagation()
        return true
    }
    doc.addEventListener('keydown',event=>{
        if((event.key==='Enter'||event.key===' ')&&!event.target.closest?.('a[href]'))openImage(event,illustration(event))
    })
    doc.addEventListener('click',event=>{
        const selection=doc.getSelection()
        if(!dismissedSelection&&selection?.type!=='Range')return
        if(!passageSelection.isActive())selection?.removeAllRanges()
        event.preventDefault()
        event.stopImmediatePropagation()
    },{capture:true})
    doc.addEventListener('click',e=>{
        if(swiped?.())return
        if(dismissPanel()){
            e.preventDefault()
            e.stopImmediatePropagation()
            return
        }
        if(e.target.closest?.('a[href]'))return
        if(openImage(e,illustration(e)))return
        const quote=quoteAtPoint(doc,e.clientX,e.clientY)
        if(quote){
            e.preventDefault()
            e.stopImmediatePropagation()
            showBookmarks(quote)
            return
        }
        const frame=doc.defaultView?.frameElement
        const viewport=$('stage').getBoundingClientRect()
        const x=(e.clientX+(frame?.getBoundingClientRect().left??viewport.left)-viewport.left)/viewport.width
        tapPageAt(x,e,index)
    })
}
function emptyStage(){ $('stage').replaceChildren() }
function mountReaderLayer(layer){
    const stage=$('stage')
    if(stage.firstElementChild)layer.classList.add('preparing-reader')
    stage.append(layer)
}

async function paginated(at,boundary,opening){
    const view=document.createElement('foliate-view')
    const pageLayout=paceLayout
    let restoredAlignment=0
    if(!boundary&&!bookFixed&&at.pageLayout===pageLayout)restoredAlignment=at.pageAlignment??0
    if(bookFixed)view.dataset.fixed=''
    mountReaderLayer(view)
    if(bookFixed)book.rendition.spread='none'
    await view.open(book)
    view.addEventListener('link',e=>{e.preventDefault();openPreview(e.detail.href,e.detail.a.textContent)})
    view.addEventListener('external-link',e=>{e.preventDefault();openPreview(e.detail.href_,e.detail.a.textContent)})
    view.addEventListener('load',({detail:{doc,index}})=>{
        if(bookFixed)doc.documentElement.style.setProperty("-webkit-tap-highlight-color","transparent")
        else{
            preparePaginatedDocument(doc,index,true)
            if(restoredAlignment&&index===at.index){
                view.renderer.setPageAlignment(restoredAlignment)
                restoredAlignment=0
            }
        }
        paintStoredQuotes(doc,index,view)
        frameActions(doc,bookFixed?addSwipes(doc):addPageScroll(doc),index)
    })
    view.renderer.addEventListener('turn-request',e=>{
        e.preventDefault()
        if(passageSelection.isActive()||view.renderer.getContents().some(({doc})=>doc?.getSelection()?.type==='Range'))return
        requestTurn(e.detail.direction)
    })
    view.addEventListener('relocate',({detail})=>{
        if(!view.isConnected||view.hasAttribute('data-replacing')||!bookFixed&&!inPages)return
        const current=detail.index
        if(!Number.isInteger(current)||current<0)return
        const local=detail.page??0
        const next={index:current,offset:detail.pages>1?local/(detail.pages-1):0,cfi:detail.cfi}
        if(!bookFixed){
            next.pageLayout=pageLayout
            next.pageAlignment=view.renderer.pageAlignment
        }
        report(next,local,detail.pages,detail.range)
    })
    if(!bookFixed){
        configurePaginator(view.renderer,css(false),view.clientWidth,settings)
        watchSelection(view,passageSelection,selectionDelay,()=>view.renderer.getContents()[0]?.doc)
        const swiped=addPageScroll(view)
        view.addEventListener('click',event=>{
            if(swiped()||passageSelection.isActive()||dismissPanel())return
            const stage=$('stage').getBoundingClientRect()
            tapPageAt((event.clientX-stage.left)/stage.width)
        })
    }
    const goToPosition=target=>navigateToPosition(view,target)
    const turnedFromScroll=await turnFromScroll(view,boundary)
    let reflowSource=null
    if(!turnedFromScroll){
        await goToPosition(at)
        const {doc,index}=view.renderer.getContents()[0]??{}
        await settleReadingFont(doc)
        // Keep the first visible passage at the top when typography changes.
        // Simply opening its new page walks backwards on every profile switch.
        let aligned=false
        if(!opening&&!boundary&&!bookFixed&&doc&&at.index===index&&at.offset>0&&
            at.pageLayout&&at.pageLayout!==pageLayout&&at.cfi){
            const line=resolveReadingPosition(view,at).anchor?.(doc)
            if(line?.collapse){
                line.collapse(true)
                aligned=await view.renderer.alignPageAt(line,1)
                // A wrapped line may start a few words earlier. Reuse the initial
                // anchor for subsequent size changes only while still on this page.
                if(aligned)reflowSource={original:at,visible:position.cfi}
            }
        }
        if(!aligned)await goToPosition(at)
    }
    if(opening&&await settleVisibleIllustrations($('stage'),view.renderer.getContents().map(({doc})=>doc)))
        await goToPosition(at)
    return {
        turnedFromScroll,
        pageCount:()=>bookFixed?1:view.renderer.textPages,
        reflowPosition:()=>reflowSource&&reflowSource.visible===position.cfi?reflowSource.original:position,
        selectionMarker:(range,anchor)=>{
            const item=view.renderer.getContents().find(entry=>entry.doc===range.startContainer.ownerDocument)
            if(!item)return
            try{
                return {index:item.index,range:view.getCFI(item.index,range),anchor:anchor&&view.getCFI(item.index,anchor)}
            }catch{}
        },
        step:d=>d<0?view.prev():view.next(),
        chapterDistance(anchor){
            const doc=view.renderer.getContents().find(item=>item.index===located?.index)?.doc
            if(!doc)return
            const target=anchor(doc)
            if(target===0)return -located.local
            if(!target)return
            const page=view.renderer.pageForAnchor(target)
            if(page!=null)return page-located.local
        },
        goto:href=>view.goTo(href),
        goToPosition,
        previewPage({index,local,count}){
            if(bookFixed||view.renderer.getContents()[0]?.index!==index)return false
            view.renderer.previewPage(count>1?local/(count-1):0)
            return true
        },
        goToPage:({index,local,count})=>view.renderer.goTo({index,anchor:count>1?local/(count-1):0}),
        ...(bookFixed?{isAtStart:()=>located?.index===0}:{isAtStart:()=>view.renderer.atStart,isAtEnd:()=>view.renderer.atEnd}),
        speechFrame:index=>{
            const doc=view.renderer.getContents().find(item=>item.index===index)?.doc
            if(doc)return {doc,nav:view,reveal:range=>{
                const page=view.renderer.pageForAnchor(range)
                if(page!=null&&page!==view.renderer.page-1)return view.renderer.scrollToAnchor(range)
            }}
        },
        speechPosition:()=>{
            const location=view.lastLocation
            if(!location)return null
            const {index,range}=location
            const doc=range?.startContainer.ownerDocument??view.renderer.getContents().find(item=>item.index===index)?.doc
            return {index,doc,range}
        },
        selectedBookmark:()=>{
            for(const {index=located?.index,doc} of view.renderer.getContents()){
                const excerpt=selectedExcerpt(doc)
                if(excerpt&&index!=null)return excerptBookmark(view,index,excerpt,position.offset,located?.local)
            }
        },
        refreshHighlights:()=>{
            for(const {index=located?.index,doc} of view.renderer.getContents())paintStoredQuotes(doc,index,view)
        },
        style:()=>view.renderer.setStyles?.(css(false)),
        close:()=>view.close(),
    }
}
function positionTarget(at){
    const index=Math.max(0,Math.min(book.sections.length-1,Number.isInteger(at.index)?at.index:0))
    const offset=Number.isFinite(at.offset)?Math.max(0,Math.min(1,at.offset)):0
    if(bookFixed||book.sections[index].linear!=='no')return {index,offset}
    return {index:Math.max(0,book.sections.findIndex(s=>s.linear!=='no')),offset:0}
}
function resolveReadingPosition(view,target){
    const start=positionTarget(target)
    if(target.cfi){
        try{
            const resolved=view.resolveCFI(target.cfi)
            if(resolved?.index===start.index&&typeof resolved.anchor==='function'){
                start.anchor=doc=>{
                    try{return resolved.anchor(doc)}catch{return null}
                }
            }
        }catch{}
    }
    return start
}
async function settleReadingFont(doc){
    if(!doc?.fonts||doc.fonts.status==='loaded')return
    let timer
    try{await Promise.race([doc.fonts.ready,new Promise(resolve=>{timer=setTimeout(resolve,1200)})])}
    finally{clearTimeout(timer)}
}

async function continuous(at,opening,sectionHeights){
    const sections=book.sections
    const canvas=document.createElement('div')
    canvas.className='scroll'
    mountReaderLayer(canvas)
    const content=document.createElement('div')
    content.className='reading-flow'
    canvas.append(content)
    const swiped=addSwipes(canvas)
    const tracking=trackFastScroll(canvas)
    const speechScroll=createSpeechScroll(canvas,content)
    const scrollLayout=paceLayout
    const nav=document.createElement('foliate-view');nav.book=book
    const chapters=[], active=new Map(), readingOrder=[]
    let pageWindow,lastTurn,seekCache
    function endSeek(){
        if(!seekCache)return
        seekCache=null
        sheet.style.visibility=''
        canvas.style.visibility=''
    }
    function seekPage(index,local,y){
        const source=active.get(located?.index)?.frame?.contentDocument
        if(!source?.body)return false
        warmedPage=null
        seekCache??={}
        const entry=active.get(index)
        const offset=y??entry?.layout?.cuts[local]
        const ok=entry?.ready&&offset!=null
            ?drawWindow(windowAt(chapters[index].offsetTop+offset))
            :drawSeekPage(sheet,source,seekCache,book.sections[index],numbers.hints?.[index],local,settings.block)
        if(ok){
            canvas.style.visibility='hidden'
            sheet.style.visibility='visible'
        }
        return ok
    }
    function clearWindow(){
        pageWindow=lastTurn=null
        canvas.style.clipPath=''
    }
    function edge(y,forward){
        for(const [index,entry] of active){
            if(!entry.layout)continue
            const top=chapters[index].offsetTop
            if(y>=top&&y<top+entry.layout.height)
                return top+flowBreak(entry.layout.lines,y-top,forward)
        }
        return y
    }
    function adjacentCut(y,direction){
        if(numbers.flow)return alignedEdge(numbers.flow.cuts,y,direction)
        for(const [index,entry] of active){
            if(!entry.layout)continue
            const top=chapters[index].offsetTop
            const cut=alignedEdge(entry.layout.cuts,y-top,direction)
            if(cut!=null)return top+cut
        }
    }
    function windowAt(top,end){
        const h=canvas.clientHeight
        top=Math.max(0,Math.min(canvas.scrollHeight-h,top))
        end=Math.min(top+h,end??adjacentCut(top,1)??edge(top+h,true))
        if(end<=top+1)end=top+h
        return {top,end,clip:end<top+h?'inset(0 0 '+(top+h-end)+'px 0)':''}
    }
    function flowTarget(direction){
        const y=canvas.scrollTop,h=canvas.clientHeight
        if(lastTurn&&direction!==lastTurn.direction&&Math.abs(lastTurn.to.top-y)<1)return lastTurn.from
        if(direction>0){
            let next=pageWindow?.end??adjacentCut(y,1)??edge(y+h,true)
            if(next<=y+1)next=y+h
            return windowAt(next)
        }
        const previous=adjacentCut(y,-1)
        if(previous!=null)return windowAt(previous,y)
        const bottom=edge(y,false)
        const top=edge(bottom-h,false)
        return windowAt(top>=y-1?y-h:top,bottom)
    }
    function showWindow(target){
        canvas.scrollTop=target.top
        canvas.style.clipPath=target.clip
        pageWindow=target
    }
    function drawWindow(target){
        const parts=[]
        // offsetTop is rounded to a CSS pixel. WebView instead snaps the
        // iframe origin and scroll position separately to physical pixels.
        const origin=canvas.getBoundingClientRect().top
        const delta=Math.round(canvas.scrollTop*devicePixelRatio)-Math.round(target.top*devicePixelRatio)
        for(const entry of active.values()){
            if(!entry.ready)continue
            const rect=entry.frame.getBoundingClientRect()
            const offset=(Math.round((rect.top-origin)*devicePixelRatio)+delta)/devicePixelRatio
            if(offset>=canvas.clientHeight||offset+rect.height<=0)continue
            parts.push({doc:entry.frame.contentDocument,offset})
        }
        return drawFlowSheet(sheet,parts,canvas.clientHeight,target.clip)
    }
    function turnFlow(direction,target=flowTarget(direction)){
        tracking.reset()
        speechScroll.stop()
        const from=pageWindow??windowAt(canvas.scrollTop,canvas.scrollTop+canvas.clientHeight)
        showWindow(target)
        lastTurn={direction,from,to:target}
        capture()
    }
    let closed=false,anchoring=true,captureQueued=false,jumpId=0,jumpTarget,retainedChapter
    const observer=new IntersectionObserver(events=>{
        if(closed||canvas.hasAttribute('data-replacing')||!foreground||document.hidden||!canvas.clientHeight)return
        for(const event of events){
            const index=Number(event.target.dataset.index)
            const bounds=event.target.getBoundingClientRect(), viewport=canvas.getBoundingClientRect()
            if(!event.target.hidden&&bounds.bottom>viewport.top-1400&&bounds.top<viewport.bottom+1400)
                load(index).catch(displayChapterError)
            else if(index!==jumpTarget)unload(index)
        }
    },{root:canvas,rootMargin:'1400px 0px'})
    for(const [index,section] of book.sections.entries()){
        const el=document.createElement('section');el.className='chapter';el.dataset.index=index
        const height=section.linear==='no'?0:sectionHeights[index]??Math.max(240,Math.min(15000,(section.size||4000)/12))
        el.style.minHeight=height+'px'
        if(section.linear==='no')el.hidden=true
        else readingOrder.push(index)
        chapters.push(el);content.append(el)
    }
    if(hasContinuation)appendSeriesContinuation(content)
    function displayChapterError(error){
        console.error(error)
    }
    function applyHeight(index,height,frame){
        const host=chapters[index]
        if(!host||!height)return
        const before=canvas.scrollTop
        const oldHeight=host.offsetHeight
        const beforeViewport=oldHeight>0&&host.offsetTop+oldHeight<=before+1
        if(frame)frame.style.height=height+'px'
        host.style.minHeight=height+'px'
        if(!hasContinuation&&index===readingOrder.at(-1)){
            const screen=canvas.clientHeight
            // Until the book-wide cuts are known, reserve enough space to
            // restore a page starting near the bottom of the last section.
            const last=numbers.flow?numbers.flow.cuts.at(-2)-numbers.flow.origins[index]:
                numbers.joinSections?height-1:
                active.get(index)?.layout?.cuts.at(-2)??(Math.ceil(height/screen)-1)*screen
            if(screen)canvas.style.paddingBottom=Math.ceil(Math.max(0,last+screen-height))+'px'
        }
        // Earlier chapters can finish loading after a jump, while the visible chapter stays the same.
        if(beforeViewport&&host.offsetHeight!==oldHeight){
            const delta=host.offsetHeight-oldHeight
            if(pageWindow&&Math.abs(pageWindow.top-before)<1){
                // Shift the exact CSS anchor, avoiding cumulative device-pixel
                // rounding as the placeholders before this chapter are sized.
                pageWindow={...pageWindow,top:pageWindow.top+delta,end:pageWindow.end+delta}
                lastTurn=null
                canvas.scrollTop=pageWindow.top
            }else canvas.scrollTop=before+delta
        }
        if(Math.abs(canvas.scrollTop-before)>1){
            tracking.reset()
            resetReadingInterval()
        }
    }
    const finalChapter=readingOrder.at(-1)
    if(sectionHeights[finalChapter])applyHeight(finalChapter,sectionHeights[finalChapter])
    function load(index){
        if(index===retainedChapter)retainedChapter=undefined
        if(active.has(index))return active.get(index).promise
        const entry={};active.set(index,entry)
        entry.promise=(async()=>{
            const section=sections[index],host=chapters[index]
            const src=await section.load()
            if(closed||active.get(index)!==entry){if(!active.has(index))section.unload?.();return}
            const frame=document.createElement('iframe')
            frame.title=t('section_number',index+1)
            frame.setAttribute('sandbox','allow-same-origin');frame.scrolling='no'
            frame.style.height=host.offsetHeight+'px'
            frame.style.visibility='hidden'
            entry.frame=frame
            await new Promise((resolve,reject)=>{
                entry.resolve=resolve
                frame.addEventListener('load',()=>{
                    if(closed||active.get(index)!==entry){resolve();return}
                    const doc=frame.contentDocument
                    if(!doc?.body){reject(Error(t('section_not_loaded',index+1)));return}
                    try{
                        prepareReadingDocument(doc)
                        const style=doc.createElementNS('http://www.w3.org/1999/xhtml','style')
                        style.textContent=css(true);doc.head?.append(style);entry.style=style
                        paintStoredQuotes(doc,index,nav)
                        tracking.connect(doc)
                        frameActions(doc,addSwipes(doc),index)
                        for(const tag of doc.querySelectorAll('meta[http-equiv]'))if(tag.httpEquiv.toLowerCase()==='refresh')tag.remove()
                        doc.addEventListener('click',e=>{
                            const link=e.target.closest?.('a[href]')
                            if(!link)return
                            e.preventDefault()
                            const raw=link.getAttribute('href')
                            const href=section.resolveHref?.(raw)??raw
                            openPreview(href,link.textContent)
                        })
                        const resize=()=>{
                            if(closed||canvas.hasAttribute('data-replacing')||active.get(index)!==entry)return
                            const measured=Math.max(60,doc.body.getBoundingClientRect().height)
                            const h=numbers.joinSections?Math.ceil(measured):measured
                            const screen=canvas.clientHeight
                            if(flowPages&&screen&&(entry.layout?.height!==h||entry.layout?.screen!==screen)){
                                entry.layout=lineLayout(doc,h,screen)
                                if(!numbers.joinSections){
                                    numbers.hints??=[]
                                    numbers.hints[index]=measureHints(doc,entry.layout.cuts)
                                }
                            }
                            applyHeight(index,h,frame)
                            if(screen&&!pdfOriginal)numbers.update(index,entry.layout?entry.layout.cuts.length-1:Math.max(1,Math.ceil(h/screen)))
                            capture()
                        }
                        entry.measure=resize
                        entry.resize=new ResizeObserver(resize);entry.resize.observe(doc.body);resize()
                        entry.ready=true
                        frame.style.visibility=''
                        resolve()
                    }catch(error){reject(error)}
                },{once:true})
                frame.src=src;host.append(frame)
            })
        })().catch(error=>{
            if(active.get(index)===entry&&!closed){chapters[index].textContent=t('read_section_failed',index+1)}
            throw error
        })
        return entry.promise
    }
    function unload(index){
        const entry=active.get(index)
        if(!entry)return
        // Keep the Range alive while the selected chapter is outside the scroll buffer.
        if(!closed&&entry.frame&&passageSelection.rangeFor(entry.frame.contentDocument)){
            retainedChapter=index
            return
        }
        active.delete(index);entry.resize?.disconnect();entry.frame?.remove();entry.resolve?.()
        if(entry.frame)sections[index].unload?.()
    }
    async function jump(target){
        speechScroll.stop()
        const index=Math.max(0,Math.min(chapters.length-1,target.index??0)),host=chapters[index]
        const sequence=++jumpId
        anchoring=true
        jumpTarget=index
        host.hidden=false
        try{
            await load(index)
            if(closed||sequence!==jumpId)return
            let y
            if(target.local!=null)y=target.y??active.get(index)?.layout?.cuts[target.local]??target.local*canvas.clientHeight
            else if(target.scrollLayout===scrollLayout&&target.scrollHeight===host.offsetHeight)y=target.scrollY
            if(!Number.isFinite(y)){
                const doc=active.get(index)?.frame?.contentDocument
                const anchor=doc&&typeof target.anchor==='function'?target.anchor(doc):null
                const rect=anchor?.getBoundingClientRect?.()
                if(rect)y=rect.top-(target.anchorInset??0)
            }
            if(!Number.isFinite(y))y=restoredFlowTop(target,host.offsetHeight,active.get(index)?.layout?.cuts)
            if(flowPages)clearWindow()
            const top=host.offsetTop+Math.max(0,y)
            if(flowPages&&(top===0||target.local!=null||target.fitted||target.layout==='pages'))
                showWindow(windowAt(top))
            else canvas.scrollTop=top
        }finally{
            if(!closed&&sequence===jumpId){endSeek();jumpTarget=null;anchoring=false;capture()}
        }
    }
    function capture(){
        if(closed||anchoring||!canvas.clientHeight||canvas.hasAttribute('data-replacing'))return
        if(!readingOrder.length)return
        let lo=0,hi=readingOrder.length-1
        while(lo<hi){
            const mid=Math.ceil((lo+hi)/2)
            if(chapters[readingOrder[mid]].offsetTop<=canvas.scrollTop+1)lo=mid
            else hi=mid-1
        }
        const current=readingOrder[lo],host=chapters[current], y=Math.max(0,canvas.scrollTop-host.offsetTop)
        const scrollHeight=host.offsetHeight
        const offset=Math.min(1,y/Math.max(1,scrollHeight))
        const doc=active.get(current)?.frame?.contentDocument
        let cfi,anchorInset,wordAnchor
        if(doc?.body && y<scrollHeight){
            for(const x of [settings.inline+4,settings.inline+20,settings.inline+45,settings.inline+90]){
                const range=doc.caretRangeFromPoint?.(x,y+4)
                if(range?.startContainer.nodeType!==3)continue
                try{
                    wordAnchor=range
                    cfi=nav.getCFI(current,range)
                    const rect=range.getBoundingClientRect()
                    if(rect.height)anchorInset=rect.top-y
                }catch{}
                break
            }
        }
        const screen=Math.max(1,canvas.clientHeight)
        const boundary=Math.round(y/screen)*screen
        const cuts=active.get(current)?.layout?.cuts
        const offsetY=pageWindow?pageWindow.top-host.offsetTop:y
        const local=numbers.flow?numbers.flow.localAt(current,offsetY):
            cuts?locateLinePage(cuts,offsetY):(Math.abs(y-boundary)<1?boundary:y)/screen
        report({index:current,offset,cfi,anchorInset,scrollLayout,scrollHeight,scrollY:Math.max(0,offsetY),
            fitted:pageWindow?true:undefined},local,undefined,wordAnchor)
    }
    async function goto(href){
        const resolved=await nav.resolveNavigation(href)
        return resolved&&Number.isInteger(resolved.index)&&resolved.index>=0?jump(resolved):Promise.resolve()
    }
    canvas.addEventListener('scroll',()=>{
        if(canvas.hasAttribute('data-replacing'))return
        // turnFlow and jump already captured the anchor synchronously.
        if(pageWindow){
            if(Math.abs(canvas.scrollTop-pageWindow.top)<1)return
            clearWindow()
        }
        tracking.move()
        if(!anchoring)settleScrollPace()
        if(sliderPreview||autoReading.active&&Date.now()-lastSave<250)return
        if(!captureQueued){captureQueued=true;requestAnimationFrame(()=>{captureQueued=false;capture()})}
    },{passive:true})
    canvas.addEventListener('click',event=>{
        if(swiped()||dismissPanel())return
        const rect=canvas.getBoundingClientRect()
        tapPageAt((event.clientX-rect.left)/rect.width)
    })
    function goToPosition(target){
        const resolved=resolveReadingPosition(nav,target)
        if(resolved.index===target.index){
            const {scrollLayout,scrollHeight,scrollY,anchorInset}=target
            Object.assign(resolved,{scrollLayout,scrollHeight,scrollY,anchorInset,fitted:target.fitted,layout:target.layout})
        }
        return jump(resolved)
    }
    function scrollBoundary(direction){
        const top=canvas.scrollTop, bottom=top+canvas.clientHeight
        const visible=[...active.entries()].filter(([index,entry])=>{
            const host=chapters[index]
            return entry.ready&&host.offsetTop<bottom&&host.offsetTop+host.offsetHeight>top
        }).sort(([a],[b])=>direction*(b-a))
        for(const [index,entry] of visible){
            const host=chapters[index]
            const from=Math.max(0,top-host.offsetTop),to=Math.min(host.offsetHeight,bottom-host.offsetTop)
            const range=visibleLineAnchor(entry.frame.contentDocument,from,to,direction)
            if(range){try{return {cfi:nav.getCFI(index,range),direction}}catch{}}
        }
        return null
    }
    function visibleWords(){
        const top=canvas.scrollTop,bottom=top+canvas.clientHeight
        let words=0
        for(const [index,entry] of active){
            const host=chapters[index]
            if(!entry.ready||host.offsetTop>=bottom||host.offsetTop+host.offsetHeight<=top)continue
            const doc=entry.frame.contentDocument
            const width=doc?.documentElement?.clientWidth
            if(!width)continue
            const first=doc.caretRangeFromPoint?.(1,Math.max(1,top-host.offsetTop+1))
            const last=doc.caretRangeFromPoint?.(width-1,Math.min(host.offsetHeight,bottom-host.offsetTop)-1)
            words+=wordsBetween(first,last)??0
        }
        return words
    }
    function visibleChapters(){
        const from=canvas.scrollTop,to=from+canvas.clientHeight
        return readingOrder.filter(index=>{
            const host=chapters[index]
            return host.offsetTop<to&&host.offsetTop+host.offsetHeight>from
        })
    }
    function loadVisible(indices=visibleChapters()){
        return Promise.all(indices.map(index=>load(index).catch(displayChapterError)))
    }
    const initial=positionTarget(at)
    await load(initial.index)
    const first=active.get(initial.index)
    await settleReadingFont(first?.frame?.contentDocument)
    first?.measure()
    await goToPosition(at)
    const visible=visibleChapters()
    await loadVisible(visible)
    await goToPosition(at)
    if(opening){
        const entries=visible.map(index=>active.get(index))
        if(await settleVisibleIllustrations(canvas,entries.map(entry=>entry?.frame?.contentDocument))){
            for(const entry of entries)entry?.measure?.()
            await goToPosition(at)
        }
    }
    for(const host of chapters)observer.observe(host)
    return {
        scrollBoundary,visibleWords,flowTarget,turnFlow,drawWindow,
        releaseSelection:()=>{
            if(retainedChapter===undefined)return
            const index=retainedChapter
            retainedChapter=undefined
            if(index!==jumpTarget)unload(index)
        },
        restoreSelection:marker=>{
            const doc=active.get(marker.index)?.frame?.contentDocument
            if(!doc)return
            try{
                const resolve=cfi=>cfi&&nav.resolveCFI(cfi)?.anchor?.(doc)
                const range=resolve(marker.range),anchor=resolve(marker.anchor)
                if(range&&!range.collapsed&&(!marker.anchor||anchor))return {doc,range,anchor}
            }catch{}
        },
        chapterDistance(anchor){
            const index=located.index,doc=active.get(index)?.frame?.contentDocument
            if(!doc)return
            const target=anchor(doc)
            const inset=chapters[index].offsetTop-canvas.scrollTop
            if(target===0)return inset
            if(target)return inset+target.getBoundingClientRect().top-2
        },
        goto,
        goToPosition,
        loadVisible,
        previewPage({index,local,y}){
            if(flowPages){
                try{return seekPage(index,local,y)}
                catch(error){endSeek();console.warn(error);return false}
            }
            if(!active.get(index)?.ready)return false
            const cuts=active.get(index).layout?.cuts
            const top=chapters[index].offsetTop+(cuts?.[local]??local*canvas.clientHeight)
            if(cuts)showWindow(windowAt(top))
            else canvas.scrollTop=top
            return true
        },
        goToPage:jump,
        capturePosition:capture,
        isAtStart:()=>canvas.scrollTop<=1,
        isAtEnd:()=>!!active.get(readingOrder.at(-1))?.ready&&canvas.scrollHeight-canvas.scrollTop-canvas.clientHeight<=2,
        beginScroll:()=>{clearWindow();return scrollMotion(canvas,content)},
        scrollByPen:(pixels,track)=>{if(track)tracking.input();canvas.scrollTop+=pixels},
        resetScrollTracking:tracking.reset,
        stopSpeechScroll:speechScroll.stop,
        speechFrame:index=>{
            const item=active.get(index)
            const doc=item?.ready&&item.frame?.contentDocument
            if(doc)return {doc,nav,reveal:(range,live,returning)=>{
                const rect=range.getClientRects()[0]
                if(!rect)return
                const y=chapters[index].offsetTop+rect.top
                const available=canvas.clientHeight-(live?document.querySelector('footer').offsetHeight:0)
                speechScroll.reveal(y,rect.height,available,live&&speechPlaying,returning)
            }}
        },
        speechPosition:()=>{
            capture()
            const bottom=canvas.scrollTop+canvas.clientHeight
            for(const index of readingOrder){
                const host=chapters[index]
                if(host.offsetTop+host.offsetHeight<=canvas.scrollTop)continue
                if(host.offsetTop>=bottom)break
                const doc=active.get(index)?.frame?.contentDocument
                const range=visibleSpeechStart(doc,Math.max(0,canvas.scrollTop-host.offsetTop),bottom-host.offsetTop)
                if(range)return {index,doc,range}
            }
            const index=readingOrder.find(index=>chapters[index].offsetTop>=bottom)
            return index==null?null:{index}
        },
        selectedBookmark:()=>{
            for(const [index,entry] of active){
                const excerpt=selectedExcerpt(entry.frame?.contentDocument)
                if(!excerpt)continue
                const top=Math.max(0,excerpt.anchor.getBoundingClientRect().top)
                const offset=Math.min(1,top/Math.max(1,chapters[index].offsetHeight))
                const local=numbers.flow?.localAt(index,top)??top/Math.max(1,canvas.clientHeight)
                return excerptBookmark(nav,index,excerpt,offset,Math.floor(local))
            }
        },
        refreshHighlights:()=>{
            for(const [index,item] of active)paintStoredQuotes(item.frame?.contentDocument,index,nav)
        },
        layoutReady(){
            applyHeight(finalChapter,sectionHeights[finalChapter])
            if(pageWindow)showWindow(windowAt(pageWindow.top))
            capture()
        },
        applyHeight:(index,height)=>{if(!active.get(index)?.ready)applyHeight(index,height)},
        style:()=>{
            const frame=sheet.querySelector('iframe.flow-sheet')
            if(frame)frame.source=null
            for(const item of active.values())if(item.style)item.style.textContent=css(true)
        },
        close:()=>{closed=true;endSeek();speechScroll.stop();observer.disconnect();for(const index of active.keys())unload(index)},
    }
}

let imagePrefs,imageSeriesKey,imageCache,detectedMode
const imageMode=()=>imagePrefs?.mode||detectedMode
const mangaMode=()=>!!fixed&&imageMode()==='manga'
const reverseReading=()=>fixed?mangaMode():book?.dir==='rtl'
const imageStrip=()=>imageMode()==='strip'
const imageSettingKey=()=>'image-mode:'+key
const imagePages=()=>!['scroll','strip'].includes(imageMode())
const visibleImages=()=>!!fixed&&!!controller&&!rendering&&!sliderPreview&&!activePanel&&
    !document.querySelector('dialog[open]')&&!finishSwipe
async function setupImages(){
    imageCache=pageImages(fixed)
    const series=decodeURIComponent(encodedSeries||'')||fixed.series
    imageSeriesKey=series&&fixed.comic?'image-series:'+series:null
    imagePrefs=stored(imageSettingKey(),null)??(imageSeriesKey&&stored(imageSeriesKey,null))??{}
    if(fixed.comic){
        const samples=await Promise.all(Array.from({length:Math.min(3,fixed.count)},(_,i)=>imageCache.get(i)))
        const ratios=samples.filter(Boolean).map(page=>page.img.naturalHeight/page.img.naturalWidth)
        detectedMode=detectMode(fixed.manga,ratios)
    }else detectedMode=position.layout==='pages'?'pages':'scroll'
    inPages=imagePages()
}
function imageControls(){
    const enabled=!!fixed
    $('image-options').hidden=!enabled
    $('image-options').querySelector('span').textContent=enabled?t('layout_'+imageMode()):''
    document.body.classList.toggle('image-full',enabled&&!!imagePrefs.full)
    if(enabled)for(const button of document.querySelectorAll('[data-image-mode]')){
        const name=button.dataset.imageMode
        const documentMode=['scroll','pages'].includes(name)
        button.hidden=fixed.comic?documentMode:!documentMode
        const selected=imageMode()
        button.setAttribute('aria-pressed',String(!button.hidden&&selected===name))
    }
}
function describeImageMode(mode){
    const info=$('mode-explanation')
    info.hidden=!mode
    if(mode)info.textContent=t('mode_'+mode+'_hint')
}
function openImageOptions(){
    imageControls()
    describeImageMode(fixed.comic?imageMode():null)
    $('image-trim').checked=!!imagePrefs.trim
    $('image-split').checked=imagePrefs.split!==false
    $('image-split').closest('label').hidden=!fixed.comic
    $('image-full').checked=!!imagePrefs.full
    $('image-series').closest('label').hidden=!imageSeriesKey
    $('image-series').checked=!!imageSeriesKey&&localStorage.getItem(imageSeriesKey)!==null
    showDialog($('image-settings'))
}
async function setImageOptions(){
    const mode=$('image-settings').querySelector('[data-image-mode][aria-pressed=true]').dataset.imageMode
    // Keep auto-detection for the next volume unless a series direction was explicitly requested.
    const followDetection=fixed.comic&&mode===detectedMode&&!(imageSeriesKey&&$('image-series').checked)
    imagePrefs={mode:followDetection?null:mode,trim:$('image-trim').checked,
        split:$('image-split').checked,full:$('image-full').checked}
    save(imageSettingKey(),imagePrefs)
    if(imageSeriesKey){
        if($('image-series').checked)save(imageSeriesKey,imagePrefs)
        else localStorage.removeItem(imageSeriesKey)
    }
    $('image-settings').close()
    controller?.capturePosition?.()
    inPages=imagePages()
    imageControls()
    setControlsVisible(false)
    await render()
}
function previewImage(index){
    const panel=$('image-thumbnail')
    panel.hidden=false
    panel.dataset.index=String(index)
    panel.querySelector('span').textContent=index+1
    const img=panel.querySelector('img')
    img.hidden=true
    clearTimeout(previewImage.timer)
    previewImage.timer=setTimeout(async()=>{
        if(!fixed||!sliderPreview)return
        let url
        try{url=await fixed.load(index)}catch{return}
        if(!url)return
        if(panel.hidden||Number(panel.dataset.index)!==index){
            if(url.startsWith('blob:'))URL.revokeObjectURL(url)
            return
        }
        if(img.src.startsWith('blob:'))URL.revokeObjectURL(img.src)
        img.src=url
        img.hidden=false
    },70)
    return true
}
function hidePreviewImage(){
    clearTimeout(previewImage.timer)
    const panel=$('image-thumbnail'),img=panel.querySelector('img')
    panel.hidden=true
    if(img.src.startsWith('blob:'))URL.revokeObjectURL(img.src)
    img.removeAttribute('src')
}

function imageTap(x){
    if(!dismissPanel())tapPageAt(x)
}

function connectFontGesture(doc){
    pinch(doc,()=>{
        if(rendering||!controller||activePanel||speechActive||passageSelection.isActive())return
        const base=settings.font
        let value=base
        const hint=$('font-gesture')
        return {
            move(ratio){
                value=Math.max(14,Math.min(40,Math.round(base*ratio)))
                hint.hidden=false
                hint.textContent=t('font_gesture',value)
                hint.style.fontSize=value+'px'
            },
            end(cancelled){
                hint.hidden=true
                if(cancelled||base===value||rendering)return
                controller.capturePosition?.()
                globalThis.applyReadingOptions({font:value})
                syncReadingBars(false,true)
            }
        }
    })
}

async function images(at){
    const source=fixed,cache=imageCache,strip=imageStrip(),trim=imagePrefs.trim
    const surface=document.createElement('div')
    surface.className='image-reader'+(strip?' strip':'')
    mountReaderLayer(surface)
    const content=document.createElement('div')
    content.className='reading-flow'
    surface.append(content)
    const active=new Set(),slots=[],tracking=trackFastScroll(surface)
    let index=0,closed=false,revision=0
    const swiped=bindPageSwipe(surface,{
        enabled:()=>visibleImages()&&!gestures.zoomed(),
        width:()=>surface.clientWidth,
        begin:edge=>({move(){},release:commit=>{if(commit)requestTurn(edge)}})
    })
    const gestures=imageGestures(surface,{
        enabled:visibleImages,swiped,tap:imageTap,
        prepare(start,base){
            const rect=surface.getBoundingClientRect()
            const x=(surface.scrollLeft+start.x-rect.left)/base
            const y=(surface.scrollTop+start.y-rect.top)/base
            return (scale,p)=>{
                const width=scale*100+'%'
                if(content.style.width!==width)content.style.width=width
                surface.scrollTo(x*scale-(p.x-rect.left),y*scale-(p.y-rect.top))
            }
        },
        apply(){
            const before=content.offsetWidth
            const top=surface.scrollTop
            content.style.width='100%'
            surface.scrollTop=top*content.offsetWidth/before
            surface.scrollLeft=0
        }
    })
    function remove(page){
        if(!active.delete(page))return
        slots[page].replaceChildren()
    }
    async function load(page){
        const slot=slots[page]
        if(!slot||active.has(page)&&slot.firstChild)return
        active.add(page)
        const data=await cache.get(page)
        if(closed||!active.has(page))return
        if(!data){slot.textContent=t('open_page_failed',page+1);return}
        const box=data.rect(trim)
        const anchor=slot.offsetTop+slot.offsetHeight<=surface.scrollTop+1
        const height=slot.offsetHeight
        slot.style.aspectRatio=box.w+' / '+box.h
        data.img.alt=t('page_number',page+1)
        drawRegion(slot,data.img,box)
        if(anchor)surface.scrollTop+=slot.offsetHeight-height
        if(page===source.count-1)paintPages()
    }
    const observer=new IntersectionObserver(events=>{
        if(closed||surface.hasAttribute('data-replacing'))return
        for(const e of events){
            const i=Number(e.target.dataset.index)
            if(e.isIntersecting)void load(i)
            else remove(i)
        }
        cache.retain(i=>active.has(i)||i>=index-1&&i<=index+2)
    },{root:surface,rootMargin:'100% 0px 200%'})
    for(let i=0;i<source.count;i++){
        const slot=document.createElement('div')
        slot.dataset.index=i
        slot.style.aspectRatio='1 / '+source.ratio
        slots.push(slot)
        content.append(slot)
    }
    if(hasContinuation)appendSeriesContinuation(content)
    function capture(){
        if(closed||surface.hasAttribute('data-replacing'))return
        const position=surface.scrollTop
        let lo=0,hi=slots.length-1
        while(lo<hi){
            const mid=Math.ceil((lo+hi)/2)
            if(slots[mid].offsetTop<=position+1)lo=mid
            else hi=mid-1
        }
        const previous=index
        index=lo
        const fraction=Math.max(0,Math.min(.999,(position-slots[index].offsetTop)/Math.max(1,slots[index].offsetHeight)))
        report({index,offset:fraction},fraction)
        if(previous!==index)warm()
    }
    function warm(){
        for(let i=index+1;i<=index+2&&i<source.count;i++)void cache.get(i)
        cache.retain(i=>active.has(i)||i>=index-1&&i<=index+2)
    }
    async function show(page,offset=0){
        const id=++revision
        page=Math.max(0,Math.min(source.count-1,page))
        await load(page)
        if(closed||id!==revision)return
        index=page
        gestures.reset()
        surface.scrollTop=slots[index].offsetTop+offset*slots[index].offsetHeight
        capture()
        warm()
    }
    await show(Number.isInteger(at.index)?at.index:0,at.offset)
    for(const slot of slots)observer.observe(slot)
    surface.addEventListener('scroll',()=>{
        tracking.move()
        settleScrollPace()
        if(!autoReading.active||Date.now()-lastSave>=250)capture()
    },{passive:true})
    return {
        goToPage:({index})=>show(index),goToPosition:({index,offset})=>show(index,offset),capturePosition:capture,
        previewPage:({index})=>previewImage(index),
        zoom:()=>gestures.toggle(),
        step:direction=>surface.scrollBy({top:direction*surface.clientHeight*.9,
            behavior:matchMedia('(prefers-reduced-motion: reduce)').matches?'instant':'smooth'}),
        beginScroll:()=>scrollMotion(surface,content),
        scrollByPen:(pixels,track)=>{if(track)tracking.input();surface.scrollTop+=pixels},
        isAtStart:()=>surface.scrollTop<=1,
        isAtEnd:()=>!!slots.at(-1).querySelector('img')&&surface.scrollHeight-surface.scrollTop-surface.clientHeight<=2,
        resetScrollTracking:tracking.reset,
        close(){closed=true;gestures.close();observer.disconnect()}
    }
}

async function paginatedImages(at){
    const source=fixed,cache=imageCache,rtl=mangaMode(),trim=imagePrefs.trim
    const surface=document.createElement('div')
    surface.className='image-page'
    mountReaderLayer(surface)
    const viewport=document.createElement('div')
    viewport.className='page-viewport'
    const frame=document.createElement('div')
    frame.className='page-frame'
    viewport.append(frame)
    surface.append(viewport)
    let index,part=0,halves=false,displayed=false,closed=false,request=0,dx=0,dy=0
    function transform(scale,x,y){
        const limitX=Math.max(0,(frame.offsetWidth*scale-viewport.clientWidth)/2)
        const limitY=Math.max(0,(frame.offsetHeight*scale-viewport.clientHeight)/2)
        dx=Math.max(-limitX,Math.min(limitX,x))
        dy=Math.max(-limitY,Math.min(limitY,y))
        frame.style.transform='translate('+dx+'px,'+dy+'px) scale('+scale+')'
    }
    const swiped=addSwipes(surface,()=>!gestures.zoomed())
    const gestures=imageGestures(surface,{
        enabled:visibleImages,swiped,tap:imageTap,vertical:requestTurn,apply:transform,
        turnOnTap(x){
            if(!source.comic||!tapDirection(x))return false
            imageTap(x)
            return true
        },
        prepare(start,base){
            const rect=viewport.getBoundingClientRect()
            const cx=rect.left+rect.width/2,cy=rect.top+rect.height/2
            const x=(start.x-cx-dx)/base,y=(start.y-cy-dy)/base
            return (scale,p)=>transform(scale,p.x-cx-x*scale,p.y-cy-y*scale)
        }
    })
    async function draw(page,which,el,preview){
        const data=await cache.get(page)
        if(!data||closed)return null
        const rect=pagePart(data.rect(trim),source.comic&&imagePrefs.split!==false&&
            surface.clientHeight>surface.clientWidth,rtl,which)
        const image=preview?data.img.cloneNode():data.img
        image.alt=t('page_number',page+1)
        const ratio=Math.min(el.parentElement.clientWidth/rect.w,el.parentElement.clientHeight/rect.h)
        el.style.width=rect.w*ratio+'px'
        el.style.height=rect.h*ratio+'px'
        drawRegion(el,image,rect,data.img)
        return rect
    }
    async function show(page,which=0){
        page=Math.max(0,Math.min(source.count-1,page))
        const seq=++request
        await cache.get(page)
        if(closed||seq!==request)return
        surface.querySelector('.series-continuation')?.remove()
        if(hasContinuation&&page===source.count-1)appendSeriesContinuation(surface)
        gestures.reset()
        const rect=await draw(page,which,frame,false)
        if(closed||seq!==request)return
        if(!rect){
            frame.style.width=frame.style.height='auto'
            frame.textContent=t('page_unavailable',page+1)
        }
        displayed=!!rect
        index=page
        part=rect?.part||0
        halves=!!rect?.halves
        report({index,part,offset:0},part/2)
        cache.retain(i=>i>=index-1&&i<=index+2)
        for(const i of [index+1,index+2,index-1])if(i>=0&&i<source.count)void cache.get(i)
    }
    const target=step=>pageStep(index,source.count,part,halves,step)
    await show(at.index??0,at.part)
    return {
        target,
        async drawPreview(next,sheet){
            sheet.classList.add('image-page')
            const clip=document.createElement('div'),el=document.createElement('div')
            clip.className='page-viewport'
            el.className='page-frame'
            clip.append(el)
            sheet.replaceChildren(clip)
            if(hasContinuation&&next.image===source.count-1)appendSeriesContinuation(sheet,false)
            if(!await draw(next.image,next.part,el,true))throw Error(t('page_unavailable',next.image+1))
        },
        step(direction){
            const dest=target(direction)
            if(dest)return show(dest.image,dest.part)
        },
        zoom:()=>gestures.toggle(),zoomed:gestures.zoomed,
        goToPage:({index})=>show(index),goToPosition:({index,part})=>show(index,part),
        previewPage:({index})=>previewImage(index),
        isAtStart:()=>index===0&&!part,isAtEnd:()=>displayed&&index===source.count-1&&(!halves||!!part),
        close(){closed=true;gestures.close()}
    }
}

const chapterLinks=new Map(),chapterButtons=new Map()
async function openToc(){
    const dialog=$('toc')
    showDialog(dialog)
    await chapterTargetsPromise
    if(!dialog.open)return
    const href=currentChapter(chapterLinks,located?.index,anchor=>controller?.chapterDistance?.(anchor))
    const button=chapterButtons.get(href)
    $('entries').querySelector('[aria-current]')?.removeAttribute('aria-current')
    if(button){
        button.setAttribute('aria-current','location')
        dialog.scrollTop+=button.getBoundingClientRect().top-dialog.getBoundingClientRect().top
            -(dialog.clientHeight-button.offsetHeight)/2
    }else dialog.scrollTop=0
}
function showToc(items,depth=0){
    for(const item of items){
        const button=document.createElement('button');button.type='button';button.textContent=item.label||t('section')
        button.style.paddingInlineStart=10+depth*12+'px'
        if(item.href==null)button.disabled=true
        else{
            chapterButtons.set(item.href,button)
            button.onclick=()=>{
                $('toc').close()
                setControlsVisible(false)
                void jumpWithReturn(reader=>reader.goto(item.href))
            }
        }
        $('entries').append(button)
        if(item.subitems)showToc(item.subitems,depth+1)
    }
}
async function runWordSearch(query){
    activeSearch?.abort()
    const signal=(activeSearch=new AbortController()).signal
    const results=$('word-results'),status=$('word-status')
    results.replaceChildren()
    status.textContent=t('searching')
    $('word-form').setAttribute('aria-busy','true')
    let count=0
    try{
        for await(const hit of searchBook(createBook,query,signal)){
            if(signal.aborted)return
            const button=document.createElement('button'),mark=document.createElement('mark')
            button.type='button'
            mark.textContent=hit.match
            button.append(hit.before,mark,hit.after)
            button.onclick=()=>{
                setControlsVisible(false)
                void jumpWithReturn(reader=>reader.goto(hit.cfi))
            }
            results.append(button)
            if(++count===100)break
        }
        if(!signal.aborted)status.textContent=count===100?t('first_100_results'):count?t('search_match_count',count):t('no_search_matches')
    }catch{
        if(!signal.aborted)status.textContent=t('search_failed')
    }finally{
        if(activeSearch?.signal===signal){
            activeSearch=null
            $('word-form').removeAttribute('aria-busy')
            if(signal.aborted){status.textContent='';results.replaceChildren()}
        }
    }
}
async function locateTransferredNotes(){
    if(!createBook)return
    const target=bookmarkKey(), notes=stored(target,[]).filter(note=>note.unlocated==='search'&&note.transferId&&note.quote)
    if(!notes.length)return
    const signal=new AbortController().signal
    const normalize=text=>text.trim().replace(/\s+/gu,' ').normalize('NFC')
    for(const note of notes){
        let found=null
        try{
            for await(const hit of searchBook(createBook,note.quote,signal)){
                if(normalize(hit.match)!==normalize(note.quote))continue
                if(found){found=null;break}
                found=hit
            }
        }catch{continue}
        if(reloadingReadingBackup||target!==bookmarkKey())return
        const current=stored(target,[])
        const bookmark=current.find(value=>value.transferId===note.transferId&&value.unlocated==='search')
        if(!bookmark)continue
        if(found){
            bookmark.position={index:found.index,offset:0,cfi:found.cfi}
            bookmark.highlightCfi=found.cfi
            delete bookmark.unlocated
        }else bookmark.unlocated='missing'
        save(target,current)
    }
    refreshHighlights()
    if($('bookmarks').open)paintBookmarks()
}
let previewBook, previewSection, previewId=0
function releasePreview(){
    $('preview-content').replaceChildren()
    previewSection?.unload?.()
    previewSection=null
}
async function openPreview(href,label){
    const sequence=++previewId, dialog=$('preview'), content=$('preview-content')
    releasePreview()
    $('preview-title').textContent=label?.trim().slice(0,100)||t('link')
    if(!dialog.open)showDialog(dialog)
    const status=document.createElement('p')
    content.append(status)
    if(typeof href!=='string'){
        status.textContent=t('link_unavailable')
        return
    }
    if(/^https?:\/\//i.test(href)||href.startsWith('//')){
        try{
            const url=new URL(href,location.origin)
            status.textContent=url.href
            const link=document.createElement('a')
            link.href='/open-external?url='+encodeURIComponent(url.href)
            link.textContent=t('open_in_browser')
            content.append(link)
        }catch{status.textContent=t('link_address_unavailable')}
        return
    }
    if(book?.isExternal?.(href)||/^\w+:/i.test(href)){
        status.textContent=t('link_type_unsupported')
        return
    }
    status.textContent=t('opening_link')
    try{
        const source=await (previewBook??=createBook())
        if(sequence!==previewId||!dialog.open)return
        const ref=await source.resolveHref(href)
        const section=source.sections[ref?.index]
        if(!section)throw Error(t('section_not_found'))
        const url=await section.load()
        if(sequence!==previewId||!dialog.open){section.unload?.();return}
        previewSection=section
        const frame=document.createElement('iframe')
        frame.title=t('link_contents')
        frame.setAttribute('sandbox','allow-same-origin')
        frame.addEventListener('load',()=>{
            const doc=frame.contentDocument
            if(!doc?.body||sequence!==previewId||!dialog.open)return
            const marker=typeof ref.anchor==='function'?ref.anchor(doc):null
            const note=noteContainer(marker)
            if(note){
                note.removeAttribute('hidden')
                note.style.setProperty('display','block','important')
                doc.body.replaceChildren(note)
            }
            const style=doc.createElement('style')
            style.textContent=readerCss(settings,true)+'body{padding:7px 9px!important;}'
            doc.head?.append(style)
            doc.addEventListener('click',e=>{
                const link=e.target.closest?.('a[href]')
                if(!link)return
                e.preventDefault()
                const raw=link.getAttribute('href')
                if(note&&link.matches('[role~="doc-backlink"],[epub\\:type~="backlink"]')){
                    dialog.close()
                    return
                }
                openPreview(section.resolveHref?.(raw)??raw,link.textContent)
            })
            requestAnimationFrame(()=>{
                if(sequence!==previewId||!dialog.open)return
                if(note){
                    const height=Math.ceil(doc.body.getBoundingClientRect().height)+16
                    frame.style.height='min(52dvh, '+Math.max(76,height)+'px)'
                }else doc.defaultView?.scrollTo(0,Math.max(0,(marker?.getBoundingClientRect?.().top??0)-8))
            })
        },{once:true})
        frame.src=url
        content.replaceChildren(frame)
    }catch{
        if(sequence===previewId&&dialog.open)status.textContent=t('open_link_failed')
    }
}
globalThis.closeReadingDialog=()=>{
    if(autoReading.pauseReading())return true
    const dialog=Array.from(document.querySelectorAll('dialog[open]')).at(-1)
    if(dialog){dialog.close();return true}
    if(passageSelection.dismiss())return true
    if(dismissPanel())return true
    if(document.body.classList.contains('reading'))return false
    toggleControls()
    return true
}
function errorMessage(error){
    console.error(error)
    emptyStage();const p=document.createElement('p');p.id='loading'
    p.textContent=t('open_book_failed',error.message||t('invalid_book'))
    $('stage').append(p);$('position').textContent=''
    location.href='/reader-display'
}
async function measureLayout(width,height,signal,cacheKey,sectionHeights){
    try{
        const chapterTargets=(await chapterTargetsPromise)??new Map()
        if(signal.aborted)return
        addChapterStarts(chapterPages,chapterTargets,bookFixed)
        const measureAnchors=!bookFixed&&Array.from(chapterTargets.values()).some(
            anchors=>anchors.some(anchor=>typeof anchor==='function'))
        paintChapterMarks()
        const needsWords=numbers.words!=null&&numbers.totalWords==null
        if(width<=0||height<=0)return
        if(numbers.total!=null&&!measureAnchors&&!needsWords&&!sectionHeights){
            savePageLayout(cacheKey,numbers,null,chapterPages)
            return
        }
        const changed=(index,height,localPages)=>{
            controller?.applyHeight?.(index,height)
            if(localPages.length)chapterPages.set(index,localPages)
            paintPages()
            paintChapterMarks()
        }
        const stable=await measurePages({numbers,createBook,style:css(!inPages),width,height,
            insets:inPages?settings:null,prepare:inPages?(doc,index)=>preparePaginatedDocument(doc,index,false):prepareReadingDocument,
            sectionHeights,chapterTargets,changed,signal,flowPages})
        if(!signal.aborted&&numbers.flow){
            controller?.layoutReady?.()
            paintChapterMarks()
        }
        if(stable&&!signal.aborted)savePageLayout(cacheKey,numbers,sectionHeights,chapterPages)
    }catch(error){
        if(signal.aborted)return
        console.warn(error)
        measuringFailed=true;paintPages()
    }
}
async function render(gesture,boundary,opening=false,swiping=false){
    if(!swiping)finishSwipe?.()
    warmedPage=null
    if(rendering){renderQueued=true;return}
    bookmarkCursor=null
    if(!gesture?.selection)passageSelection.dismiss()
    rendering=true
    syncElapsed()
    const stage=$('stage')
    const previous=controller
    const outgoing=previous?[...stage.children]:[]
    const release=()=>{
        if(gesture)gesture.release=null
        previous?.close()
        for(const child of outgoing)child.remove()
    }
    try{
        measurement?.abort()
        hidePreviewImage()
        sliderPreview=null
        controller=null
        if(!outgoing.length)emptyStage()
        for(const layer of outgoing)layer.setAttribute('data-replacing','')
        measuringFailed=false
        located=null
        chapterPages.clear()
        syncReturnButton()
        const width=stage.clientWidth,height=stage.clientHeight
        const limit=textColumnLimit(Math.min(screen.width,screen.height),settings.font,fixed||bookFixed)
        document.documentElement.style.setProperty('--text-column',limit+'px')
        stageSize=width+'x'+height
        const mode=bookFixed||inPages?'pages':'scroll'
        const joinedFlow=flowPages&&book.sections.filter(s=>s.linear!=='no').length>1
        paceLayout=[mode,stageSize,...layoutSettings.map(field=>settings[field]),settings.face,settings.align].join(':')+
            (settings.hyphenation?'':':manual-hyphens')+(joinedFlow?':lines4':flowPages?':lines3':'')+
            (limit<Math.min(width,780)?':col'+limit:'')
        paceKey='pace-v2:'+key+':'+mode
        const previousPace=stored(paceKey,{})
        pace=new ReadingPace(previousPace.layout===paceLayout?previousPace.samples:[])
        resetReadingInterval()
        // Keep PDF navigation on physical pages. Avoid measuring a whole PDF to open one page.
        numbers=new PageNumbers(fixed?Array.from({length:fixed.count},()=>({})):book.sections,!!fixed||!!pdfOriginal||bookFixed,sectionWords)
        numbers.joinSections=joinedFlow
        const cacheKey=bookRevision&&!fixed&&!bookFixed?JSON.stringify([
            key, bookRevision, paceLayout, devicePixelRatio, navigator.userAgent, locale,
            next.actions.map(action=>action.label).join(','),
        ]):null
        const cachedLayout=readPageLayout(cacheKey,numbers,mode==='scroll')
        restoredPageLayout=!!cachedLayout
        const sectionHeights=!fixed&&mode==='scroll'?(cachedLayout?.heights??Array(book.sections.length).fill(null)):null
        chapterHeights=flowPages&&!numbers.joinSections?null:sectionHeights
        chapterScreenHeight=height
        if(cachedLayout){
            for(const [index,marks] of cachedLayout.marks)chapterPages.set(index,marks)
            const layout=numbers
            chapterTargetsPromise?.then(targets=>{
                if(numbers!==layout)return
                addChapterStarts(chapterPages,targets)
                paintChapterMarks()
            })
        }
        sectionWords=numbers.words
        paintChapterMarks()
        paintPages()
        if(fixed)controller=inPages?await paginatedImages(position):await images(position)
        else if(bookFixed||inPages){
            const reflow=!bookFixed&&!boundary&&!opening&&position.pageLayout!==paceLayout
            const target=reflow&&previous?.reflowPosition?previous.reflowPosition():position
            controller=await paginated(target,boundary,opening)
        }else controller=await continuous(position,opening,sectionHeights)
        if(outgoing.length){
            for(const child of outgoing){
                child.style.opacity='0'
                child.setAttribute('aria-hidden','true')
            }
            stage.querySelector('.preparing-reader')?.classList.remove('preparing-reader')
            if(!gesture||gesture.ended)release()
            else gesture.release=release
        }
        paintPages()
        if(!cachedLayout&&!pdfOriginal){
            const signal=(measurement=new AbortController()).signal
            void measureLayout(Math.min(width,limit),height,signal,cacheKey,sectionHeights)
        }
    }catch(e){
        if(outgoing.length)release()
        errorMessage(e)
    }
    finally{
        rendering=false
        syncElapsed()
        void resumeSpeechPosition()
        void followSpeech()
        trackReading()
        if(renderQueued){
            gesture?.release?.()
            renderQueued=false
            await render(null,null,opening)
        }else persistReadingPosition()
    }
}
function scheduleViewportReflow(){
    clearTimeout(resizeTimer)
    const stage=$('stage')
    const needsReflow=()=>foreground&&!document.hidden&&stageSize&&stage.clientWidth&&stage.clientHeight&&
        stage.clientWidth+'x'+stage.clientHeight!==stageSize
    if(needsReflow())resizeTimer=setTimeout(()=>{
        if(!needsReflow())return
        autoReading.stop()
        void render()
    },200)
}
function pdfNotice(message){
    const notice=$('pdf-notice')
    clearTimeout(pdfNoticeTimer)
    notice.hidden=!message
    notice.textContent=message?t(message):''
    if(message&&message!=='pdf_loading')pdfNoticeTimer=setTimeout(()=>pdfNotice(),3500)
}
function pdfControls(){
    $('pdf-mode').hidden=!pdfOriginal
    $('pdf-mode').disabled=speechActive||pdfBusy
    $('pdf-mode').querySelector('span').textContent=t(fixed?'pdf_text':'pdf_original')
    $('zoom-page').hidden=!fixed||!controller
    imageControls()
    $('read-aloud').hidden=!!fixed&&!pdfOriginal||bookFixed
    $('read-aloud').disabled=pdfBusy||!controller
}
async function switchPdfMode(opening=false){
    if(pdfBusy||rendering||!pdfOriginal)return
    pdfBusy=true
    if(!opening){
        dismissPanel()
        autoReading.stop()
        setControlsVisible(false)
        pdfControls()
    }
    try{
        if(fixed){
            if(!opening)pdfNotice('pdf_loading')
            const {openPdfText}=await import('./pdf-text.js')
            pdfText??=await openPdfText(pdfOriginal)
            const lines=await pdfText.paragraphs(position.index)
            pdfNotice(lines.length?null:'pdf_scan')
            createBook=pdfText.createBook
            book=createBook()
            fixed=null
            const saved=stored('pdf-anchor:'+key,null)
            if(!opening&&saved?.index===position.index&&saved.layout===position.layout&&
                Math.abs(saved.originalOffset-position.offset)<.02)position=saved.text
        }else{
            const text={...position}
            inPages=imagePages()
            position={index:text.index,offset:inPages?0:Math.min(.95,text.offset||0),layout:inPages?'pages':undefined}
            save('pdf-anchor:'+key,{index:text.index,originalOffset:position.offset,layout:position.layout,text})
            fixed=pdfOriginal
            createBook=null
            sheetView?.close()
            sheetBook?.destroy?.()
            sheetView=sheetBook=null
            pdfNotice()
        }
        if(!opening){
            await render(null,null,true)
            if(!controller)throw Error('PDF layout unavailable')
        }
    }catch(error){
        console.warn(error)
        fixed=pdfOriginal
        createBook=null
        pdfText?.close()
        pdfText=null
        position={index:position.index,offset:position.offset||0,layout:position.layout}
        if(!opening&&!controller)await render(null,null,true)
        pdfNotice('pdf_error')
    }finally{
        if(fixed){
            book?.destroy?.();book=null
            pdfText?.close();pdfText=null
        }else {sheet.classList.remove('image-page');imageCache?.retain(()=>false)}
        pdfBusy=false
        pdfControls()
        syncReadingBars()
    }
}
let bookFixed=false,activeArchiveEntry=''
async function bindReadingContent(file,entry){
    journal.flush()
    journal.localOnly=true
    document.tapexSourceHash=''
    try{
        let hash
        if(file&&file.size<=16*1024*1024){
            const digest=await crypto.subtle.digest('SHA-256',await file.arrayBuffer())
            hash=Array.from(new Uint8Array(digest),byte=>byte.toString(16).padStart(2,'0')).join('')
        }else if(type!=='rar'){
            const response=await fetch('/reader-content-hash'+(entry?'?entry='+encodeURIComponent(entry):''))
            if(response.ok)hash=await response.text()
        }
        if(hash){
            const {linkReadingContent}=await import('./reading-backup.js')
            linkReadingContent(localStorage,key,hash)
            const scope=await fetch('/reader-sync-scope?hash='+hash+(entry?'&member=1':''))
            if(!scope.ok)throw Error('Reading scope unavailable')
            const [parent,blocked,edition]=(await scope.text()).split(' ')
            if(!/^[a-f0-9]{64}$/.test(parent))throw Error('Invalid reading scope')
            document.tapexSourceHash=parent
            if(parent!==hash)localStorage.setItem('tapex-container:'+hash,parent)
            journal.localOnly=blocked!=='0'
            if(!journal.localOnly&&!localStorage.getItem(key)&&localStorage.getItem('tapex-cloud-v1')){
                firstOpen(localStorage,key,edition||hash)
            }
        }
    }catch(error){console.warn(error)}
    position=stored(key,{index:0,offset:0})
    inPages=position.layout==='pages'
}
const electronicTypes=new Set('epub fb2 fbz fb3 mobi prc azw azw3'.split(' '))
async function hashBookBlob(file){
    if(!file?.size||file.size>32*1024*1024)return ''
    try{
        const bytes=new Uint8Array(await crypto.subtle.digest('SHA-256',await file.arrayBuffer()))
        return Array.from(bytes,byte=>byte.toString(16).padStart(2,'0')).join('')
    }catch{return ''}
}
async function selectEntry(file){
    const entries=(await archiveEntries(file,type)).filter(e=>{
        const ext=fileType(e.name)
        return electronicTypes.has(ext)||docTypes.has(ext)||(imageTypes.has(ext)&&(ext!=='pdf'||type==='zip'))
    })
    if(!entries.length)throw Error(t('archive_empty'))
    if(entries.length===1)return entries[0]
    if(openingNote?.entry){
        const entry=entries.find(item=>item.name===openingNote.entry)
        if(entry)return entry
    }
    if(resuming==='1'){
        const previous=stored('archive-entry:'+id,'')
        const entry=entries.find(item=>item.name===previous)
        if(entry)return entry
    }
    emptyStage()
    const list=document.createElement('div');list.className='archive'
    $('stage').append(list)
    return new Promise(resolve=>{
        for(const entry of entries){
            const button=document.createElement('button')
            button.type='button';button.textContent=entry.name
            button.onclick=()=>{location.href='/reader-opening';resolve(entry)}
            list.append(button)
        }
        location.href='/reader-display'
    })
}
async function start(){
    document.querySelector('a[href="/back"]').addEventListener('click',checkpointReadingPosition)
    heading(titleFromLibrary||filename,authorFromLibrary,hasBookTitle==='1')
    $('settings').disabled=true
    $('chapters').hidden=true
    for(const id of ['find','more'])$(id).onclick=e=>togglePanel(e.currentTarget)
    document.addEventListener('click',e=>{
        if(!activePanel||e.target.closest('.reader-dropdown,#find,#more'))return
        dismissPanel()
    },true)
    $('night').onclick=toggleNight
    $('bookmarks-menu').onclick=()=>showBookmarks()
    $('bookmark-note').oninput=rememberDraft
    $('draft-passage').querySelector('button').onclick=()=>{draftQuote=null;rememberDraft()}
    $('bookmark-new-tags').onclick=()=>editTags(newTags,tags=>{updateDraft(tags);rememberDraft()})
    $('bookmark-new-color').onclick=e=>chooseBookmarkColor(e.currentTarget,newBookmarkColor,name=>{newBookmarkColor=name;rememberDraft()})
    $('bookmark-form').onsubmit=e=>{e.preventDefault();addBookmark()}
    $('book-heading').onclick=()=>{
        $('book-full-title').textContent=$('title').textContent
        $('book-full-author').textContent=$('author').textContent
        $('book-full-author').hidden=$('author').hidden
        showDialog($('book-details'))
    }
    $('bookmark-undo').onclick=()=>{
        if(!removedBookmark||removedBookmark.key!==bookmarkKey())return
        const bookmarks=stored(removedBookmark.key,[])
        bookmarks.splice(removedBookmark.index,0,removedBookmark.bookmark)
        saveNoteRemoval(localStorage,removedBookmark.key,bookmarks,removedBookmark.bookmark,true)
        clearBookmarkUndo()
        paintBookmarks()
        refreshHighlights()
    }
    $('next-volume').onclick=() => openSeriesEnd()
    $('last-page-next').onclick=() => openSeriesEnd()
    $('settings').onclick=()=>nativeMenuAction('/reader-settings')
    $('share-book').onclick=()=>nativeMenuAction('/reader-share')
    $('read-aloud').onclick=()=>nativeMenuAction('/reader-tts')
    $('pdf-mode').onclick=()=>switchPdfMode()
    for(const action of ['previous','toggle','next'])
        $('speech-'+action).onclick=()=>{
            if(action!=='toggle')speechFollow.clear()
            location.href='/reader-speech?action='+action
        }
    $('speech-stop').onclick=()=>nativeMenuAction('/reader-tts')
    $('sleep-timer').onclick=()=>nativeMenuAction('/reader-sleep')
    $('recent-books').onclick=()=>nativeMenuAction('/reader-recent')
    $('zoom-page').onclick=()=>{
        setControlsVisible(false)
        controller?.zoom?.()
    }
    $('image-options').onclick=openImageOptions
    $('image-apply').onclick=setImageOptions
    for(const choice of document.querySelectorAll('[data-image-mode]'))choice.onclick=()=>{
        if(fixed?.comic)describeImageMode(choice.dataset.imageMode)
        for(const other of document.querySelectorAll('[data-image-mode]'))
            other.setAttribute('aria-pressed',String(other===choice))
    }
    const orientationChoices=document.querySelectorAll('[data-orientation]')
    $('orientation-menu').onclick=()=>{
        for(const choice of orientationChoices)
            choice.setAttribute('aria-pressed',String(choice.dataset.orientation===screenOrientation))
        showDialog($('orientation'))
    }
    for(const choice of orientationChoices)choice.onclick=()=>{
        screenOrientation=choice.dataset.orientation
        nativeMenuAction('/reader-orientation?mode='+screenOrientation)
    }
    $('chapters').onclick=()=>{
        $('jump').close()
        void openToc()
    }
    connectReturnButton()
    $('word-query').oninput=()=>{$('word-submit').disabled=!$('word-query').value.trim()}
    $('word-form').onsubmit=e=>{
        e.preventDefault()
        const query=$('word-query').value.trim()
        if(!query||!createBook)return
        $('word-query').blur()
        void runWordSearch(query)
    }
    $('position').onclick=openJump
    $('reading-time').onclick=openReadingStats
    $('open-dates').onclick=()=>{location.href='/reader-dates'}
    const slider=$('page-slider')
    new ResizeObserver(([entry])=>{
        const width=entry.contentRect.width
        if(width<=0||width===trackWidth)return
        trackWidth=width
        drawChapterTrack()
    }).observe($('chapter-marks'))
    abortSliderGesture=bindPageSlider(slider,page=>{
        if(page!==(sliderPreview?.page??pageNumber()))previewSliderPage(page)
    },()=>finishSliderPreview(sliderPreview),cancelSliderPreview,showFinePages,$('fine-pages'))
    $('page-number').onfocus=event=>event.target.select()
    $('jump-form').onsubmit=e=>{
        e.preventDefault()
        if(jumpToPage($('page-number').value))$('jump').close()
        else $('page-error').textContent=t('enter_page_range',numbers?.total||1)
    }
    for(const button of document.querySelectorAll('[data-close]'))button.onclick=()=>button.closest('dialog').close()
    for(const dialog of document.querySelectorAll('dialog'))dialog.addEventListener('close',syncDialogState)
    for(const dialog of document.querySelectorAll('dialog'))dialog.addEventListener('click',e=>{
        if(e.target!==dialog)return
        const r=dialog.getBoundingClientRect()
        if(e.clientX<r.left||e.clientX>r.right||e.clientY<r.top||e.clientY>r.bottom)dialog.close()
    })
    $('preview').addEventListener('close',()=>{previewId++;releasePreview()})
    applyTheme()
    applyProgressDisplay()
    let file,entry,openingType=type
    let prepared=preparedKey?await readPreparedBook(preparedKey):null
    if(prepared){
        try{
            const {openPreparedFB2}=await import('./vendor/fol/fb2.js')
            const restored=openPreparedFB2(prepared)
            if(restored.sections.length)book=restored
        }catch(error){console.warn(error)}
        if(!book)prepared=null
    }
    const preparedHit=!!book
    if(!preparedHit&&type!=='pdf'&&type!=='chm'){
        const r=await fetch('/book');if(!r.ok)throw Error(t('file_unavailable'))
        file=new File([await r.blob()],filename.toLowerCase())
    }
    if(type==='zip'||type==='rar'){
        const selected=await selectEntry(file)
        entry=selected.name;openingType=fileType(entry)
        activeArchiveEntry=entry
        try{
            const response=await fetch('/reader-entry-style?entry='+encodeURIComponent(entry))
            if(response.ok)globalThis.applyReadingOptions(await response.json())
        }catch(error){console.warn(error)}
        save('archive-entry:'+id,entry)
        if(metadataEdited!=='1')heading(entry.split('/').pop(),'',false)
        key+=':'+entry;position=stored(key,{index:0,offset:0})
        inPages=position.layout==='pages'
        if(openingType!=='pdf'){
            const extracted=await selected.load()
            file=new File([extracted],entry.toLowerCase())
        }
    }
    await bindReadingContent(entry&&openingType==='pdf'?null:file,entry)
    const previouslyOpened=!!stored(key,null)||!!stored('elapsed:'+key,0)
    elapsedStorageKey='elapsed:'+key
    elapsed=new ActiveReadingTime(stored(elapsedStorageKey,0),journal)
    if(entry)bookSpeedKey+=':'+entry
    bookReadingSpeeds=readingSpeedSamples(stored(bookSpeedKey,[]))
    const requested=openingNote?.entry===(entry??'')?openingNote:null
    const goToRequested=target=>{
        const moved=['index','offset','cfi'].some(field=>position[field]!==target[field])
        if(moved&&settings.returnSeconds&&stored(key,null)&&!stored(returnKey(),null)){
            save(returnKey(),{...position,shownAt:Date.now()})
        }
        position={...target,layout:position.layout??target.layout}
        inPages=position.layout==='pages'
    }
    if(requested?.position)goToRequested(requested.position)
    let missingPhrase=false
    if(imageTypes.has(openingType)){
        fixed=await imageBook(file,openingType,entry)
        if(!fixed.count)throw Error(t('no_file_pages'))
        await setupImages()
        imageControls()
        syncReadingBars()
        if(openingType==='pdf'){
            pdfOriginal=fixed
            if(position.pdfText||position.cfi)await switchPdfMode(true)
        }
    }else{
        createBook=async()=>{
            if(prepared){
                const {openPreparedFB2}=await import('./vendor/fol/fb2.js')
                return openPreparedFB2(prepared)
            }
            if(openingType==='chm')return chmBook(filename)
            if(openingType==='fb3')return fb3Book(file)
            if(docTypes.has(openingType))return makeDocument(file,openingType)
            return makeBook(file,data=>{prepared=data})
        }
        book??=await createBook()
        if(!book.sections?.length)throw Error(t('no_file_sections'))
        if(requested?.search){
            $('word-query').value=requested.search
            $('word-submit').disabled=false
            const target=await locateLibraryPhrase(book,requested.search,requested.section)
            if(target)goToRequested(target)
            else missingPhrase=true
        }
        const parsedTitle=metadataText(book.metadata?.title)
        if(metadataEdited!=='1'&&electronicTypes.has(openingType)&&parsedTitle&&parsedTitle!==file?.name){
            heading(parsedTitle,metadataText(book.metadata?.author)||(entry?'':authorFromLibrary))
        }
        bookFixed=book.rendition?.layout==='pre-paginated'
        // Keep FB2 section IDs and anchors, but turn by a viewport of whole
        // lines. A short section needs no switch to a second column layout.
        flowPages=!!prepared&&!bookFixed
        if(flowPages)inPages=false
        if(!bookFixed&&!bookRevision)bookRevision=await hashBookBlob(file)
        if(book.toc?.length){
            showToc(book.toc)
            $('chapters').hidden=false
            chapterTargetsPromise=collectChapterTargets(book,chapterLinks)
        }
    }
    const stage=$('stage')
    if(!stage.clientWidth||!stage.clientHeight)await new Promise(resolve=>{
        const viewport=new ResizeObserver(()=>{
            if(!stage.clientWidth||!stage.clientHeight)return
            viewport.disconnect()
            resolve()
        })
        viewport.observe(stage)
    })
    await render(null,null,true)
    void locateTransferredNotes()
    $('settings').disabled=false
    $('bookmarks-menu').disabled=!controller
    $('auto-menu').disabled=!controller||speechActive
    pdfControls()
    $('next-volume').hidden=!controller||!hasContinuation
    $('next-volume').querySelector('span').textContent=t(next.label??'next_volume')
    $('last-page-next').textContent=t(next.label??'next_volume')
    if(controller){
        await new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve)))
        location.href='/reader-ready?scrollable='+Number(!bookFixed)+'&prepared='+Number(preparedHit)+
            '&text='+Number(!fixed&&!bookFixed)+'&flow='+Number(flowPages)+'&pageLayout='+Number(restoredPageLayout)+'&known='+Number(previouslyOpened)
        observeCycle=readingCycles(wasRead==='1'||completedBefore==='1')
        trackCycle(false)
        if(preparedKey&&prepared&&!preparedHit)setTimeout(()=>savePreparedBook(preparedKey,prepared),0)
    }
    if(missingPhrase){
        setControlsVisible(true)
        togglePanel($('find'))
        $('word-query').blur()
        $('word-status').textContent=t('no_search_matches')
    }
    new ResizeObserver(scheduleViewportReflow).observe(stage)
}
start().catch(errorMessage)
